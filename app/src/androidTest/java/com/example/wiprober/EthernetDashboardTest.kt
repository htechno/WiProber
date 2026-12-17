package com.example.wiprober

import android.net.InetAddresses
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.descendants
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import com.example.wiprober.databinding.ActivityEthernetBinding
import org.junit.Assert.*
import org.junit.Test

class EthernetDashboardTest {
    private fun sample(): EthernetScreen {
        val targets = EthernetTargets(host = "example.org")
        val host = targets.host
        val gateway = "192.0.2.1"
        val gateway6 = "fe80::1"
        val path = EthernetPath(1, "eth0", listOf(
            EthernetAddress(InetAddresses.parseNumericAddress("192.0.2.100"), 24),
            EthernetAddress(InetAddresses.parseNumericAddress("2001:db8:0:1:abcd:8f:987a:1234"), 64),
            EthernetAddress(InetAddresses.parseNumericAddress("fe80::23"), 64)
        ), listOf(gateway, gateway6).map(InetAddresses::parseNumericAddress),
            listOf(gateway, "2001:db8::53"), dhcp = gateway, mtu = 1500, routes = listOf("0.0.0.0/0 -> $gateway"))
        val network = WiredNetwork(path, validated = true, portal = false, blocked = false)
        val driver = EthernetDriver("eth0", 8, true, 1000, "full", false,
            1_088L to 1_321L, 296000L to 1500000L, 0L to 0L, 0L to 0L, 0L)
        val now = 1_800_000_000_000L
        fun pass(attempt: EthernetAttempt) = EthernetResult(EthernetStatus.PASS, listOf(attempt), checkedAt = now)
        val report = EthernetReport(mapOf(
            EthernetCheck.DHCP to pass(EthernetAttempt(gateway, EthernetMethod.DHCP)),
            EthernetCheck.GATEWAY4 to pass(EthernetAttempt(gateway, EthernetMethod.ICMP, 0.6)),
            EthernetCheck.GATEWAY6 to EthernetResult(EthernetStatus.LIMITED, listOf(
                EthernetAttempt(gateway6, EthernetMethod.ICMP, issue = EthernetIssue.TIMEOUT),
                EthernetAttempt(gateway6, EthernetMethod.TCP53, issue = EthernetIssue.TIMEOUT)
            ), EthernetIssue.UNCONFIRMED, now),
            EthernetCheck.IPV4 to pass(EthernetAttempt(targets.ipv4, EthernetMethod.TCP443, 23.1)),
            EthernetCheck.IPV6 to pass(EthernetAttempt(targets.ipv6, EthernetMethod.TCP443, 31.7)),
            EthernetCheck.DNS to pass(EthernetAttempt(host, EthernetMethod.DNS, 14.2,
                answers = listOf("192.0.2.9", "2001:db8::9").map(InetAddresses::parseNumericAddress))),
            EthernetCheck.HTTPS to pass(EthernetAttempt("https://$host/ · 192.0.2.9", EthernetMethod.HTTPS, http = 200))
        ), quality = EthernetQuality("192.0.2.9", List(5) { EthernetAttempt("192.0.2.9", EthernetMethod.TCP443, 19.0 + it) }),
            completedAt = now, echoes = mapOf(gateway to GatewayEchoStats(3, totalMs = 1.8),
                gateway6 to GatewayEchoStats(timeouts = 3)))
        return EthernetScreen(choices = listOf(network), selected = network, targets = targets, driver = driver,
            report = report, trafficRates = 0.12 to 1.43, addressDelay = 2700)
    }

    private fun ViewGroup.labels() = descendants.filterIsInstance<TextView>().map { it.text.toString() }.toList()

    @Test fun dualStackServicesAndDetailsResetTogether() {
        ActivityScenario.launch(EthernetActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val binding = ActivityEthernetBinding.inflate(activity.layoutInflater)
                val dashboard = EthernetDashboard(binding)
                val state = sample()
                dashboard.render(state)
                with(binding) {
                    assertEquals(7, services.rows.childCount)
                    assertTrue(services.rows.labels().containsAll(listOf(
                        activity.getString(R.string.ethernet_gateway4),
                        activity.getString(R.string.ethernet_gateway6),
                        activity.getString(R.string.ethernet_unconfirmed), "HTTP 200")))
                    assertTrue(dns.rows.labels().containsAll(listOf("192.0.2.9", "2001:db8::9")))
                    assertEquals(2, echo.rows.childCount)
                    assertTrue(config.action.isVisible)
                    assertTrue(config.rows.labels().contains(activity.getString(R.string.ethernet_dhcp_server)))
                    assertTrue(counters.root.isVisible)
                    assertEquals(3, quality.childCount)
                    assertTrue(measure.isEnabled)
                    dashboard.render(EthernetScreen())
                    assertFalse(measure.isEnabled)
                    assertFalse(services.rows.labels().contains("HTTP 200"))
                    assertFalse(dns.root.isVisible)
                    assertFalse(config.root.isVisible)
                    assertFalse(counters.root.isVisible)
                    assertFalse(echo.root.isVisible)
                    assertEquals(0, quality.childCount)
                }
            }
        }
    }

    @Test fun dnsFailureLeavesNumericSuccessVisibleAndClearsPreviousRecords() {
        ActivityScenario.launch(EthernetActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val binding = ActivityEthernetBinding.inflate(activity.layoutInflater)
                val dashboard = EthernetDashboard(binding)
                val state = sample()
                dashboard.render(state)
                val failed = EthernetResult(EthernetStatus.FAILED, listOf(
                    EthernetAttempt(state.targets.host, EthernetMethod.DNS, issue = EthernetIssue.DNS)))
                val checks = state.report.checks + mapOf(
                    EthernetCheck.DNS to failed, EthernetCheck.HTTPS to failed.copy(issue = EthernetIssue.DNS))
                dashboard.render(state.copy(report = state.report.copy(checks = checks)))
                with(binding) {
                    assertTrue(services.rows.labels().contains(activity.getString(R.string.ethernet_dns_error)))
                    assertTrue(services.rows.labels().contains(activity.getString(R.string.ethernet_ms, 23.1)))
                    assertTrue(diagram.labels().contains(activity.getString(R.string.ethernet_tcp_only)))
                    assertFalse(dns.rows.labels().contains("192.0.2.9"))
                    assertTrue(dns.rows.labels().contains(activity.getString(R.string.ethernet_servers)))
                }
            }
        }
    }
}
