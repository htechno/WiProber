package com.example.wiprober

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class WiredNetwork(
    val path: EthernetPath,
    val validated: Boolean,
    val portal: Boolean,
    val blocked: Boolean
)

internal fun selectWiredNetwork(choices: List<WiredNetwork>, preferred: Long?): WiredNetwork? =
    if (preferred == null) choices.singleOrNull() else choices.find { it.path.handle == preferred }

internal data class EthernetScreen(
    val hardware: EthernetHardwareSnapshot = EthernetHardwareSnapshot(),
    val choices: List<WiredNetwork> = emptyList(),
    val selected: WiredNetwork? = null,
    val driver: EthernetDriver? = null,
    val registrationError: EthernetIssue? = null,
    val targets: EthernetTargets = EthernetTargets(),
    val tcpTarget: Int = 0,
    val report: EthernetReport = EthernetReport(),
    val trafficRates: Pair<Double?, Double?> = null to null,
    val lastDown: Long? = null,
    val addressDelay: Long? = null
) {
    val tcpOptions get() = listOf(targets.host, targets.ipv4, targets.ipv6)
    val canProbe get() = selected != null && !selected.blocked &&
        selected.path.addresses.isNotEmpty() && driver?.carrier != false
}

internal fun isWired(caps: NetworkCapabilities) =
    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
        !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)

internal fun LinkProperties.ethernetPath(network: Network) = EthernetPath(
    network.networkHandle, interfaceName,
    linkAddresses.filterNot { it.address.isLoopbackAddress || it.address.isAnyLocalAddress }
        .map { EthernetAddress(it.address, it.prefixLength) },
    routes.filter { it.hasGateway() }.mapNotNull { it.gateway }.distinct(),
    dnsServers.mapNotNull { it.hostAddress }, dhcpServerAddress?.hostAddress,
    isPrivateDnsActive, privateDnsServerName, mtu, routes.map { it.toString() }
)

/** One foreground owner. Android callbacks and result publication are serialized on main. */
class EthernetViewModel(app: Application) : AndroidViewModel(app) {
    private val cm = app.getSystemService(ConnectivityManager::class.java)
    private val hardware = EthernetHardware(app.getSystemService(UsbManager::class.java))
    private val mutable = MutableStateFlow(EthernetScreen())
    internal val state = mutable.asStateFlow()
    private val session = EthernetSession(viewModelScope, System::currentTimeMillis) {
        mutable.value = mutable.value.copy(report = it)
    }
    private var timing = EthernetTiming()
    private var watch: Watch? = null
    private var keepAlive: ConnectivityManager.NetworkCallback? = null
    private var poll: Job? = null
    private var preferred: Long? = null
    private var activePath: EthernetPath? = null
    private var usbRegistered = false
    private var inventoryReady = false

    private class Seen {
        var caps: NetworkCapabilities? = null
        var path: EthernetPath? = null
        var blocked = false
    }

    private inner class Watch : ConnectivityManager.NetworkCallback() {
        val seen = linkedMapOf<Network, Seen>()

        override fun onAvailable(network: Network) {
            if (watch !== this) return
            seen[network] = Seen()
            refresh()
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (watch !== this) return
            seen[network]?.caps = caps
            refresh()
        }

        override fun onLinkPropertiesChanged(network: Network, props: LinkProperties) {
            if (watch !== this) return
            seen[network]?.path = props.ethernetPath(network)
            refresh()
        }

        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
            if (watch !== this) return
            seen[network]?.blocked = blocked
            refresh()
        }

