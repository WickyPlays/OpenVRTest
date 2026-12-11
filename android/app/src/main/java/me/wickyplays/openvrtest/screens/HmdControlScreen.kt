package me.wickyplays.openvrtest.screens

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.wickyplays.openvrtest.obj.HmdManualSender
import me.wickyplays.openvrtest.obj.HmdManualState
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

private enum class HmdAction {
    ROT_UP,
    ROT_DOWN,
    ROT_LEFT,
    ROT_RIGHT,
    MOVE_FWD,
    MOVE_BACK,
    MOVE_LEFT,
    MOVE_RIGHT,
    MOVE_UP,
    MOVE_DOWN,
}

private const val ROT_SPEED_DEG_PER_SEC = 60.0f
private const val MOVE_SPEED_M_PER_SEC = 0.5f

private val AmberAccent = Color(0xFFFFB300)
private val ActiveRotColor = Color(0xFF2E7D32)
private val ActiveMoveXZColor = Color(0xFF1976D2)
private val ActiveMoveYColor = Color(0xFFF57C00)

@Composable
fun HmdControlScreen(
    pcIp: String,
    hmdPortText: String,
    hmdState: HmdManualState,
    configLocked: Boolean,
    onOpenConfig: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val sender = remember { HmdManualSender() }

    DisposableEffect(sender) {
        onDispose { sender.close() }
    }

    val heldActions = remember { mutableStateListOf<HmdAction>() }

    var pingStatus by remember { mutableStateOf("Not tested") }
    var pingColor by remember { mutableStateOf(Color.Gray) }
    var isPinging by remember { mutableStateOf(false) }
    var statusText by remember {
        mutableStateOf("Big D-pad: Rotate | Mini D-pad: XZ | Side: Y")
    }

    val hmdPort = hmdPortText.toIntOrNull() ?: 9999

    // 60 Hz continuous update loop while any D-pad button is held
    val isAnyHeld by remember { derivedStateOf { heldActions.isNotEmpty() } }
    LaunchedEffect(isAnyHeld, pcIp, hmdPort) {
        if (!isAnyHeld) return@LaunchedEffect
        val dt = 1f / 60f
        while (heldActions.isNotEmpty()) {
            val host = pcIp.trim()
            val isOff = hmdState.offsetMode
            var rotChanged = false
            var posChanged = false

            if (HmdAction.ROT_LEFT in heldActions) {
                if (isOff) {
                    hmdState.offsetYaw = (hmdState.offsetYaw + ROT_SPEED_DEG_PER_SEC * dt).coerceIn(-180f, 180f)
                } else {
                    hmdState.yaw += ROT_SPEED_DEG_PER_SEC * dt
                }
                rotChanged = true
            }
            if (HmdAction.ROT_RIGHT in heldActions) {
                if (isOff) {
                    hmdState.offsetYaw = (hmdState.offsetYaw - ROT_SPEED_DEG_PER_SEC * dt).coerceIn(-180f, 180f)
                } else {
                    hmdState.yaw -= ROT_SPEED_DEG_PER_SEC * dt
                }
                rotChanged = true
            }
            if (HmdAction.ROT_UP in heldActions) {
                if (isOff) {
                    hmdState.offsetPitch = (hmdState.offsetPitch + ROT_SPEED_DEG_PER_SEC * dt).coerceIn(-85f, 85f)
                } else {
                    hmdState.pitch = (hmdState.pitch + ROT_SPEED_DEG_PER_SEC * dt).coerceIn(-85f, 85f)
                }
                rotChanged = true
            }
            if (HmdAction.ROT_DOWN in heldActions) {
                if (isOff) {
                    hmdState.offsetPitch = (hmdState.offsetPitch - ROT_SPEED_DEG_PER_SEC * dt).coerceIn(-85f, 85f)
                } else {
                    hmdState.pitch = (hmdState.pitch - ROT_SPEED_DEG_PER_SEC * dt).coerceIn(-85f, 85f)
                }
                rotChanged = true
            }

            if (HmdAction.MOVE_FWD in heldActions) {
                if (isOff) {
                    hmdState.offsetPz = (hmdState.offsetPz - MOVE_SPEED_M_PER_SEC * dt).coerceIn(-2.5f, 2.5f)
                } else {
                    hmdState.pz = (hmdState.pz - MOVE_SPEED_M_PER_SEC * dt).coerceIn(-2.5f, 2.5f)
                }
                posChanged = true
            }
            if (HmdAction.MOVE_BACK in heldActions) {
                if (isOff) {
                    hmdState.offsetPz = (hmdState.offsetPz + MOVE_SPEED_M_PER_SEC * dt).coerceIn(-2.5f, 2.5f)
                } else {
                    hmdState.pz = (hmdState.pz + MOVE_SPEED_M_PER_SEC * dt).coerceIn(-2.5f, 2.5f)
                }
                posChanged = true
            }
            if (HmdAction.MOVE_LEFT in heldActions) {
                if (isOff) {
                    hmdState.offsetPx = (hmdState.offsetPx - MOVE_SPEED_M_PER_SEC * dt).coerceIn(-2.0f, 2.0f)
                } else {
                    hmdState.px = (hmdState.px - MOVE_SPEED_M_PER_SEC * dt).coerceIn(-2.0f, 2.0f)
                }
                posChanged = true
            }
            if (HmdAction.MOVE_RIGHT in heldActions) {
                if (isOff) {
                    hmdState.offsetPx = (hmdState.offsetPx + MOVE_SPEED_M_PER_SEC * dt).coerceIn(-2.0f, 2.0f)
                } else {
                    hmdState.px = (hmdState.px + MOVE_SPEED_M_PER_SEC * dt).coerceIn(-2.0f, 2.0f)
                }
                posChanged = true
            }
            if (HmdAction.MOVE_UP in heldActions) {
                if (isOff) {
                    hmdState.offsetPy = (hmdState.offsetPy + MOVE_SPEED_M_PER_SEC * dt).coerceIn(-1.5f, 1.5f)
                } else {
                    hmdState.py = (hmdState.py + MOVE_SPEED_M_PER_SEC * dt).coerceIn(0.1f, 3.0f)
                }
                posChanged = true
            }
            if (HmdAction.MOVE_DOWN in heldActions) {
                if (isOff) {
                    hmdState.offsetPy = (hmdState.offsetPy - MOVE_SPEED_M_PER_SEC * dt).coerceIn(-1.5f, 1.5f)
                } else {
                    hmdState.py = (hmdState.py - MOVE_SPEED_M_PER_SEC * dt).coerceIn(0.1f, 3.0f)
                }
                posChanged = true
            }

            if (rotChanged || posChanged) {
                if (isOff) {
                    sender.sendOffset(
                        host,
                        hmdPort,
                        hmdState.offsetPx,
                        hmdState.offsetPy,
                        hmdState.offsetPz,
                        hmdState.offsetYaw,
                        hmdState.offsetPitch,
                    )
                } else if (rotChanged && posChanged) {
                    sender.sendPose(host, hmdPort, hmdState.px, hmdState.py, hmdState.pz, hmdState.yaw, hmdState.pitch)
                } else if (rotChanged) {
                    sender.sendRotation(host, hmdPort, hmdState.yaw, hmdState.pitch)
                } else {
                    sender.sendPosition(host, hmdPort, hmdState.px, hmdState.py, hmdState.pz)
                }
            }

            delay(16L)
        }
    }

    fun runPing() {
        val host = pcIp.trim()
        val port = hmdPortText.toIntOrNull()
        if (host.isEmpty() || port == null || port !in 1..65535) {
            pingStatus = "Invalid IP or Port"
            pingColor = Color(0xFFD32F2F)
            return
        }

        isPinging = true
        pingStatus = "Pinging $host:$port..."
        pingColor = Color(0xFFF57C00)

        scope.launch(Dispatchers.IO) {
            val result = runCatching {
                DatagramSocket().use { pingSocket ->
                    pingSocket.soTimeout = 600
                    val addr = InetAddress.getByName(host)
                    val sendBytes = "PING".toByteArray(Charsets.US_ASCII)
                    val t0 = System.nanoTime()
                    pingSocket.send(DatagramPacket(sendBytes, sendBytes.size, addr, port))

                    val recvBuf = ByteArray(16)
                    val recvPkt = DatagramPacket(recvBuf, recvBuf.size)
                    pingSocket.receive(recvPkt)
                    val rttMs = (System.nanoTime() - t0) / 1_000_000.0
                    val reply = String(recvPkt.data, 0, recvPkt.length, Charsets.US_ASCII)
                    Pair(reply, rttMs)
                }
            }

            withContext(Dispatchers.Main) {
                isPinging = false
                result.fold(
                    onSuccess = { (reply, rttMs) ->
                        if (reply == "PONG") {
                            pingStatus = "Connected! PONG in %.1f ms".format(rttMs)
                            pingColor = Color(0xFF2E7D32)
                        } else {
                            pingStatus = "Unexpected reply: $reply"
                            pingColor = Color(0xFFD32F2F)
                        }
                    },
                    onFailure = { err ->
                        pingStatus = "No response (${err.javaClass.simpleName})"
                        pingColor = Color(0xFFD32F2F)
                    }
                )
            }
        }
    }

    fun onActionDown(action: HmdAction) {
        if (action !in heldActions) {
            heldActions.add(action)
        }
        val prefix = if (hmdState.offsetMode) "HMD Offset" else "HMD"
        statusText = "$prefix: ${action.name}"
    }

    fun onActionUp(action: HmdAction) {
        heldActions.remove(action)
        val isOff = hmdState.offsetMode
        val prefix = if (isOff) "HMD Offset" else "HMD"
        val px = if (isOff) hmdState.offsetPx else hmdState.px
        val py = if (isOff) hmdState.offsetPy else hmdState.py
        val pz = if (isOff) hmdState.offsetPz else hmdState.pz
        val yaw = if (isOff) hmdState.offsetYaw else hmdState.yaw
        val pitch = if (isOff) hmdState.offsetPitch else hmdState.pitch
        statusText = "$prefix — Pos(%+.2f, %+.2f, %+.2f)  Rot(Y %+.1f°, P %+.1f°)".format(
            px, py, pz, yaw, pitch
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = if (hmdState.offsetMode) "HMD (Offset)" else "HMD",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = if (hmdState.offsetMode) AmberAccent else MaterialTheme.colorScheme.onSurface
        )

        // Config + Ping row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onOpenConfig,
                enabled = !configLocked,
                modifier = Modifier.weight(1f)
            ) {
                Text(if (configLocked) "Config (Locked)" else "Config")
            }

            OutlinedButton(
                onClick = { runPing() },
                enabled = !isPinging,
                modifier = Modifier.weight(1f)
            ) {
                Text(if (isPinging) "Pinging..." else "Ping")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "${pcIp.trim()}:$hmdPortText",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )
            Text(
                text = pingStatus,
                color = pingColor,
                style = MaterialTheme.typography.bodySmall
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        // Simulator-style D-pad cluster: Big outer rotation D-pad + nested mini XZ D-pad + right Y strip
        val bigIdleColor = MaterialTheme.colorScheme.surfaceVariant
        val miniIdleColor = MaterialTheme.colorScheme.secondaryContainer

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Big rotation D-pad with nested mini XZ D-pad
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                HoldPadButton(
                    label = "▲",
                    size = 56.dp,
                    fontSize = 22.sp,
                    cornerRadius = 12.dp,
                    isHeld = HmdAction.ROT_UP in heldActions,
                    idleColor = bigIdleColor,
                    activeColor = ActiveRotColor,
                    onDown = { onActionDown(HmdAction.ROT_UP) },
                    onUp = { onActionUp(HmdAction.ROT_UP) },
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HoldPadButton(
                        label = "◀",
                        size = 56.dp,
                        fontSize = 22.sp,
                        cornerRadius = 12.dp,
                        isHeld = HmdAction.ROT_LEFT in heldActions,
                        idleColor = bigIdleColor,
                        activeColor = ActiveRotColor,
                        onDown = { onActionDown(HmdAction.ROT_LEFT) },
                        onUp = { onActionUp(HmdAction.ROT_LEFT) },
                    )

                    // Nested Mini D-pad for horizontal XZ movement
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        HoldPadButton(
                            label = "▲",
                            size = 34.dp,
                            fontSize = 14.sp,
                            cornerRadius = 8.dp,
                            isHeld = HmdAction.MOVE_FWD in heldActions,
                            idleColor = miniIdleColor,
                            activeColor = ActiveMoveXZColor,
                            onDown = { onActionDown(HmdAction.MOVE_FWD) },
                            onUp = { onActionUp(HmdAction.MOVE_FWD) },
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            HoldPadButton(
                                label = "◀",
                                size = 34.dp,
                                fontSize = 14.sp,
                                cornerRadius = 8.dp,
                                isHeld = HmdAction.MOVE_LEFT in heldActions,
                                idleColor = miniIdleColor,
                                activeColor = ActiveMoveXZColor,
                                onDown = { onActionDown(HmdAction.MOVE_LEFT) },
                                onUp = { onActionUp(HmdAction.MOVE_LEFT) },
                            )
                            Box(
                                modifier = Modifier.size(34.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "XZ",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.Gray
                                )
                            }
                            HoldPadButton(
                                label = "▶",
                                size = 34.dp,
                                fontSize = 14.sp,
                                cornerRadius = 8.dp,
                                isHeld = HmdAction.MOVE_RIGHT in heldActions,
                                idleColor = miniIdleColor,
                                activeColor = ActiveMoveXZColor,
                                onDown = { onActionDown(HmdAction.MOVE_RIGHT) },
                                onUp = { onActionUp(HmdAction.MOVE_RIGHT) },
                            )
                        }
                        HoldPadButton(
                            label = "▼",
                            size = 34.dp,
                            fontSize = 14.sp,
                            cornerRadius = 8.dp,
                            isHeld = HmdAction.MOVE_BACK in heldActions,
                            idleColor = miniIdleColor,
                            activeColor = ActiveMoveXZColor,
                            onDown = { onActionDown(HmdAction.MOVE_BACK) },
                            onUp = { onActionUp(HmdAction.MOVE_BACK) },
                        )
                    }

                    HoldPadButton(
                        label = "▶",
                        size = 56.dp,
                        fontSize = 22.sp,
                        cornerRadius = 12.dp,
                        isHeld = HmdAction.ROT_RIGHT in heldActions,
                        idleColor = bigIdleColor,
                        activeColor = ActiveRotColor,
                        onDown = { onActionDown(HmdAction.ROT_RIGHT) },
                        onUp = { onActionUp(HmdAction.ROT_RIGHT) },
                    )
                }

                HoldPadButton(
                    label = "▼",
                    size = 56.dp,
                    fontSize = 22.sp,
                    cornerRadius = 12.dp,
                    isHeld = HmdAction.ROT_DOWN in heldActions,
                    idleColor = bigIdleColor,
                    activeColor = ActiveRotColor,
                    onDown = { onActionDown(HmdAction.ROT_DOWN) },
                    onUp = { onActionUp(HmdAction.ROT_DOWN) },
                )
            }

            // Dedicated vertical Y strip
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Y",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.Gray
                )
                HoldPadButton(
                    label = "▲▲",
                    size = 48.dp,
                    fontSize = 14.sp,
                    cornerRadius = 10.dp,
                    isHeld = HmdAction.MOVE_UP in heldActions,
                    idleColor = bigIdleColor,
                    activeColor = ActiveMoveYColor,
                    onDown = { onActionDown(HmdAction.MOVE_UP) },
                    onUp = { onActionUp(HmdAction.MOVE_UP) },
                )
                HoldPadButton(
                    label = "▼▼",
                    size = 48.dp,
                    fontSize = 14.sp,
                    cornerRadius = 10.dp,
                    isHeld = HmdAction.MOVE_DOWN in heldActions,
                    idleColor = bigIdleColor,
                    activeColor = ActiveMoveYColor,
                    onDown = { onActionDown(HmdAction.MOVE_DOWN) },
                    onUp = { onActionUp(HmdAction.MOVE_DOWN) },
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // Recenter (rotation only) + Reset HMD / Reset Offset
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    val host = pcIp.trim()
                    if (hmdState.offsetMode) {
                        // Recenter rotation only for HMD offset (preserves offset XYZ)
                        hmdState.offsetYaw = 0.0f
                        hmdState.offsetPitch = 0.0f
                        sender.sendOffset(
                            host,
                            hmdPort,
                            hmdState.offsetPx,
                            hmdState.offsetPy,
                            hmdState.offsetPz,
                            0.0f,
                            0.0f,
                        )
                        statusText = "Recentered HMD Offset rotation"
                    } else {
                        // Recenter rotation only for HMD (preserves HMD XYZ)
                        hmdState.yaw = 0.0f
                        hmdState.pitch = 0.0f
                        sender.sendRotation(host, hmdPort, 0.0f, 0.0f)
                        statusText = "Recentered HMD rotation"
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("Recenter")
            }

            OutlinedButton(
                onClick = {
                    val host = pcIp.trim()
                    if (hmdState.offsetMode) {
                        hmdState.offsetPx = 0.0f
                        hmdState.offsetPy = 0.0f
                        hmdState.offsetPz = 0.0f
                        hmdState.offsetYaw = 0.0f
                        hmdState.offsetPitch = 0.0f
                        sender.sendOffset(host, hmdPort, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f)
                        statusText = "Reset HMD Offset"
                    } else {
                        hmdState.px = 0.0f
                        hmdState.py = 1.60f
                        hmdState.pz = 0.0f
                        hmdState.yaw = 0.0f
                        hmdState.pitch = 0.0f
                        sender.sendPose(host, hmdPort, 0.0f, 1.60f, 0.0f, 0.0f, 0.0f)
                        statusText = "Reset HMD"
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Text(if (hmdState.offsetMode) "Reset Offset" else "Reset HMD")
            }
        }

        // Offset mode switch (matching simulator)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Offset",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = if (hmdState.offsetMode) AmberAccent else MaterialTheme.colorScheme.onSurface
            )
            Switch(
                checked = hmdState.offsetMode,
                onCheckedChange = { enabled ->
                    hmdState.offsetMode = enabled
                    statusText = if (enabled) {
                        "HMD Offset Mode ON — D-pad adjusts HMD offset"
                    } else {
                        "HMD Offset Mode OFF — D-pad returned to normal HMD control"
                    }
                }
            )
        }

        // Live Pose & Offset readouts
        Text(
            text = "HMD: (%+.2f, %+.2f, %+.2f)  Y:%+.0f°  P:%+.0f°".format(
                hmdState.px, hmdState.py, hmdState.pz, hmdState.yaw, hmdState.pitch
            ),
            style = MaterialTheme.typography.bodySmall,
            color = if (!hmdState.offsetMode) MaterialTheme.colorScheme.onSurface else Color.Gray
        )
        Text(
            text = "Offset: (%+.2f, %+.2f, %+.2f)  Y:%+.0f°  P:%+.0f°".format(
                hmdState.offsetPx, hmdState.offsetPy, hmdState.offsetPz, hmdState.offsetYaw, hmdState.offsetPitch
            ),
            style = MaterialTheme.typography.bodySmall,
            color = if (hmdState.offsetMode) AmberAccent else Color.Gray
        )
        Text(
            text = statusText,
            style = MaterialTheme.typography.bodySmall,
            color = Color.Gray,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun HoldPadButton(
    label: String,
    size: Dp,
    fontSize: TextUnit,
    cornerRadius: Dp,
    isHeld: Boolean,
    idleColor: Color,
    activeColor: Color,
    onDown: () -> Unit,
    onUp: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(cornerRadius),
        color = if (isHeld) activeColor else idleColor,
        contentColor = if (isHeld) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .size(size)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    onDown()
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        onUp()
                    }
                }
            }
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                fontSize = fontSize,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
