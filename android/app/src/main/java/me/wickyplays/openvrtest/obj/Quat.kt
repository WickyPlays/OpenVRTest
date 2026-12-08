package me.wickyplays.openvrtest.obj

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class Quat(val w: Float = 1f, val x: Float = 0f, val y: Float = 0f, val z: Float = 0f) {
    fun conjugate(): Quat = Quat(w, -x, -y, -z)

    fun normalized(): Quat {
        val len = sqrt(w * w + x * x + y * y + z * z)
        return if (len > 1e-6f) Quat(w / len, x / len, y / len, z / len) else Quat(1f, 0f, 0f, 0f)
    }

    operator fun times(o: Quat): Quat = Quat(
        w = w * o.w - x * o.x - y * o.y - z * o.z,
        x = w * o.x + x * o.w + y * o.z - z * o.y,
        y = w * o.y - x * o.z + y * o.w + z * o.x,
        z = w * o.z + x * o.y - y * o.x + z * o.w,
    )

    fun rotate(v: Vec3): Vec3 {
        val qv = Quat(0f, v.x, v.y, v.z)
        val r = this * qv * conjugate()
        return Vec3(r.x, r.y, r.z)
    }
}

fun androidQuatToOpenVr(raw: FloatArray): Quat {
    return Quat(
        w = raw[0],
        x = raw[1],
        y = raw[3],
        z = -raw[2],
    ).normalized()
}

/**
 * Extracts a pure horizontal (Y-axis) yaw-alignment quaternion from a world pose so that:
 * - World +Y (vertical up/down) is ALWAYS preserved untouched (never swaps X/Y).
 * - Horizontal XZ movement is aligned to the direction the phone was pointing at Recenter.
 */
fun horizontalYawAlignQuat(poseQuat: Quat): Quat {
    // Use rear-camera forward (-Z) when held upright, or top-of-phone (+Y) when held flat
    val backForward = poseQuat.rotate(Vec3(0f, 0f, -1f))
    val forward = if (abs(backForward.y) < 0.7f) {
        backForward
    } else {
        poseQuat.rotate(Vec3(0f, 1f, 0f))
    }
    val horizLen = sqrt(forward.x * forward.x + forward.z * forward.z)
    if (horizLen < 1e-4f) return Quat()
    val fx = forward.x / horizLen
    val fz = forward.z / horizLen
    val theta = atan2(fx, -fz)
    val half = theta * 0.5f
    return Quat(cos(half), 0f, sin(half), 0f)
}