        override fun onLost(network: Network) {
            if (watch !== this) return
            seen.remove(network)
            refresh()
        }
    }

    private val usbChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (poll == null) return
            // There is no public VID/PID -> Network mapping. Forget all results on a hotplug.
            resetPath()
            timing = EthernetTiming()
            inventoryReady = false
            mutable.value = EthernetScreen(targets = state.value.targets, tcpTarget = state.value.tcpTarget)
            watchNetworks()
            pollHardware()
        }
    }

    fun start() {
        if (poll != null) return
        val filter = IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        try {
            ContextCompat.registerReceiver(getApplication<Application>(), usbChanges, filter,
                ContextCompat.RECEIVER_NOT_EXPORTED)
            usbRegistered = true
        } catch (_: SecurityException) {
            // Periodic enumeration still detects device changes.
        }
        watchNetworks()
        // A passive listener alone cannot keep an unvalidated secondary network up.
        // This request has no INTERNET requirement and never binds the process.
        val ethernet = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        val hold = object : ConnectivityManager.NetworkCallback() {}
        try {
            cm.requestNetwork(ethernet, hold)
            keepAlive = hold
        } catch (_: RuntimeException) {
            // Still observe networks already available to this UID.
        }
        pollHardware()
    }

    private fun watchNetworks() {
        watch?.let { cm.unregisterNetworkCallback(it) }
        val callback = Watch()
        watch = callback
        // No INTERNET/VALIDATED requirement. Also observe non-wired names so an eth0 used by
        // cellular cannot masquerade as an addressless Ethernet port during hardware discovery.
        val request = NetworkRequest.Builder().clearCapabilities()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        try {
            cm.registerNetworkCallback(request, callback, Handler(Looper.getMainLooper()))
        } catch (e: RuntimeException) {
            watch = null
            mutable.value = state.value.copy(registrationError =
                if (e is SecurityException) EthernetIssue.DENIED else EthernetIssue.IO)
        }
    }

    private fun pollHardware() {
        poll?.cancel()
        poll = viewModelScope.launch {
            while (isActive) {
                val snapshot = watch?.seen?.values.orEmpty()
                val known = snapshot.mapNotNull { it.path?.iface }.toSet()
                val excluded = excludedNames()
                val next = withContext(Dispatchers.IO) { hardware.read(known, excluded) }
                val old = state.value.hardware
                if (inventoryReady && old.devices != next.devices) {
                    resetPath()
                    timing = EthernetTiming()
                    watchNetworks()
                }
                inventoryReady = true
                refresh(next)
                delay(1000)
            }
        }
    }

    private fun excludedNames() = watch?.seen?.values.orEmpty()
        .filter { it.caps?.let(::isWired) != true }.mapNotNull { it.path?.iface }.toSet()

    private fun refresh(inventory: EthernetHardwareSnapshot = state.value.hardware) {
        val paths = watch?.seen.orEmpty().mapNotNull { (network, seen) ->
            val caps = seen.caps?.takeIf(::isWired) ?: return@mapNotNull null
            val path = seen.path ?: return@mapNotNull null
            network to WiredNetwork(path, caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL), seen.blocked)
        }.toMap()
        val choices = paths.values.toList()
        val selected = selectWiredNetwork(choices, preferred)
        val excluded = excludedNames()
        val available = inventory.copy(ports = inventory.ports.filterNot { it.name in excluded })
        val driver = if (choices.isEmpty()) {
            available.ports.singleOrNull()?.takeIf {
                available.devices.any { device -> device.function == UsbFunction.ETHERNET } || it.carrier != null
            }
        } else available.ports.find { it.name == selected?.path?.iface }
        val old = state.value
        if (old.driver != null && driver != null && old.driver.index != driver.index) resetPath()
        timing.observe(driver?.let { it.name to it.index }, driver?.carrier,
            selected?.path?.addresses?.isNotEmpty() == true, SystemClock.elapsedRealtime(), System.currentTimeMillis())
        val rates = when {
            driver == null || old.selected?.path?.handle != selected?.path?.handle -> null to null
            driver.sampledAt == old.driver?.sampledAt -> old.trafficRates
            else -> driver.ratesSince(old.driver)
        }
        val next = state.value.copy(hardware = available, choices = choices, selected = selected, driver = driver,
            trafficRates = rates,
            lastDown = timing.lastDown, addressDelay = timing.addressDelay)
        val path = selected?.path?.takeIf { next.canProbe && inventoryReady }
        if (path == activePath) {
            mutable.value = next
            return
        }
        resetPath()
        mutable.value = next.copy(report = EthernetReport())
        if (path != null) {
            val network = paths.entries.single { it.value == selected }.key
            activePath = path
            session.start(path, next.targets, EthernetSockets(network, path.iface))
        }
    }

    fun choose(handle: Long) {
        if (state.value.choices.none { it.path.handle == handle }) return
        preferred = handle
        refresh()
    }

    internal fun apply(targets: EthernetTargets) {
        if (state.value.targets == targets) return
        resetPath()
        mutable.value = state.value.copy(targets = targets)
        refresh()
    }

    fun selectTcpTarget(index: Int) {
        if (state.value.report.measuring || index == state.value.tcpTarget) return
        session.clearQuality()
        mutable.value = state.value.copy(tcpTarget = index)
    }

    fun measure() {
        val screen = state.value
        session.measure(screen.tcpOptions[screen.tcpTarget], screen.tcpTarget == 0)
    }

    fun refreshChecks() = session.refreshNow()

    private fun resetPath() {
        activePath = null
        session.clear()
    }

    fun stop() {
        poll?.cancel()
        poll = null
        inventoryReady = false
        resetPath()
        val previous = watch
        watch = null
        if (previous != null) cm.unregisterNetworkCallback(previous)
        keepAlive?.let { cm.unregisterNetworkCallback(it) }
        keepAlive = null
        if (usbRegistered) getApplication<Application>().unregisterReceiver(usbChanges)
        usbRegistered = false
        timing = EthernetTiming()
        mutable.value = EthernetScreen(targets = state.value.targets, tcpTarget = state.value.tcpTarget)
    }

    override fun onCleared() = stop()
}
