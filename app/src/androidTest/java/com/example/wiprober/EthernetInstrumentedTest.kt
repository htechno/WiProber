package com.example.wiprober

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class EthernetInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager = context.getSystemService(ConnectivityManager::class.java)

    @Test fun standaloneScreenSurvivesRecreationAndReleasesResultsInBackground() {
        ActivityScenario.launch(EthernetActivity::class.java).use { screen ->
            screen.onActivity {
                val model = ViewModelProvider(it)[EthernetViewModel::class.java]
                model.apply(EthernetTargets(host = "example.org"))
                model.selectTcpTarget(2)
            }
            screen.recreate()
            SystemClock.sleep(1200)
            screen.onActivity {
                val state = ViewModelProvider(it)[EthernetViewModel::class.java].state.value
                assertNull(state.registrationError)
                assertEquals("example.org", state.targets.host)
                assertEquals(state.targets.ipv6, it.findViewById<TextView>(R.id.targets).text.toString())
                if (state.choices.isEmpty()) {
                    assertTrue(state.report.checks.isEmpty())
                    assertFalse(it.findViewById<TextView>(R.id.measure).isEnabled)
                }
                Log.i(TAG, "networks=${state.choices.size}, active port=${state.driver?.name}")
            }
            screen.moveToState(Lifecycle.State.CREATED)
            screen.onActivity {
                val state = ViewModelProvider(it)[EthernetViewModel::class.java].state.value
                assertNull(state.selected)
                assertEquals(2, state.tcpTarget)
                assertEquals(EthernetReport(), state.report)
            }
            screen.moveToState(Lifecycle.State.RESUMED)
        }
    }

    @Test fun packetSocketIsUnavailableToOrdinaryAppUid() {
        // Protocol 0, no receive attempt or traffic capture. No shell identity or USB claim.
        try {
            val fd = Os.socket(OsConstants.AF_PACKET, OsConstants.SOCK_DGRAM, 0)
            Os.close(fd)
            fail("Unexpected packet socket permission in the app process")
        } catch (e: ErrnoException) {
            Log.i(TAG, "API=${Build.VERSION.SDK_INT} uid=${Os.getuid()} packet_socket errno=${e.errno}")
            assertTrue(e.errno == OsConstants.EACCES || e.errno == OsConstants.EPERM)
        }
    }

    /** Explicit opt-in on a test emulator. Exercises socket APIs, never the product path selector. */
    @Test fun emulatorNetworkTransportSmokeTest() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("ethernetTransportSmoke") == "true")
        val network = requireNotNull(manager.activeNetwork)
        val caps = requireNotNull(manager.getNetworkCapabilities(network))
        assumeTrue(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        assertFalse(isWired(caps))
        val boundBefore = manager.boundNetworkForProcess
        val path = requireNotNull(manager.getLinkProperties(network)).ethernetPath(network)
        val driver = EthernetHardware(null).read(setOfNotNull(path.iface), emptySet()).ports
        Log.i(TAG, "Control transport Wi-Fi · path=$path · driver=$driver")
        val provider = EthernetSockets(network, path.iface)
        runBlocking {
            val gateway = provider.gateways(path.gateways)
            val targets = EthernetTargets()
            val tcp = provider.internet(path, targets, true)
            val tcp6 = provider.internet(path, targets, false)
            val dns = provider.resolve(targets.host)
            val web = dns.answers.firstOrNull { it is java.net.Inet4Address }?.let { provider.https(targets.host, it) }
            Log.i(TAG, "Bound control sockets · gateway=$gateway · v4=$tcp · v6=$tcp6 · dns=$dns · https=$web")
            assertEquals(EthernetStatus.PASS, gateway.status)
            assertEquals(EthernetStatus.PASS, tcp.status)
            assertTrue(dns.ok)
            assertNotNull(web?.http)
            val quality = EthernetQuality(targets.ipv4, List(5) { provider.tcp(targets.ipv4, 443) })
            Log.i(TAG, "TCP 443 · connected=${quality.successes}/5 median=${quality.median} max=${quality.maximum}")
            assertTrue(quality.successes > 0)
            assertTrue(quality.maximum!! >= quality.median!!)
        }
        assertEquals(boundBefore, manager.boundNetworkForProcess)
    }

    /** Run only on a disposable, dual-transport AVD with the explicit test argument. */
    @Test fun lostNetworkDoesNotUseRemainingDefault() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("ethernetLossSmoke") == "true")
        assumeTrue(Build.MODEL.startsWith("sdk_gphone"))
        val original = requireNotNull(manager.activeNetwork)
        assumeTrue(manager.getNetworkCapabilities(original)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true)
        val targets = EthernetTargets()
        val old = EthernetSockets(original, manager.getLinkProperties(original)?.interfaceName)
        fun wifi(mode: String) {
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("svc wifi $mode"))
                .use { it.readBytes() }
        }
        fun waitFor(condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 15_000
            while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(150)
            assertTrue(condition())
        }
        try {
            wifi("disable")
            waitFor {
                manager.getNetworkCapabilities(original) == null &&
                    manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
            }
            val mobile = requireNotNull(manager.activeNetwork)
            val control = EthernetSockets(mobile, manager.getLinkProperties(mobile)?.interfaceName)
            runBlocking {
                val controlDns = control.resolve(targets.host)
                val ip = controlDns.answers.first { it is java.net.Inet4Address }
                val controlWeb = control.https(targets.host, ip)
                val tcp = old.tcp(targets.ipv4, 443)
                val web = old.https(targets.host, ip)
                val dns = old.resolve(targets.host)
                Log.i(TAG, "After loss · mobile HTTP=${controlWeb.http} · previous TCP=${tcp.issue}, HTTPS=${web.issue}, DNS=${dns.issue}")
                assertNotNull(controlWeb.http)
                assertFalse(tcp.ok)
                assertFalse(web.ok)
                assertFalse(dns.ok)
            }
        } finally {
            wifi("enable")
            waitFor { manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
        }
    }

    companion object { private const val TAG = "EthernetTest" }
}
