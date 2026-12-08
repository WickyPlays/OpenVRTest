package me.wickyplays.openvrtest.obj

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Surface
import android.view.WindowManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Reads the phone's rotation-vector gyro sensor, remaps it for the current display orientation
 * (portrait or landscape), converts it to OpenVR's HMD coordinate frame, and streams 16-byte
 * little-endian HmdRotPacket (qw, qx, qy, qz) frames over UDP to MyHmdDriver (default port 9999).
 */
class HmdGyroSender(
    private val context: Context,
    private val host: String,
    private val port: Int = 9999,
) {
    private val running = AtomicBoolean(false)
    private val dirty = AtomicBoolean(false)
    private val posDirty = AtomicBoolean(false)

    @Volatile private var latestQuat = Quat()
    @Volatile private var lastWorldQuat = Quat()
    @Volatile private var hasWorldQuat = false
    @Volatile private var hasYawOrigin = false
    @Volatile private var yawAlignQuat = Quat()
    @Volatile private var yawOffsetQuat = Quat()
    @Volatile private var pitchOffsetQuat = Quat()
    @Volatile private var posX = 0.0f
    @Volatile private var posY = 1.60f
    @Volatile private var posZ = 0.0f
    @Volatile private var socket: DatagramSocket? = null

    fun recenter() {
        hasYawOrigin = false
    }

    fun setRotationOffset(yawDeg: Float, pitchDeg: Float) {
        val halfY = Math.toRadians(yawDeg.toDouble()).toFloat() * 0.5f
        val halfP = Math.toRadians(pitchDeg.toDouble()).toFloat() * 0.5f
        yawOffsetQuat = Quat(cos(halfY), 0f, sin(halfY), 0f).normalized()
        pitchOffsetQuat = Quat(cos(halfP), sin(halfP), 0f, 0f).normalized()
        if (hasWorldQuat) {
            latestQuat = (yawOffsetQuat * yawAlignQuat * lastWorldQuat * pitchOffsetQuat).normalized()
            dirty.set(true)
            sendThread?.let { LockSupport.unpark(it) }
        }
    }

    fun sendPosition(x: Float, y: Float, z: Float) {
        posX = x
        posY = y
        posZ = z
        posDirty.set(true)
        sendThread?.let { LockSupport.unpark(it) }
    }

    private var sendThread: Thread? = null
    private var sensorThread: HandlerThread? = null
    private var sensorManager: SensorManager? = null
    private var sensorListener: SensorEventListener? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        hasYawOrigin = false
        yawAlignQuat = Quat()

        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val rotSensor = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (rotSensor == null) {
            running.set(false)
            return
        }
        sensorManager = sm

        sendThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            var sock: DatagramSocket? = null
            try {
                val addr = InetAddress.getByName(host)
                sock = DatagramSocket().apply {
                    runCatching { trafficClass = 0xB8 }
                }
                socket = sock

                // HmdRotPacket: 4 little-endian floats (qw, qx, qy, qz) = 16 bytes
                val rotBuf = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                val rotPacket = DatagramPacket(rotBuf.array(), 16, addr, port)

                // Position-only packet: 3 little-endian floats (px, py, pz) = 12 bytes
                val posBuf = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                val posPacket = DatagramPacket(posBuf.array(), 12, addr, port)

                while (running.get()) {
                    val sendRot = dirty.getAndSet(false)
                    val sendPos = posDirty.getAndSet(false)
                    if (!sendRot && !sendPos) {
                        LockSupport.park()
                        continue
                    }

                    if (sendRot) {
                        val q = latestQuat
                        rotBuf.clear()
                        rotBuf.putFloat(q.w)
                        rotBuf.putFloat(q.x)
                        rotBuf.putFloat(q.y)
                        rotBuf.putFloat(q.z)
                        runCatching { sock.send(rotPacket) }
                    }

                    if (sendPos) {
                        posBuf.clear()
                        posBuf.putFloat(posX)
                        posBuf.putFloat(posY)
                        posBuf.putFloat(posZ)
                        runCatching { sock.send(posPacket) }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                socket = null
                runCatching { sock?.close() }
            }
        }, "HmdGyroUdpThread").apply {
            isDaemon = true
            start()
        }

        val st = HandlerThread("HmdGyroSensorThread", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply {
            start()
        }
        sensorThread = st

        val listener = object : SensorEventListener {
            private val rawR = FloatArray(9)
            private val remappedR = FloatArray(9)

            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(rawR, event.values)

                when (getDisplayRotation()) {
                    Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(
                        rawR, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, remappedR
                    )
                    Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(
                        rawR, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, remappedR
                    )
                    Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(
                        rawR, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, remappedR
                    )
                    else -> System.arraycopy(rawR, 0, remappedR, 0, 9)
                }

                // Convert Earth (East, North, Up) -> OpenVR World (Right, Up, -Forward)
                val worldQuat = rotationMatrixToQuat(
                    m00 = remappedR[0], m01 = remappedR[1], m02 = remappedR[2],
                    m10 = remappedR[6], m11 = remappedR[7], m12 = remappedR[8],
                    m20 = -remappedR[3], m21 = -remappedR[4], m22 = -remappedR[5],
                )

                lastWorldQuat = worldQuat
                hasWorldQuat = true

                if (!hasYawOrigin) {
                    yawAlignQuat = horizontalYawAlignQuat(worldQuat)
                    hasYawOrigin = true
                }

                // Apply yaw calibration in world space (left) and pitch calibration in head-local space (right)
                // so Up/Down calibration always tilts up/down regardless of which direction the user is facing.
                latestQuat = (yawOffsetQuat * yawAlignQuat * worldQuat * pitchOffsetQuat).normalized()
                dirty.set(true)
                sendThread?.let { LockSupport.unpark(it) }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensorListener = listener

        sm.registerListener(listener, rotSensor, SensorManager.SENSOR_DELAY_GAME, Handler(st.looper))
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        sensorListener?.let { sensorManager?.unregisterListener(it) }
        sensorListener = null
        sensorManager = null
        sensorThread?.quitSafely()
        sensorThread = null

        val t = sendThread
        sendThread = null
        t?.let { LockSupport.unpark(it) }
        runCatching { socket?.close() }
        runCatching { t?.join(300) }
    }

    @Suppress("DEPRECATION")
    private fun getDisplayRotation(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { context.display?.rotation }.getOrNull() ?: Surface.ROTATION_0
        } else {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            wm?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        }
    }

    private fun rotationMatrixToQuat(
        m00: Float, m01: Float, m02: Float,
        m10: Float, m11: Float, m12: Float,
        m20: Float, m21: Float, m22: Float,
    ): Quat {
        val trace = m00 + m11 + m22
        val w: Float
        val x: Float
        val y: Float
        val z: Float

        if (trace > 0f) {
            val s = sqrt(trace + 1.0f) * 2f
            w = 0.25f * s
            x = (m21 - m12) / s
            y = (m02 - m20) / s
            z = (m10 - m01) / s
        } else if (m00 > m11 && m00 > m22) {
            val s = sqrt(1.0f + m00 - m11 - m22) * 2f
            w = (m21 - m12) / s
            x = 0.25f * s
            y = (m01 + m10) / s
            z = (m02 + m20) / s
        } else if (m11 > m22) {
            val s = sqrt(1.0f + m11 - m00 - m22) * 2f
            w = (m02 - m20) / s
            x = (m01 + m10) / s
            y = 0.25f * s
            z = (m12 + m21) / s
        } else {
            val s = sqrt(1.0f + m22 - m00 - m11) * 2f
            w = (m10 - m01) / s
            x = (m02 + m20) / s
            y = (m12 + m21) / s
            z = 0.25f * s
        }
        return Quat(w, x, y, z).normalized()
    }
}
