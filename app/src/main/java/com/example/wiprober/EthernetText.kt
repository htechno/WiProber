package com.example.wiprober

import android.content.Context
import java.net.Inet4Address
import java.text.DateFormat
import java.util.Date

internal data class EthernetLine(
    val title: String,
    val value: String,
    val detail: String = "",
    val status: EthernetStatus? = null
)

internal class EthernetText(private val context: Context) {
    private fun s(id: Int, vararg args: Any) = context.getString(id, *args)
    fun time(epoch: Long) = DateFormat.getTimeInstance().format(Date(epoch))
    private fun ms(value: Double) = s(R.string.ethernet_ms, value)
    private val unknown get() = s(R.string.ethernet_unknown)
    private fun pair(first: String, second: String) = s(R.string.ethernet_pair, first, second)

    fun network(net: WiredNetwork) = s(R.string.ethernet_network, net.path.iface ?: unknown, net.path.handle)

    fun summary(state: EthernetScreen): String {
        val usb = state.hardware.devices
        return when {
            state.registrationError != null -> issue(state.registrationError)
            state.selected == null && state.choices.isNotEmpty() -> s(R.string.ethernet_choose)
            state.selected?.blocked == true -> s(R.string.ethernet_denied)
            state.driver?.carrier == false -> s(R.string.ethernet_down)
            state.canProbe && state.driver?.speed != null -> ""
            state.canProbe && state.driver?.carrier == true -> s(R.string.ethernet_carrier_up)
            state.canProbe -> s(R.string.ethernet_inferred)
            state.selected != null || state.driver?.carrier == true -> s(R.string.ethernet_wait_ip)
            state.driver != null || usb.any { it.function == UsbFunction.ETHERNET } -> s(R.string.ethernet_wait_network)
            state.hardware.usbDenied -> s(R.string.ethernet_usb_denied)
            usb.any { it.function == UsbFunction.HUB } -> s(R.string.ethernet_hub_only)
            usb.isNotEmpty() -> s(R.string.ethernet_usb_other)
            else -> s(R.string.ethernet_connect)
        }
    }

    private fun issue(reason: EthernetIssue) = s(when (reason) {
        EthernetIssue.NO_ADDRESS -> R.string.ethernet_no_address
        EthernetIssue.LOCAL_ONLY -> R.string.ethernet_local_only
        EthernetIssue.NO_GATEWAY -> R.string.ethernet_no_gateway
        EthernetIssue.UNCONFIRMED -> R.string.ethernet_unconfirmed
        EthernetIssue.NO_DHCP_INFO -> R.string.ethernet_no_dhcp
        EthernetIssue.REFUSED -> R.string.ethernet_refused
        EthernetIssue.TIMEOUT -> R.string.ethernet_timeout
        EthernetIssue.NO_ROUTE -> R.string.ethernet_no_route
        EthernetIssue.DENIED -> R.string.ethernet_denied
        EthernetIssue.DNS -> R.string.ethernet_dns_error
        EthernetIssue.TLS -> R.string.ethernet_tls_error
        EthernetIssue.HTTP -> R.string.ethernet_http_error
        EthernetIssue.IO -> R.string.ethernet_io_error
    })

    private fun service(check: EthernetCheck, title: Int, report: EthernetReport): EthernetLine {
        val result = report.checks[check] ?: EthernetResult(EthernetStatus.WAIT)
        val attempts = result.attempts
        val last = attempts.lastOrNull()
        val value = when {
            result.status == EthernetStatus.DENIED -> s(R.string.ethernet_denied)
            result.issue != null -> issue(result.issue)
            last == null -> s(result.status.label())
            last.method == EthernetMethod.TCP53 && last.issue == EthernetIssue.REFUSED -> s(R.string.ethernet_tcp_reply)
            last.issue != null -> issue(last.issue)
            last.http != null -> s(R.string.ethernet_status, last.http)
            last.millis != null -> ms(last.millis)
            else -> s(result.status.label())
        }
        val details = attempts.map { attempt ->
            val method = when (attempt.method) {
                EthernetMethod.ICMP -> R.string.ethernet_icmp
                EthernetMethod.TCP53 -> R.string.ethernet_tcp53
                EthernetMethod.TCP443 -> R.string.ethernet_tcp443
                else -> null
            }
            val target = if (method == null) attempt.target else pair(attempt.target, s(method))
            when {
                attempt.issue != null && issue(attempt.issue) != value -> pair(target, issue(attempt.issue))
                attempts.size > 1 && attempt !== last && attempt.millis != null -> pair(target, ms(attempt.millis))
                else -> target
            }
        }
        return EthernetLine(s(title), value, details.joinToString("\n"), result.status)
    }

    fun services(net: WiredNetwork, report: EthernetReport) = buildList {
        add(service(EthernetCheck.GATEWAY4, R.string.ethernet_gateway4, report))
        add(service(EthernetCheck.GATEWAY6, R.string.ethernet_gateway6, report))
        add(service(EthernetCheck.IPV4, R.string.ethernet_internet4, report))
        add(service(EthernetCheck.IPV6, R.string.ethernet_internet6, report))
        add(service(EthernetCheck.DNS, R.string.ethernet_dns, report))
        add(service(EthernetCheck.HTTPS, R.string.ethernet_https, report))
        val portal = when {
            net.portal -> R.string.ethernet_sign_in
            net.validated -> R.string.ethernet_portal_clear
            else -> R.string.ethernet_unknown
        }
        val status = when {
            net.portal -> EthernetStatus.LIMITED
            net.validated -> EthernetStatus.PASS
            else -> EthernetStatus.UNKNOWN
        }
        add(EthernetLine(s(R.string.ethernet_portal), s(portal), s(R.string.ethernet_android), status))
    }

