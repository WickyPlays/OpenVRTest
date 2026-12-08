package me.wickyplays.openvrtest.obj

import android.os.Process
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport

/**
 * Single dedicated UDP sender thread that coalesces rapid gyro/button updates into the latest
 * 22-byte HandRotInputPacket (qw, qx, qy, qz, trigger, menu, grip) without sending or
 * overwriting hand XYZ position (which is driven separately by MediaPipe / external tracking).
 */
class UdpPoseSender(
    private val host: String,
    private val port: Int,
    private val state: PoseStateHolder,
) {
    private val running = AtomicBoolean(false)
    private val dirty = AtomicBoolean(false)
    private var thread: Thread? = null
    @Volatile private var socket: DatagramSocket? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return

        thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            var sock: DatagramSocket? = null
            try {
                val addr = InetAddress.getByName(host)
                sock = DatagramSocket().apply {
                    // Request low-latency / Expedited Forwarding (DSCP EF) for Wi-Fi WMM prioritization
                    runCatching { trafficClass = 0xB8 }
                }
                socket = sock

                // HandRotInputPacket: 4 floats (quat) + 1 float (trigger) + 2 bytes (menu, grip) = 22 bytes
                val buf = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
                val packet = DatagramPacket(buf.array(), 22, addr, port)

                while (running.get()) {
                    if (!dirty.getAndSet(false)) {
                        LockSupport.park()
                        continue
                    }

                    val relQuat = (state.refGyroQuatInv * state.latestGyroQuat).normalized()
                    state.lastRelQuat = relQuat

                    packHandRotInputInto(
                        buf = buf,
                        q = relQuat,
                        trigger = state.trigger,
                        menu = state.menu,
                        grip = state.grip,
                    )
                    runCatching { sock.send(packet) }
                }
            } catch (_: Throwable) {
                // Socket closed or host unresolvable
            } finally {
                running.set(false)
                socket = null
                runCatching { sock?.close() }
            }
        }, "UdpPoseSenderThread").apply {
            isDaemon = true
            start()
        }
    }

    fun notifyUpdate() {
        if (!running.get()) return
        dirty.set(true)
        thread?.let { LockSupport.unpark(it) }
    }

    fun stop() {
        running.set(false)
        val t = thread
        thread = null
        t?.let { LockSupport.unpark(it) }
        runCatching { socket?.close() }
        runCatching { t?.join(500) }
    }

    private fun packHandRotInputInto(
        buf: ByteBuffer,
        q: Quat,
        trigger: Float,
        menu: Boolean,
        grip: Boolean,
    ) {
        buf.clear()
        buf.putFloat(q.w)
        buf.putFloat(q.x)
        buf.putFloat(q.y)
        buf.putFloat(q.z)
        buf.putFloat(trigger)
        buf.put(if (menu) 1.toByte() else 0.toByte())
        buf.put(if (grip) 1.toByte() else 0.toByte())
    }
}
