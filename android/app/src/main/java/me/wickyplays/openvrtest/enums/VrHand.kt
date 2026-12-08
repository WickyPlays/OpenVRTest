package me.wickyplays.openvrtest.enums

enum class VrHand(
    val label: String,
    val defaultPort: Int,
) {
    LEFT("Left Hand", 9997),
    RIGHT("Right Hand", 9998),
}
