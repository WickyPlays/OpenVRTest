package me.wickyplays.openvrtest.obj

import androidx.compose.ui.graphics.Color
import me.wickyplays.openvrtest.enums.VrHand

/**
 * Thread-safe, lock-free holder for high-frequency tracking and input state so sensor
 * threads never touch Compose MutableState or the Main thread.
 */
class PoseStateHolder {
    @Volatile var latestGyroQuat: Quat = Quat()
    @Volatile var refGyroQuatInv: Quat = Quat()
    @Volatile var hasGyroOrigin: Boolean = false

    @Volatile var trigger: Float = 0f
    @Volatile var menu: Boolean = false
    @Volatile var grip: Boolean = false
    @Volatile var hand: VrHand = VrHand.RIGHT

    @Volatile var lastRelQuat: Quat = Quat()
    @Volatile var statusText: String = "Idle"
    @Volatile var statusColor: Color = Color.Gray

    fun resetOrigins() {
        hasGyroOrigin = false
        lastRelQuat = Quat()
    }

    fun recenter() {
        refGyroQuatInv = latestGyroQuat.conjugate()
    }
}
