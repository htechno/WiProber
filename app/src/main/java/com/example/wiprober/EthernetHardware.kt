package com.example.wiprober

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.TrafficStats
import android.os.Build
import android.system.Os
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.NetworkInterface
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal enum class UsbFunction { ETHERNET, HUB, OTHER }

internal fun usbFunction(model: String, deviceClass: Int, interfaces: List<Pair<Int, Int>>) = when {
    model in setOf("0bda:8152", "0bda:8153", "0bda:8156", "0b95:1790", "0b95:178a") ||
        interfaces.any { (type, subclass) -> type == UsbConstants.USB_CLASS_COMM &&
            subclass in setOf(0x06, 0x0c, 0x0d) } -> UsbFunction.ETHERNET
    deviceClass == UsbConstants.USB_CLASS_HUB ||
        interfaces.any { it.first == UsbConstants.USB_CLASS_HUB } -> UsbFunction.HUB
    else -> UsbFunction.OTHER
}

internal data class UsbPeripheral(val key: String, val model: String, val function: UsbFunction)

internal data class EthernetDriver(
    val name: String,
    val index: Int,
    val carrier: Boolean?,
    val speed: Int?,
    val duplex: String?,
    val denied: Boolean,
    val packets: Pair<Long?, Long?>,
    val bytes: Pair<Long?, Long?>,
    val errors: Pair<Long?, Long?>,
    val drops: Pair<Long?, Long?>,
    val crc: Long?,
    val sampledAt: Long = 0
) {
    /** Observed traffic in Mbit/s, never used as the negotiated link rate. */
    fun ratesSince(previous: EthernetDriver?): Pair<Double?, Double?> {
        if (previous == null || name != previous.name || index != previous.index ||
            carrier == false || previous.carrier == false) return null to null
        val duration = sampledAt - previous.sampledAt
        fun rate(now: Long?, before: Long?): Double? {
            if (duration <= 0 || before == null || now == null || now < before) return null
            return (now - before) * 0.008 / duration
        }
        return rate(bytes.first, previous.bytes.first) to rate(bytes.second, previous.bytes.second)
    }
}

internal data class EthernetHardwareSnapshot(
    val devices: List<UsbPeripheral> = emptyList(),
    val usbDenied: Boolean = false,
    val ports: List<EthernetDriver> = emptyList()
)

/** Passive inventory only. Never open a USB device, claim a function or detach its driver. */
internal class EthernetHardware(private val usb: UsbManager?) {
    private val forbidden = ConcurrentHashMap.newKeySet<String>()

    fun read(known: Set<String>, excluded: Set<String>): EthernetHardwareSnapshot {
        val devices = runCatching { usb?.deviceList?.values.orEmpty().map(::describe).sortedBy { it.key } }
        // Interface names alone never authorize probes. Some Android emulators use eth0 for cellular.
        val names = known.toMutableSet()
        runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList()?.map { it.name }
                ?.filterTo(names) { it.matches(Regex("eth[0-9]+|en[a-z0-9]+")) }
        }
        // Addressless interfaces can be absent from getNetworkInterfaces() on Android.
        for (i in 0..7) names.add("eth$i")
        val ports = (names - excluded).mapNotNull { name ->
            if (!name.matches(Regex("[a-zA-Z0-9_-][a-zA-Z0-9_.-]{0,14}"))) return@mapNotNull null
            val index = runCatching { Os.if_nametoindex(name) }.getOrNull() ?: return@mapNotNull null
            if (index <= 0) return@mapNotNull null
            driver(name, index)
        }
        return EthernetHardwareSnapshot(devices.getOrDefault(emptyList()), devices.isFailure, ports)
    }

    private fun describe(device: UsbDevice): UsbPeripheral {
        val interfaces = (0 until device.interfaceCount).map { device.getInterface(it) }
        val model = String.format(Locale.ROOT, "%04x:%04x", device.vendorId, device.productId)
        val function = usbFunction(model, device.deviceClass, interfaces.map { it.interfaceClass to it.interfaceSubclass })
        return UsbPeripheral(device.deviceName, model, function)
    }

    private fun driver(name: String, index: Int): EthernetDriver {
        val directory = File("/sys/class/net", name)
        fun field(attr: String): String? {
            val file = File(directory, attr)
            if (file.path in forbidden) return null
            return try {
                file.bufferedReader().use { it.readLine()?.trim() }
            } catch (e: FileNotFoundException) {
                if (e.message?.contains("EACCES") == true || e.message?.contains("EPERM") == true) forbidden.add(file.path)
                null
            } catch (_: SecurityException) {
                forbidden.add(file.path)
                null
            } catch (_: IOException) {
                null // e.g. EINVAL when an interface is administratively down.
            }
        }
        val carrier = when (field("carrier")) { "1" -> true; "0" -> false; else -> null }
        val speed = if (carrier == true) validSpeed(field("speed")) else null
        val duplex = if (carrier == true) field("duplex")?.takeIf { it == "full" || it == "half" } else null
        fun stat(key: String) = field("statistics/$key")?.toLongOrNull()?.takeIf { it >= 0 }
        fun count(read: () -> Long) = runCatching(read).getOrNull()?.takeIf { it >= 0 }
        val packets = count { TrafficStats.getRxPackets(name) } to count { TrafficStats.getTxPackets(name) }
        val bytes = if (Build.VERSION.SDK_INT >= 31) {
            count { TrafficStats.getRxBytes(name) } to count { TrafficStats.getTxBytes(name) }
        } else null to null
        return EthernetDriver(name, index, carrier, speed, duplex, File(directory, "carrier").path in forbidden,
            packets, bytes, stat("rx_errors") to stat("tx_errors"), stat("rx_dropped") to stat("tx_dropped"),
            stat("rx_crc_errors"), android.os.SystemClock.elapsedRealtime())
    }

    companion object {
        fun validSpeed(value: String?) = value?.toIntOrNull()?.takeIf { it > 0 && it != 65535 }
    }
}

/** Measure only observed carrier edges, never the time since opening the screen. */
internal class EthernetTiming {
    private var port: Pair<String, Int>? = null
    private var previous: Boolean? = null
    private var started: Long? = null
    var lastDown: Long? = null
        private set
    var addressDelay: Long? = null
        private set

    fun observe(id: Pair<String, Int>?, carrier: Boolean?, hasAddress: Boolean, elapsed: Long, wall: Long) {
        if (id != port) {
            port = id
            previous = null
            started = null
            addressDelay = null
            lastDown = null
        }
        if (carrier == true && previous == false) started = elapsed
        if (carrier == false) {
            if (previous == true) lastDown = wall
            started = null
            addressDelay = null
        }
        if (hasAddress && started != null) {
            addressDelay = elapsed - started!!
            started = null
        }
        previous = carrier
    }
}
