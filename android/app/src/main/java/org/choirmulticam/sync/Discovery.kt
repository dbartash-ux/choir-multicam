package org.choirmulticam.sync

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

const val DISCOVERY_PORT = 8765
const val CONTROL_PORT = 8766

/** A host announcement heard on the LAN. */
data class HostBeacon(
    val sessionId: String,
    val host: String,
    val port: Int,
    val hostDeviceId: String,
    val hostLabel: String,
    val receivedAtMs: Long,
)

private const val TAG = "ChoirDiscovery"

/**
 * Broadcasts the host beacon once per second while the host is armed or
 * recording. UDP broadcast rather than mDNS/NSD: it is one file of code and it
 * works on every hotspot and venue router we have tried.
 */
class BeaconBroadcaster(
    private val sessionId: String,
    private val hostDeviceId: String,
    private val hostLabel: String,
    private val discoveryPort: Int = DISCOVERY_PORT,
    private val controlPort: Int = CONTROL_PORT,
    private val intervalMs: Long = 1_000,
) {
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        stop()
        job = scope.launch(Dispatchers.IO) {
            while (isActive) {
                runCatching { sendOnce() }.onFailure { Log.w(TAG, "beacon send failed", it) }
                delay(intervalMs)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private fun sendOnce() {
        val payload = Protocol.beacon(sessionId, controlPort, hostDeviceId, hostLabel)
            .toByteArray(Charsets.UTF_8)
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.send(
                DatagramPacket(payload, payload.size, InetAddress.getByName("255.255.255.255"), discoveryPort),
            )
        }
    }
}

/** Listens for host beacons on the LAN. */
class BeaconListener(private val port: Int = DISCOVERY_PORT) {

    private var job: Job? = null

    fun start(scope: CoroutineScope, onBeacon: (HostBeacon) -> Unit) {
        stop()
        job = scope.launch(Dispatchers.IO) {
            val socket = try {
                DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 1_000
                    bind(InetSocketAddress(port))
                }
            } catch (t: Throwable) {
                Log.e(TAG, "cannot bind UDP :$port", t)
                return@launch
            }

            try {
                val buffer = ByteArray(2048)
                while (isActive) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (timeout: SocketTimeoutException) {
                        continue
                    }
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    runCatching {
                        val envelope = Protocol.decode(text)
                        if (envelope.type == Msg.BEACON) {
                            onBeacon(
                                HostBeacon(
                                    sessionId = envelope.str("sessionId"),
                                    host = packet.address?.hostAddress ?: "",
                                    port = envelope.long("port").toInt(),
                                    hostDeviceId = envelope.str("hostDeviceId"),
                                    hostLabel = envelope.optStr("hostLabel") ?: "",
                                    receivedAtMs = System.currentTimeMillis(),
                                ),
                            )
                        }
                    }.onFailure { Log.w(TAG, "bad beacon ignored: $text", it) }
                }
            } finally {
                socket.close()
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}
