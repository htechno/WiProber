package com.example.wiprober

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

class EthernetDiagnosticsTest {
    private val targets = EthernetTargets()
    private fun ip(literal: String) = InetAddress.getByName(literal)
    private fun path(vararg addresses: String) = EthernetPath(1, "eth0",
        addresses.map { EthernetAddress(ip(it), 24) }, emptyList())

    private open class Fake : EthernetProbes {
        val calls = mutableListOf<String>()
        override suspend fun echo(ip: InetAddress) = EthernetAttempt(ip.hostAddress!!, EthernetMethod.ICMP,
            issue = EthernetIssue.TIMEOUT)
        override suspend fun tcp(literal: String, port: Int): EthernetAttempt {
            calls.add("$literal/$port")
            return EthernetAttempt(literal, if (port == 53) EthernetMethod.TCP53 else EthernetMethod.TCP443,
                millis = calls.size.toDouble())
        }
        override suspend fun resolve(host: String) = EthernetAttempt(host, EthernetMethod.DNS, issue = EthernetIssue.DNS)
        override suspend fun https(host: String, address: InetAddress) = EthernetAttempt(host, EthernetMethod.HTTPS, http = 204)
    }

    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private var report = EthernetReport()
    private val session = EthernetSession(scope, { 123 }) { report = it }

    @Test fun compositeHubAndEthernetAreDifferentEvidence() {
        assertEquals(UsbFunction.HUB, usbFunction("1234:abcd", 9, emptyList()))
        assertEquals(UsbFunction.OTHER, usbFunction("1234:abcd", 0, listOf(2 to 2, 10 to 0)))
        assertEquals(UsbFunction.ETHERNET, usbFunction("1234:abcd", 0, listOf(9 to 0, 2 to 13)))
        assertEquals(UsbFunction.ETHERNET, usbFunction("0bda:8156", 0, listOf(255 to 0)))
    }

    @Test fun multipleNetworksRequireChoiceAndBlockedOrLostPathCannotProbe() {
        val a = WiredNetwork(path("10.0.0.1"), validated = false, portal = false, blocked = false)
        val b = a.copy(path = a.path.copy(handle = 2))
        assertEquals(a, selectWiredNetwork(listOf(a), null))
        assertNull(selectWiredNetwork(listOf(a, b), null))
        assertEquals(b, selectWiredNetwork(listOf(a, b), 2))
        assertNull(selectWiredNetwork(listOf(a), 2))
        assertTrue(EthernetScreen(selected = a).canProbe)
        assertFalse(EthernetScreen(selected = a.copy(blocked = true)).canProbe)
        assertFalse(EthernetScreen(selected = a.copy(path = path())).canProbe)
        assertFalse(EthernetScreen().canProbe)
    }

    @Test fun noIpOrOnlyLocalDoesNotInventConnectivity() = runBlocking {
        val io = Fake()
        session.start(path(), targets, io)
        assertTrue(report.checks.isEmpty())
        val local = path("169.254.1.1", "fe80::1")
        for (v4 in listOf(false, true)) {
            assertEquals(EthernetIssue.LOCAL_ONLY, io.internet(local, targets, v4).issue)
        }
        assertEquals(EthernetIssue.NO_ADDRESS, io.internet(path("192.0.2.1"), targets, false).issue)
        assertTrue(io.calls.isEmpty())
    }

    @Test fun independentNumericTargetsFallbackOnlyForDefaults() = runBlocking {
        val io = object : Fake() {
            override suspend fun tcp(literal: String, port: Int): EthernetAttempt {
                val answer = super.tcp(literal, port)
                return if (literal == "8.8.8.8" || literal == "2001:4860:4860::8888") answer
                    else answer.copy(issue = EthernetIssue.TIMEOUT)
            }
        }
        val both = path("192.0.2.1", "2001:db8::1")
        for (v4 in listOf(true, false)) {
            val result = io.internet(both, targets, v4)
            assertEquals(EthernetStatus.PASS, result.status)
            assertEquals(targets.internet(v4), result.attempts.map { it.target })
        }
        val custom = io.internet(both, targets.copy(ipv4 = "192.0.2.2"), true)
        assertEquals(EthernetStatus.FAILED, custom.status)
        assertEquals(1, custom.attempts.size)
    }

    @Test fun everyGatewayGetsEchoAndOnlyMissingRepliesGetTcp() = runBlocking {
        val io = object : Fake() {
            override suspend fun echo(ip: InetAddress) = if (ip.isLinkLocalAddress)
                EthernetAttempt(ip.hostAddress!!, EthernetMethod.ICMP, 1.0) else super.echo(ip)
            override suspend fun tcp(literal: String, port: Int) = super.tcp(literal, port).copy(
                issue = if (literal.endsWith(".1")) EthernetIssue.REFUSED else EthernetIssue.TIMEOUT)
        }
        val peers = listOf(ip("192.0.2.1"), ip("fe80::1"))
        assertEquals(EthernetStatus.PASS, io.gateways(peers).status)
        assertEquals(listOf("192.0.2.1/53"), io.calls)
        val mixed = io.gateways(peers + ip("192.0.2.2"))
        assertEquals(5, mixed.attempts.size)
        assertEquals(EthernetIssue.UNCONFIRMED, mixed.issue)
        assertEquals(EthernetStatus.LIMITED, mixed.status)
        assertEquals(EthernetIssue.NO_GATEWAY, io.gateways(emptyList()).issue)
    }

