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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.wickyplays.openvrtest.obj.HeightOffsetState
import me.wickyplays.openvrtest.obj.HmdManualSender
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

private const val HEIGHT_SPEED_M_PER_SEC = 0.5f
private const val HEIGHT_MIN_M = -1.5f
private const val HEIGHT_MAX_M = 1.5f
private val HeightActiveColor = Color(0xFFF57C00)

private enum class HeightHoldAction {
    UP,
    DOWN,
}

@Composable
fun HeightControlScreen(
    pcIp: String,
    leftHandPort: Int,
    rightHandPort: Int,
    hmdPort: Int,
    heightState: HeightOffsetState,
    configLocked: Boolean,
    onOpenConfig: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val sender = remember { HmdManualSender() }

    DisposableEffect(sender) {
        onDispose { sender.close() }
    }

    val targetPorts = remember(leftHandPort, rightHandPort, hmdPort) {
        listOf(leftHandPort, rightHandPort, hmdPort).distinct()
    }

    var heldAction by remember { mutableStateOf<HeightHoldAction?>(null) }
    var pingStatus by remember { mutableStateOf("Not tested") }
    var pingColor by remember { mutableStateOf(Color.Gray) }
    var isPinging by remember { mutableStateOf(false) }

    fun applyHeight(newY: Float) {
        val clamped = newY.coerceIn(HEIGHT_MIN_M, HEIGHT_MAX_M)
        heightState.heightOffsetY = clamped
        sender.sendHeightOffset(pcIp.trim(), targetPorts, clamped)
    }

    // 60 Hz continuous update while Y+ or Y- is held
    LaunchedEffect(heldAction, pcIp, targetPorts) {
        val action = heldAction ?: return@LaunchedEffect
        val dt = 1f / 60f
        val dir = if (action == HeightHoldAction.UP) 1f else -1f
        while (heldAction == action) {
            applyHeight(heightState.heightOffsetY + dir * HEIGHT_SPEED_M_PER_SEC * dt)
            delay(16L)
        }
    }

    fun runPingAll() {
        val host = pcIp.trim()
        if (host.isEmpty()) {
            pingStatus = "Invalid IP"
            pingColor = Color(0xFFD32F2F)
            return
        }

        isPinging = true
        pingStatus = "Pinging L/HMD/R..."
        pingColor = Color(0xFFF57C00)

        scope.launch(Dispatchers.IO) {
            val targets = listOf(
                "L" to leftHandPort,
                "HMD" to hmdPort,
                "R" to rightHandPort,
            )
            val okNames = mutableListOf<String>()
            var maxRtt = 0.0

            val addr = runCatching { InetAddress.getByName(host) }.getOrNull()
            if (addr != null) {
                for ((label, port) in targets) {
                    if (port !in 1..65535) continue
                    runCatching {
                        DatagramSocket().use { sock ->
                            sock.soTimeout = 450
                            val sendBytes = "PING".toByteArray(Charsets.US_ASCII)
                            val t0 = System.nanoTime()
                            sock.send(DatagramPacket(sendBytes, sendBytes.size, addr, port))
                            val recvBuf = ByteArray(16)
                            val recvPkt = DatagramPacket(recvBuf, recvBuf.size)
                            sock.receive(recvPkt)
                            val rttMs = (System.nanoTime() - t0) / 1_000_000.0
                            val reply = String(recvPkt.data, 0, recvPkt.length, Charsets.US_ASCII)
                            if (reply == "PONG") {
                                okNames.add(label)
                                if (rttMs > maxRtt) maxRtt = rttMs
                            }
                        }
                    }
                }
            }

            withContext(Dispatchers.Main) {
                isPinging = false
                when {
                    okNames.size == 3 -> {
                        pingStatus = "All connected (${okNames.joinToString("/")} in %.1f ms)".format(maxRtt)
                        pingColor = Color(0xFF2E7D32)
                    }
                    okNames.isNotEmpty() -> {
                        pingStatus = "Partial: ${okNames.joinToString("/")} (%.1f ms)".format(maxRtt)
                        pingColor = Color(0xFFF57C00)
                    }
                    else -> {
                        pingStatus = "No response on L/HMD/R"
                        pingColor = Color(0xFFD32F2F)
                    }
                }
            }
        }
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
            text = "Player Height",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "Offsets both Hands and HMD vertically (Y)",
            style = MaterialTheme.typography.bodySmall,
            color = Color.Gray,
            textAlign = TextAlign.Center
        )

        // Config + Ping All row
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
                onClick = { runPingAll() },
                enabled = !isPinging,
                modifier = Modifier.weight(1f)
            ) {
                Text(if (isPinging) "Pinging..." else "Ping All")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "L:$leftHandPort • HMD:$hmdPort • R:$rightHandPort",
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

        // Large current height offset readout
        Text(
            text = "%+.2f m".format(heightState.heightOffsetY),
            style = MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.Bold,
            color = if (heightState.heightOffsetY != 0f) HeightActiveColor else MaterialTheme.colorScheme.onSurface
        )

        // Large Hold Y+ (Higher) button
        val idleColor = MaterialTheme.colorScheme.surfaceVariant
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = if (heldAction == HeightHoldAction.UP) HeightActiveColor else idleColor,
            contentColor = if (heldAction == HeightHoldAction.UP) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        heldAction = HeightHoldAction.UP
                        try {
                            waitForUpOrCancellation()
                        } finally {
                            if (heldAction == HeightHoldAction.UP) heldAction = null
                        }
                    }
                }
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = "▲▲  Y+  (Higher)",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Large Hold Y- (Lower) button
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = if (heldAction == HeightHoldAction.DOWN) HeightActiveColor else idleColor,
            contentColor = if (heldAction == HeightHoldAction.DOWN) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        heldAction = HeightHoldAction.DOWN
                        try {
                            waitForUpOrCancellation()
                        } finally {
                            if (heldAction == HeightHoldAction.DOWN) heldAction = null
                        }
                    }
                }
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = "▼▼  Y-  (Lower)",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Quick nudge buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { applyHeight(heightState.heightOffsetY - 0.10f) },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("-10cm", fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = { applyHeight(heightState.heightOffsetY - 0.05f) },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("-5cm", fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = { applyHeight(heightState.heightOffsetY + 0.05f) },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("+5cm", fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = { applyHeight(heightState.heightOffsetY + 0.10f) },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("+10cm", fontSize = 12.sp)
            }
        }

        // Direct height slider
        Slider(
            value = heightState.heightOffsetY,
            onValueChange = { applyHeight(it) },
            valueRange = HEIGHT_MIN_M..HEIGHT_MAX_M,
            modifier = Modifier.fillMaxWidth()
        )

        // Reset button
        Button(
            onClick = { applyHeight(0.0f) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Reset Height (0.00 m)")
        }
    }
}
