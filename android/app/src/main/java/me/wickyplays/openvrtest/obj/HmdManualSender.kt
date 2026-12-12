package me.wickyplays.openvrtest.obj

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.sin

fun eulerToQuat(yawDeg: Float, pitchDeg: Float): Quat {
    val halfY = Math.toRadians(yawDeg.toDouble()).toFloat() * 0.5f
    val halfP = Math.toRadians(pitchDeg.toDouble()).toFloat() * 0.5f
    val cy = cos(halfY)
    val sy = sin(halfY)
    val cp = cos(halfP)
    val sp = sin(halfP)
    return Quat(
        w = cy * cp,
        x = cy * sp,
        y = sy * cp,
        z = -sy * sp,
    ).normalized()
}

class HmdManualState {
    var px by mutableFloatStateOf(0.0f)
    var py by mutableFloatStateOf(1.60f)
    var pz by mutableFloatStateOf(0.0f)
    var yaw by mutableFloatStateOf(0.0f)
    var pitch by mutableFloatStateOf(0.0f)

    var offsetMode by mutableStateOf(false)
    var offsetPx by mutableFloatStateOf(0.0f)
    var offsetPy by mutableFloatStateOf(0.0f)
    var offsetPz by mutableFloatStateOf(0.0f)
    var offsetYaw by mutableFloatStateOf(0.0f)
    var offsetPitch by mutableFloatStateOf(0.0f)
}

class HeightOffsetState(initialOffsetY: Float = 0.0f) {
    var heightOffsetY by mutableFloatStateOf(initialOffsetY)
}

/**
 * Lightweight UDP sender for manual HMD pose, rotation-only, position-only, and HOFF offset packets
 * to MyHmdDriver (default port 9999).
 */
class HmdManualSender {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "HmdManualUdpThread").apply { isDaemon = true }
    }

    @Volatile private var socket: DatagramSocket? = null
    private var cachedHost: String? = null
    private var cachedAddr: InetAddress? = null

    private fun getSocket(): DatagramSocket {
        val existing = socket
        if (existing != null && !existing.isClosed) return existing
        return DatagramSocket().apply {
            runCatching { trafficClass = 0xB8 }
            socket = this
        }
    }

    private fun resolveAddr(host: String): InetAddress {
        val trimmed = host.trim()
        val prevHost = cachedHost
        val prevAddr = cachedAddr
        if (prevHost == trimmed && prevAddr != null) return prevAddr
        return InetAddress.getByName(trimmed).also {
            cachedHost = trimmed
            cachedAddr = it
        }
    }

    fun sendPose(host: String, port: Int, px: Float, py: Float, pz: Float, yawDeg: Float, pitchDeg: Float) {
        if (host.isBlank() || port !in 1..65535) return
        val q = eulerToQuat(yawDeg, pitchDeg)
        val payload = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(px)
            putFloat(py)
            putFloat(pz)
            putFloat(q.w)
            putFloat(q.x)
            putFloat(q.y)
            putFloat(q.z)
        }.array()
        enqueueSend(host, port, payload)
    }

    fun sendRotation(host: String, port: Int, yawDeg: Float, pitchDeg: Float) {
        if (host.isBlank() || port !in 1..65535) return
        val q = eulerToQuat(yawDeg, pitchDeg)
        val payload = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(q.w)
            putFloat(q.x)
            putFloat(q.y)
            putFloat(q.z)
        }.array()
        enqueueSend(host, port, payload)
    }

    fun sendPosition(host: String, port: Int, px: Float, py: Float, pz: Float) {
        if (host.isBlank() || port !in 1..65535) return
        val payload = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(px)
            putFloat(py)
            putFloat(pz)
        }.array()
        enqueueSend(host, port, payload)
    }

    fun sendOffset(host: String, port: Int, ox: Float, oy: Float, oz: Float, yawDeg: Float, pitchDeg: Float) {
        if (host.isBlank() || port !in 1..65535) return
        val q = eulerToQuat(yawDeg, pitchDeg)
        val payload = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).apply {
            put('H'.code.toByte())
            put('O'.code.toByte())
            put('F'.code.toByte())
            put('F'.code.toByte())
            putFloat(ox)
            putFloat(oy)
            putFloat(oz)
            putFloat(q.w)
            putFloat(q.x)
            putFloat(q.y)
            putFloat(q.z)
        }.array()
        enqueueSend(host, port, payload)
    }

    fun sendHeightOffset(host: String, ports: List<Int>, dy: Float) {
        if (host.isBlank()) return
        val payload = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
            put('Y'.code.toByte())
            put('O'.code.toByte())
            put('F'.code.toByte())
            put('F'.code.toByte())
            putFloat(dy)
        }.array()
        for (port in ports) {
            if (port in 1..65535) {
                enqueueSend(host, port, payload)
            }
        }
    }

    private fun enqueueSend(host: String, port: Int, payload: ByteArray) {
        runCatching {
            executor.execute {
                runCatching {
                    val addr = resolveAddr(host)
                    val pkt = DatagramPacket(payload, payload.size, addr, port)
                    getSocket().send(pkt)
                }
            }
        }
    }

    fun close() {
        runCatching { socket?.close() }
        socket = null
        executor.shutdownNow()
    }
}
