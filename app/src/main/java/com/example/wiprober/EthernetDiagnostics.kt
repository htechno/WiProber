package com.example.wiprober

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.InetAddress

internal data class EthernetTargets(
    val host: String = "www.android.com",
    val ipv4: String = DEFAULT_V4,
    val ipv6: String = DEFAULT_V6
) {
    fun internet(v4: Boolean): List<String> = when {
        v4 && ipv4 == DEFAULT_V4 -> listOf(ipv4, "8.8.8.8")
        !v4 && ipv6 == DEFAULT_V6 -> listOf(ipv6, "2001:4860:4860::8888")
        else -> listOf(if (v4) ipv4 else ipv6)
    }

    companion object {
        const val DEFAULT_V4 = "1.1.1.1"
        const val DEFAULT_V6 = "2606:4700:4700::1111"
        private val label = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")
        fun validHost(value: String) = value.length in 1..253 &&
            value.split('.').all(label::matches) && value.substringAfterLast('.').any(Char::isLetter)
    }
}

internal data class EthernetAddress(val ip: InetAddress, val prefix: Int)
internal data class EthernetPath(
    val handle: Long,
    val iface: String?,
    val addresses: List<EthernetAddress>,
    val gateways: List<InetAddress>,
    val dns: List<String> = emptyList(),
    val dhcp: String? = null,
    val privateDns: Boolean = false,
    val privateName: String? = null,
    val mtu: Int = 0,
    val routes: List<String> = emptyList()
)

internal enum class EthernetCheck { DHCP, GATEWAY4, GATEWAY6, IPV4, IPV6, DNS, HTTPS }
internal enum class EthernetStatus { WAIT, RUNNING, PASS, LIMITED, FAILED, DENIED, UNKNOWN }
internal enum class EthernetIssue {
    NO_ADDRESS, LOCAL_ONLY, NO_GATEWAY, UNCONFIRMED, NO_DHCP_INFO,
    REFUSED, TIMEOUT, NO_ROUTE, DENIED, DNS, TLS, HTTP, IO
}
internal enum class EthernetMethod { ICMP, TCP53, TCP443, DNS, HTTPS, DHCP }

internal data class EthernetAttempt(
    val target: String,
    val method: EthernetMethod,
    val millis: Double? = null,
    val issue: EthernetIssue? = null,
    val http: Int? = null,
    val answers: List<InetAddress> = emptyList()
) {
    val ok get() = issue == null
}

internal data class EthernetResult(
    val status: EthernetStatus,
    val attempts: List<EthernetAttempt> = emptyList(),
    val issue: EthernetIssue? = null,
    val checkedAt: Long? = null
)

internal interface EthernetProbes {
    suspend fun echo(ip: InetAddress): EthernetAttempt
    suspend fun tcp(literal: String, port: Int): EthernetAttempt
    suspend fun resolve(host: String): EthernetAttempt
    suspend fun https(host: String, address: InetAddress): EthernetAttempt
}

internal data class EthernetQuality(val target: String, val attempts: List<EthernetAttempt> = emptyList()) {
    private val times = attempts.filter { it.ok }.mapNotNull { it.millis }.sorted()
    val successes get() = times.size
    val maximum get() = times.lastOrNull()
    val median get() = if (times.isEmpty()) null else (times[(times.size - 1) / 2] + times[times.size / 2]) / 2
}

private fun List<EthernetAttempt>.result(): EthernetResult {
    val last = last()
    val status = when {
        last.http != null && last.http !in 200..399 -> EthernetStatus.LIMITED
        last.ok -> EthernetStatus.PASS
        any { it.issue == EthernetIssue.DENIED } -> EthernetStatus.DENIED
        else -> EthernetStatus.FAILED
    }
    return EthernetResult(status, this)
}