    @Test fun dnsFailureDoesNotMaskIpv4OrProveDhcp() {
        session.start(path("192.0.2.5"), targets, Fake())
        assertEquals(123L, report.completedAt)
        assertEquals(EthernetStatus.PASS, report.checks[EthernetCheck.IPV4]?.status)
        assertEquals(EthernetStatus.FAILED, report.checks[EthernetCheck.DNS]?.status)
        assertEquals(EthernetIssue.DNS, report.checks[EthernetCheck.HTTPS]?.issue)
        assertEquals(EthernetIssue.NO_DHCP_INFO, report.checks[EthernetCheck.DHCP]?.issue)
        session.clear()
    }

    @Test fun gatewayFamiliesAndEchoTotalsStayIndependentOnManualRefresh() {
        val peers = listOf(ip("192.0.2.1"), ip("fe80::1"))
        var rounds = 0
        val io = object : Fake() {
            override suspend fun echo(ip: InetAddress): EthernetAttempt {
                if (ip.isLinkLocalAddress) return super.echo(ip)
                return EthernetAttempt(ip.hostAddress!!, EthernetMethod.ICMP, (++rounds).toDouble())
            }
            override suspend fun tcp(literal: String, port: Int): EthernetAttempt {
                val response = super.tcp(literal, port)
                return if (port == 53 && rounds == 1) response.copy(issue = EthernetIssue.TIMEOUT) else response
            }
        }
        session.start(path("192.0.2.100", "2001:db8::1").copy(gateways = peers), targets, io)
        assertEquals(EthernetStatus.PASS, report.checks[EthernetCheck.GATEWAY4]?.status)
        assertEquals(EthernetStatus.LIMITED, report.checks[EthernetCheck.GATEWAY6]?.status)
        assertEquals(EthernetStatus.LIMITED, report.gatewayStatus)
        session.measure(targets.ipv4, false)
        val quality = report.quality
        session.refreshNow()
        assertEquals(2, rounds)
        assertEquals(quality, report.quality)
        assertEquals(EthernetStatus.PASS, report.gatewayStatus)
        assertEquals(1.5, report.echoes.getValue("192.0.2.1").average!!, 0.0)
        assertEquals(GatewayEchoStats(timeouts = 2), report.echoes.getValue(peers.last().hostAddress!!))
        session.start(path("192.0.2.100").copy(gateways = peers.take(1)), targets, io)
        assertEquals(EthernetStatus.PASS, report.gatewayStatus)
        assertEquals(1, report.echoes.size)
        session.clear()
        session.refreshNow()
        assertEquals(EthernetReport(), report)
    }

    @Test fun refreshKeepsLastSampleWhileBusyWithoutStartingParallelCycles() {
        lateinit var finish: Continuation<EthernetAttempt>
        var requests = 0
        val io = object : Fake() {
            override suspend fun resolve(host: String): EthernetAttempt {
                if (++requests == 1) return super.resolve(host)
                return suspendCoroutine { finish = it }
            }
        }
        session.start(path("192.0.2.2"), targets, io)
        val before = report.checks[EthernetCheck.DNS]
        session.refreshNow()
        session.refreshNow()
        assertEquals(2, requests)
        assertNull(report.completedAt)
        assertEquals(before, report.checks[EthernetCheck.DNS])
        finish.resume(EthernetAttempt(targets.host, EthernetMethod.DNS, answers = listOf(ip("192.0.2.1"))))
        assertEquals(EthernetStatus.PASS, report.checks[EthernetCheck.DNS]?.status)
        assertNotNull(report.completedAt)
        session.clear()
    }

    @Test fun trafficRatesRequireTwoComparableSamplesAndNeverGuessMissingCounters() {
        val empty = null to null
        val before = EthernetDriver("eth0", 8, true, null, null, false,
            empty, 1_000L to 2_000L, empty, empty, null, 2_000)
        val after = before.copy(bytes = 2_001_000L to 252_000L, sampledAt = 4_000)
        assertEquals(8.0 to 1.0, after.ratesSince(before))
        assertEquals(null to 1.0, after.copy(bytes = 0L to 252_000L).ratesSince(before))
        assertEquals(8.0 to null, after.copy(bytes = 2_001_000L to null).ratesSince(before))
        assertEquals(empty, after.ratesSince(after))
        assertEquals(empty, after.ratesSince(null))
        assertEquals(empty, after.ratesSince(before.copy(index = 2)))
        assertEquals(empty, after.ratesSince(before.copy(carrier = false)))
    }

