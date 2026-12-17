package com.example.wiprober

import android.net.DnsResolver
import android.net.InetAddresses
import android.net.Network
import android.os.CancellationSignal
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructTimeval
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InterruptedIOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.resume

/** No default resolver, proxy, process binding, pooled connection or redirect on this path. */
internal class EthernetSockets(private val network: Network, private val iface: String?) : EthernetProbes {
    private val worker = Dispatchers.IO.asExecutor()

    override suspend fun resolve(host: String): EthernetAttempt {
        val attempt = EthernetAttempt(host, EthernetMethod.DNS)
        val signal = CancellationSignal()
        return withTimeoutOrNull(4500) {
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { signal.cancel() }
                val start = SystemClock.elapsedRealtimeNanos()
                val callback = object : DnsResolver.Callback<List<InetAddress>> {
                    override fun onAnswer(answer: List<InetAddress>, rcode: Int) {
                        val addresses = answer.filterNot { it.isLoopbackAddress || it.isAnyLocalAddress || it.isMulticastAddress }
                        continuation.resume(if (rcode == 0 && addresses.isNotEmpty())
                            attempt.copy(millis = elapsed(start), answers = addresses)
                        else attempt.copy(issue = EthernetIssue.DNS))
                    }

                    override fun onError(error: DnsResolver.DnsException) {
                        continuation.resume(attempt.copy(issue = failure(error, EthernetIssue.DNS)))
                    }
                }
                // Resolver setup can also involve IPC. Invoke it off the main thread.
                worker.execute {
                    if (continuation.isActive) try {
                        DnsResolver.getInstance().query(network, host, DnsResolver.FLAG_NO_CACHE_LOOKUP,
                            worker, signal, callback)
                    } catch (e: Exception) {
                        continuation.resume(attempt.copy(issue = failure(e, EthernetIssue.DNS)))
                    }
                }
            }
        } ?: attempt.copy(issue = EthernetIssue.TIMEOUT)
    }

    override suspend fun tcp(literal: String, port: Int): EthernetAttempt {
        val attempt = EthernetAttempt(literal, if (port == 53) EthernetMethod.TCP53 else EthernetMethod.TCP443)
        return connect(attempt, literal, port, 1800) { _, ms -> attempt.copy(millis = ms) }
    }

    override suspend fun https(host: String, address: InetAddress): EthernetAttempt {
        val ip = address.hostAddress!!
        val attempt = EthernetAttempt("https://$host/ · $ip", EthernetMethod.HTTPS)
        return connect(attempt, ip, 443, 4200) { socket, _ ->
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            (factory.createSocket(socket, host, 443, true) as SSLSocket).use { tls ->
                tls.soTimeout = 2300
                tls.sslParameters = tls.sslParameters.apply {
                    endpointIdentificationAlgorithm = "HTTPS"
                    serverNames = listOf(SNIHostName(host))
                }
                tls.startHandshake()
                tls.outputStream.write("HEAD / HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                val input = tls.inputStream.buffered()
                val line = StringBuilder()
                while (line.length < 4096) {
                    val byte = input.read()
                    if (byte < 0) break
                    if (byte == 10) {
                        val status = Regex("""HTTP/1\.[01] ([1-5]\d\d)(?: .*|$)""")
                            .matchEntire(line.toString().trimEnd())?.groupValues?.get(1)?.toInt()
                        if (status != null) return@connect attempt.copy(http = status)
                        break
                    }
                    line.append(byte.toChar())
                }
                attempt.copy(issue = EthernetIssue.HTTP)
            }
        }
    }

    private suspend fun connect(
        attempt: EthernetAttempt, ip: String, port: Int, deadline: Long,
        connected: (Socket, Double) -> EthernetAttempt
    ): EthernetAttempt = withTimeoutOrNull(deadline) {
        suspendCancellableCoroutine { continuation ->
            worker.execute {
                if (!continuation.isActive) return@execute
                val result = try {
                    val peer = InetSocketAddress(scoped(InetAddresses.parseNumericAddress(ip.substringBefore('%'))), port)
                    Socket(Proxy.NO_PROXY).use { socket ->
                        continuation.invokeOnCancellation { runCatching { socket.close() } }
                        network.bindSocket(socket)
                        val start = SystemClock.elapsedRealtimeNanos()
                        socket.connect(peer, 1500)
                        connected(socket, elapsed(start))
                    }
                } catch (e: Exception) {
                    attempt.copy(issue = failure(e))
                }
                continuation.resume(result)
            }
        }
    } ?: attempt.copy(issue = EthernetIssue.TIMEOUT)

    private fun scoped(ip: InetAddress): InetAddress {
        if (ip.isLoopbackAddress || ip.isAnyLocalAddress || ip.isMulticastAddress) throw NoRouteToHostException()
        if (ip !is Inet6Address || !ip.isLinkLocalAddress) return ip
        val index = iface?.let(Os::if_nametoindex)?.takeIf { it > 0 } ?: throw NoRouteToHostException()
        return Inet6Address.getByAddress(null, ip.address, index)
    }

    override suspend fun echo(ip: InetAddress): EthernetAttempt {
        val attempt = EthernetAttempt(ip.hostAddress!!, EthernetMethod.ICMP)
        return withTimeoutOrNull(1100) {
            suspendCancellableCoroutine { continuation ->
                worker.execute {
                    if (!continuation.isActive) return@execute
                    val result = try {
                        val peer = scoped(ip)
                        val v4 = ip is Inet4Address
                        val fd = Os.socket(if (v4) OsConstants.AF_INET else OsConstants.AF_INET6,
                            OsConstants.SOCK_DGRAM, if (v4) OsConstants.IPPROTO_ICMP else OsConstants.IPPROTO_ICMPV6)
                        val closed = AtomicBoolean()
                        fun close() {
                            if (closed.compareAndSet(false, true)) runCatching { Os.close(fd) }
                        }
                        continuation.invokeOnCancellation { close() }
                        // A connected ping socket matches the peer and kernel-assigned identifier.
                        try {
                            network.bindSocket(fd)
                            Os.connect(fd, peer, 0)
                            val timeout = StructTimeval.fromMillis(750)
                            Os.setsockoptTimeval(fd, OsConstants.SOL_SOCKET, OsConstants.SO_RCVTIMEO, timeout)
                            Os.setsockoptTimeval(fd, OsConstants.SOL_SOCKET, OsConstants.SO_SNDTIMEO, timeout)
                            val packet = ByteArray(8)
                            packet[0] = (if (v4) OsConstants.ICMP_ECHO else OsConstants.ICMP6_ECHO_REQUEST).toByte()
                            packet[7] = 1
                            val start = SystemClock.elapsedRealtimeNanos()
                            Os.write(fd, packet, 0, packet.size)
                            val reply = ByteArray(64)
                            val length = Os.read(fd, reply, 0, reply.size)
                            val type = if (v4) OsConstants.ICMP_ECHOREPLY else OsConstants.ICMP6_ECHO_REPLY
                            if (length >= 8 && reply[0] == type.toByte() && reply[1].toInt() == 0 &&
                                reply[6] == packet[6] && reply[7] == packet[7]) attempt.copy(millis = elapsed(start))
                            else attempt.copy(issue = EthernetIssue.IO)
                        } finally {
                            close()
                        }
                    } catch (e: Exception) {
                        attempt.copy(issue = failure(e))
                    }
                    continuation.resume(result)
                }
            }
        } ?: attempt.copy(issue = EthernetIssue.TIMEOUT)
    }

    private fun elapsed(start: Long) = (SystemClock.elapsedRealtimeNanos() - start) / 1e6

    private fun failure(error: Throwable, fallback: EthernetIssue = EthernetIssue.IO): EthernetIssue {
        val causes = generateSequence(error) { it.cause }.take(8).toList()
        val errno = causes.filterIsInstance<ErrnoException>().firstOrNull()?.errno
        return when {
            causes.any { it is SecurityException } || errno == OsConstants.EACCES || errno == OsConstants.EPERM ->
                EthernetIssue.DENIED
            errno == OsConstants.ECONNREFUSED -> EthernetIssue.REFUSED
            errno == OsConstants.ETIMEDOUT || errno == OsConstants.EAGAIN || causes.any { it is InterruptedIOException } ->
                EthernetIssue.TIMEOUT
            errno == OsConstants.ENETUNREACH || errno == OsConstants.EHOSTUNREACH ||
                error is NoRouteToHostException -> EthernetIssue.NO_ROUTE
            error is SSLException -> EthernetIssue.TLS
            else -> fallback
        }
    }
}