internal suspend fun EthernetProbes.gateways(peers: List<InetAddress>): EthernetResult {
    if (peers.isEmpty()) return EthernetResult(EthernetStatus.UNKNOWN, issue = EthernetIssue.NO_GATEWAY)
    // Both families can be slow or silent. Bound concurrent sockets even with many routes.
    val replies = peers.distinct().chunked(4).flatMap { batch ->
        coroutineScope {
            batch.map { peer ->
                async {
                    val ping = echo(peer)
                    ensureActive()
                    if (ping.ok) listOf(ping) else listOf(ping, tcp(peer.hostAddress!!, 53))
                }
            }.awaitAll()
        }
    }
    val attempts = replies.flatten()
    if (replies.all { it.last().ok || it.last().issue == EthernetIssue.REFUSED }) {
        return EthernetResult(EthernetStatus.PASS, attempts)
    }
    val denied = attempts.any { it.issue == EthernetIssue.DENIED }
    return EthernetResult(if (denied) EthernetStatus.DENIED else EthernetStatus.LIMITED, attempts,
        EthernetIssue.UNCONFIRMED)
}

internal suspend fun EthernetProbes.internet(
    path: EthernetPath, targets: EthernetTargets, v4: Boolean
): EthernetResult {
    val ips = path.addresses.map { it.ip }.filter { (it is Inet4Address) == v4 }
    if (ips.isEmpty()) return EthernetResult(EthernetStatus.UNKNOWN, issue = EthernetIssue.NO_ADDRESS)
    if (ips.all { it.isLinkLocalAddress }) {
        return EthernetResult(EthernetStatus.LIMITED, issue = EthernetIssue.LOCAL_ONLY)
    }
    val attempts = mutableListOf<EthernetAttempt>()
    for (address in targets.internet(v4)) {
        currentCoroutineContext().ensureActive()
        attempts.add(tcp(address, 443))
        if (attempts.last().ok) break
    }
    return attempts.result()
}

/** Totals for one gateway on the current path. A TCP fallback never counts as an echo. */
internal data class GatewayEchoStats(
    val replies: Int = 0,
    val timeouts: Int = 0,
    val errors: Int = 0,
    val totalMs: Double = 0.0
) {
    val average get() = if (replies == 0) null else totalMs / replies
    fun record(attempt: EthernetAttempt) = when {
        attempt.method != EthernetMethod.ICMP -> this
        attempt.ok && attempt.millis != null -> copy(replies = replies + 1, totalMs = totalMs + attempt.millis)
        attempt.issue == EthernetIssue.TIMEOUT -> copy(timeouts = timeouts + 1)
        else -> copy(errors = errors + 1)
    }
}

internal data class EthernetReport(
    val checks: Map<EthernetCheck, EthernetResult> = emptyMap(),
    val quality: EthernetQuality? = null,
    val measuring: Boolean = false,
    val completedAt: Long? = null,
    val echoes: Map<String, GatewayEchoStats> = emptyMap()
) {
    val gatewayStatus: EthernetStatus get() {
        val statuses = listOfNotNull(checks[EthernetCheck.GATEWAY4], checks[EthernetCheck.GATEWAY6])
            .filter { it.issue != EthernetIssue.NO_GATEWAY }.map { it.status }
        return when {
            checks.isEmpty() -> EthernetStatus.WAIT
            EthernetStatus.DENIED in statuses -> EthernetStatus.DENIED
            EthernetStatus.LIMITED in statuses -> EthernetStatus.LIMITED
            EthernetStatus.RUNNING in statuses -> EthernetStatus.RUNNING
            else -> statuses.firstOrNull() ?: EthernetStatus.UNKNOWN
        }
    }
}

