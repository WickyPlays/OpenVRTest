package me.wickyplays.openvrtest.obj

data class Vec3(val x: Float = 0f, val y: Float = 0f, val z: Float = 0f) {
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
}