    @Test fun httpsUsesDnsAnswerAndShowsNonSuccessHttpStatus() {
        val io = object : Fake() {
            override suspend fun resolve(host: String) =
                EthernetAttempt(host, EthernetMethod.DNS, answers = listOf(ip("2001:db8::10"), ip("192.0.2.1")))
            override suspend fun https(host: String, address: InetAddress): EthernetAttempt {
                assertEquals(targets.host, host)
                return if (address == ip("2001:db8::10")) EthernetAttempt(host, EthernetMethod.HTTPS, issue = EthernetIssue.TIMEOUT)
                else EthernetAttempt(host, EthernetMethod.HTTPS, http = 503)
            }
        }
        session.start(path("192.0.2.3").copy(dhcp = "192.0.2.1"), targets, io)
        assertEquals(EthernetStatus.PASS, report.checks[EthernetCheck.DHCP]?.status)
        val web = report.checks.getValue(EthernetCheck.HTTPS)
        assertEquals(EthernetStatus.LIMITED, web.status)
        assertEquals(503, web.attempts.last().http)
        session.clear()
    }

    @Test fun oldNetworkCannotLightUpANewPathEvenWhenProbeIgnoresCancellation() {
        lateinit var late: Continuation<EthernetAttempt>
        val slow = object : Fake() {
            override suspend fun resolve(host: String) = EthernetAttempt(host, EthernetMethod.DNS, answers = listOf(ip("192.0.2.1")))
            override suspend fun https(host: String, address: InetAddress): EthernetAttempt = suspendCoroutine { late = it }
        }
        session.start(path("192.0.2.4"), targets, slow)
        assertEquals(EthernetStatus.RUNNING, report.checks[EthernetCheck.HTTPS]?.status)
        session.start(path("192.0.2.5").copy(handle = 2), targets, Fake())
        val newReport = report
        late.resume(EthernetAttempt(targets.host, EthernetMethod.HTTPS, http = 200))
        assertEquals(newReport, report)
        session.clear()
        assertEquals(EthernetReport(), report)
    }

    @Test fun intervalStartsAfterCompletionAndOldTimerCannotRestartChecks() {
        val timers = mutableListOf<Continuation<Unit>>()
        val waits = mutableListOf<Long>()
        val io = Fake()
        val loop = EthernetSession(scope, { 10 }, pause = { ms ->
            waits.add(ms)
            suspendCoroutine { timers.add(it) }
        }) { report = it }
        loop.start(path("192.0.2.4"), targets, io)
        assertEquals(10L, report.completedAt)
        assertEquals(listOf(30_000L), waits)
        assertEquals(1, io.calls.size)
        timers.first().resume(Unit)
        assertEquals(2, io.calls.size)
        loop.clear()
        timers.last().resume(Unit)
        assertEquals(2, io.calls.size)
        assertEquals(EthernetReport(), report)
    }

    @Test fun fiveAttemptsMedianOnlyUsesSuccessfulConnectTimes() {
        val io = object : Fake() {
            override suspend fun tcp(literal: String, port: Int): EthernetAttempt {
                val a = super.tcp(literal, port)
                return if (calls.size == 2) a.copy(issue = EthernetIssue.DENIED) else a
            }
        }
        session.start(path("fe80::1"), targets, io)
        session.measure(targets.ipv6, false)
        val quality = report.quality!!
        assertEquals(5, quality.attempts.size)
        assertEquals(4, quality.successes)
        assertEquals(3.5, quality.median!!, 0.0)
        assertEquals(5.0, quality.maximum!!, 0.0)
        assertFalse(report.measuring)
        session.clear()
        assertNull(report.quality)
    }

    @Test fun carrierTimingRequiresObservedEdgeAndIsScopedToInterface() {
        val timing = EthernetTiming()
        val key = "eth0" to 3
        timing.observe(key, true, true, 10, 100)
        assertNull(timing.addressDelay)
        timing.observe(key, false, false, 20, 200)
        assertEquals(200L, timing.lastDown)
        timing.observe(key, true, false, 30, 300)
        timing.observe(key, true, true, 75, 750)
        assertEquals(45L, timing.addressDelay)
        timing.observe("eth0" to 4, true, true, 80, 800)
        assertNull(timing.addressDelay)
        assertNull(timing.lastDown)
    }

    @Test fun noGuessedSpeedAndHostIsNotAnHttpRequest() {
        listOf(10, 100, 1000, 2500, 5000, 10000).forEach {
            assertEquals(it, EthernetHardware.validSpeed(it.toString()))
        }
        listOf(null, "0", "-1", "65535", "4294967295", "fast").forEach { assertNull(EthernetHardware.validSpeed(it)) }
        assertTrue(EthernetTargets.validHost("example.org"))
        listOf("", "127.0.0.1", "a..com", "example.org/path", "example.org\r\nX", "host:80", "-foo.org", "a".repeat(64))
            .forEach { assertFalse(it, EthernetTargets.validHost(it)) }
    }
}