/** Called on the main dispatcher. Each path/configuration owns its cycle and manual measurement. */
internal class EthernetSession(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val publish: (EthernetReport) -> Unit
) {
    private var generation = 0L
    private var cycle: Job? = null
    private var waiting: Job? = null
    private var quality: Job? = null
    private var report = EthernetReport()
    private var probes: EthernetProbes? = null

    private fun update(id: Long, next: EthernetReport) {
        if (generation != id) return
        report = next
        publish(next)
    }

    fun clear() {
        generation++
        cycle?.cancel()
        waiting = null
        quality?.cancel()
        probes = null
        update(generation, EthernetReport())
    }

    // Wake the current loop. A refresh never starts a second loop or interrupts a TCP measurement.
    fun refreshNow() {
        waiting?.cancel()
    }

    fun clearQuality() {
        if (!report.measuring) update(generation, report.copy(quality = null))
    }

    fun start(path: EthernetPath, targets: EthernetTargets, io: EthernetProbes) {
        clear()
        if (path.addresses.isEmpty()) return
        val id = generation
        probes = io
        fun record(check: EthernetCheck, result: EthernetResult) {
            if (id != generation) return
            val echoes = report.echoes.toMutableMap()
            result.attempts.filter { it.method == EthernetMethod.ICMP }.forEach {
                echoes[it.target] = (echoes[it.target] ?: GatewayEchoStats()).record(it)
            }
            update(id, report.copy(checks = report.checks + (check to result.copy(checkedAt = now())), echoes = echoes))
        }
        cycle = scope.launch {
            while (isActive) {
                // Keep the last reading visible while refreshing this same path. start() clears it on a change.
                val pending = report.checks.ifEmpty {
                    EthernetCheck.entries.associateWith { EthernetResult(EthernetStatus.RUNNING) }
                }
                update(id, report.copy(checks = pending, completedAt = null))
                record(EthernetCheck.DHCP, path.dhcp?.let {
                    EthernetResult(EthernetStatus.PASS, listOf(EthernetAttempt(it, EthernetMethod.DHCP)))
                } ?: EthernetResult(EthernetStatus.UNKNOWN, issue = EthernetIssue.NO_DHCP_INFO))
                coroutineScope {
                    launch { record(EthernetCheck.GATEWAY4, io.gateways(path.gateways.filterIsInstance<Inet4Address>())) }
                    launch { record(EthernetCheck.GATEWAY6, io.gateways(path.gateways.filterNot { it is Inet4Address })) }
                    launch { record(EthernetCheck.IPV4, io.internet(path, targets, true)) }
                    launch { record(EthernetCheck.IPV6, io.internet(path, targets, false)) }
                    launch {
                        val dns = io.resolve(targets.host)
                        record(EthernetCheck.DNS, listOf(dns).result())
                        if (dns.answers.isEmpty()) {
                            record(EthernetCheck.HTTPS, EthernetResult(
                                if (dns.issue == EthernetIssue.DENIED) EthernetStatus.DENIED else EthernetStatus.FAILED,
                                listOf(dns), EthernetIssue.DNS))
                        } else {
                            // Try one address per family, retaining the validated domain for TLS.
                            val attempts = mutableListOf<EthernetAttempt>()
                            for (address in dns.answers.distinctBy { it is Inet4Address }) {
                                ensureActive()
                                attempts.add(io.https(targets.host, address))
                                if (attempts.last().ok) break
                            }
                            record(EthernetCheck.HTTPS, attempts.result())
                        }
                    }
                }
                update(id, report.copy(completedAt = now()))
                coroutineScope { waiting = launch { pause(30_000) } }
            }
        }
    }

    fun measure(target: String, hostname: Boolean) {
        val io = probes ?: return
        if (quality?.isActive == true) return
        val id = generation
        quality = scope.launch {
            update(id, report.copy(measuring = true, quality = EthernetQuality(target)))
            val dns = if (hostname) io.resolve(target) else null
            val address = if (dns == null) target else dns.answers.firstOrNull()?.hostAddress
            if (address == null) {
                update(id, report.copy(measuring = false, quality = EthernetQuality(target, listOfNotNull(dns))))
                return@launch
            }
            var result = EthernetQuality(address)
            repeat(5) {
                ensureActive()
                result = result.copy(attempts = result.attempts + io.tcp(address, 443))
                update(id, report.copy(quality = result, measuring = it != 4))
            }
        }
    }
}