    fun targets(targets: EthernetTargets) = listOf(
        EthernetLine(s(R.string.ethernet_web), targets.host),
        EthernetLine(s(R.string.ethernet_ipv4), targets.ipv4, backup(targets.internet(true))),
        EthernetLine(s(R.string.ethernet_ipv6), targets.ipv6, backup(targets.internet(false)))
    )

    private fun backup(values: List<String>) = values.getOrNull(1)?.let { s(R.string.ethernet_backup, it) }.orEmpty()

    fun dns(path: EthernetPath, report: EthernetReport) = buildList {
        add(EthernetLine(s(R.string.ethernet_servers), path.dns.joinToString("\n").ifEmpty { unknown }))
        add(EthernetLine(s(R.string.ethernet_private), if (path.privateDns) path.privateName ?: s(R.string.ethernet_on)
            else s(R.string.ethernet_off)))
        val query = report.checks[EthernetCheck.DNS]?.attempts?.singleOrNull() ?: return@buildList
        if (!query.ok) return@buildList
        for (v4 in listOf(true, false)) {
            val addresses = query.answers.filter { (it is Inet4Address) == v4 }.mapNotNull { it.hostAddress }.distinct()
            if (addresses.isNotEmpty()) {
                add(EthernetLine(s(if (v4) R.string.ethernet_type_a else R.string.ethernet_type_aaaa),
                    query.target, addresses.joinToString("\n")))
            }
        }
    }

    fun echoes(report: EthernetReport) = report.echoes.map { (address, stats) ->
        val average = stats.average?.let { s(R.string.ethernet_average, ms(it)) } ?: s(R.string.ethernet_no_echo)
        val counts = s(R.string.ethernet_echo_count, stats.replies, stats.timeouts)
        EthernetLine(address, average,
            if (stats.errors > 0) pair(counts, s(R.string.ethernet_echo_errors, stats.errors)) else counts)
    }

    fun configuration(net: WiredNetwork): List<EthernetLine> = with(net.path) {
        buildList {
            for (v4 in listOf(true, false)) {
                val family = addresses.filter { (it.ip is Inet4Address) == v4 }
                val status = when {
                    family.isEmpty() -> R.string.ethernet_no_address
                    family.all { it.ip.isLinkLocalAddress } -> R.string.ethernet_local_only
                    else -> R.string.ethernet_assigned
                }
                add(EthernetLine(s(if (v4) R.string.ethernet_ipv4 else R.string.ethernet_ipv6), s(status),
                    family.joinToString("\n") {
                        val value = s(R.string.ethernet_prefix, it.ip.hostAddress.orEmpty(), it.prefix)
                        if (it.ip.isLinkLocalAddress) s(R.string.ethernet_local, value) else value
                    }))
            }
            add(EthernetLine(s(R.string.ethernet_gateway), gateways.joinToString("\n") { it.hostAddress.orEmpty() }
                .ifEmpty { s(R.string.ethernet_no_gateway) }))
            add(EthernetLine(s(R.string.ethernet_dhcp_server), dhcp ?: s(R.string.ethernet_no_dhcp)))
            add(EthernetLine(s(R.string.ethernet_mtu), if (mtu > 0) s(R.string.ethernet_byte_count, mtu) else unknown))
            add(EthernetLine(s(R.string.ethernet_validation), s(if (net.validated) R.string.ethernet_yes else R.string.ethernet_no)))
        }
    }

    fun link(state: EthernetScreen) = buildList {
        val driver = state.driver
        val models = state.hardware.devices.filter { it.function == UsbFunction.ETHERNET }.map { it.model }
        val iface = state.selected?.path?.iface ?: driver?.name
        if (iface != null) add(EthernetLine(s(R.string.ethernet_interface), iface))
        if (models.isNotEmpty()) add(EthernetLine(s(R.string.ethernet_usb_detected), models.joinToString("\n")))
        if (driver != null) {
            val carrier = when (driver.carrier) {
                true -> R.string.ethernet_link_up
                false -> R.string.ethernet_link_down
                null -> if (driver.denied) R.string.ethernet_denied else R.string.ethernet_unknown
            }
            add(EthernetLine(s(R.string.ethernet_carrier), s(carrier)))
            driver.speed?.let { add(EthernetLine(s(R.string.ethernet_speed), s(R.string.ethernet_mbps, it.toString()))) }
            driver.duplex?.let { add(EthernetLine(s(R.string.ethernet_duplex), it)) }
        }
        state.addressDelay?.let { add(EthernetLine(s(R.string.ethernet_delay), s(R.string.ethernet_seconds, it / 1000.0))) }
        state.lastDown?.let { add(EthernetLine(s(R.string.ethernet_last_down), time(it))) }
    }

    fun quality(result: EthernetQuality) = buildList {
        if (result.attempts.isEmpty()) return@buildList
        if (result.attempts.firstOrNull()?.method == EthernetMethod.DNS) {
            add(EthernetLine(s(R.string.ethernet_dns), issue(result.attempts.first().issue ?: EthernetIssue.DNS)))
            return@buildList
        }
        val errors = result.attempts.mapNotNull { it.issue }.distinct().map(::issue)
        add(EthernetLine(s(R.string.ethernet_quality), s(R.string.ethernet_success_count,
            result.successes, result.attempts.size), (listOf(result.target) + errors).joinToString("\n")))
        result.median?.let { add(EthernetLine(s(R.string.ethernet_median), ms(it))) }
        result.maximum?.let { add(EthernetLine(s(R.string.ethernet_maximum), ms(it))) }
    }
}
