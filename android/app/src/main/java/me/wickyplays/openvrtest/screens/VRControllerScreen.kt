package me.wickyplays.openvrtest.screens

import android.app.Activity
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.wickyplays.openvrtest.MainActivity
import me.wickyplays.openvrtest.enums.VrHand
import me.wickyplays.openvrtest.obj.HeightOffsetState
import me.wickyplays.openvrtest.obj.HmdManualState
import me.wickyplays.openvrtest.obj.PoseStateHolder
import me.wickyplays.openvrtest.obj.UdpPoseSender
import me.wickyplays.openvrtest.obj.androidQuatToOpenVr
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import androidx.core.content.edit
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun VrControllerScreen() {

    val context = LocalContext.current
    val activity = context as? Activity
    val mainActivity = context as? MainActivity
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("openvr_prefs", Context.MODE_PRIVATE) }

    var selectedTab by remember { mutableIntStateOf(0) }
    val hmdManualState = remember { HmdManualState() }
    val heightOffsetState = remember { HeightOffsetState() }

    var selectedHand by remember {
        val saved = prefs.getString("hand", VrHand.RIGHT.name)
        mutableStateOf(runCatching { VrHand.valueOf(saved ?: VrHand.RIGHT.name) }.getOrDefault(VrHand.RIGHT))
    }
    var pcIp by remember { mutableStateOf(prefs.getString("pc_ip", "192.168.1.100") ?: "192.168.1.100") }
    var portText by remember {
        mutableStateOf(
            prefs.getString("port_${selectedHand.name}", selectedHand.defaultPort.toString())
                ?: selectedHand.defaultPort.toString()
        )
    }
    var hmdPortText by remember { mutableStateOf(prefs.getString("port_HMD", "9999") ?: "9999") }
    var isStreaming by remember { mutableStateOf(false) }
    var vrVideoPortText by remember { mutableStateOf(prefs.getString("vr_video_port", "9996") ?: "9996") }
    var showVrScreen by remember { mutableStateOf(false) }
    var showConfigDialog by remember { mutableStateOf(false) }
    var lockVolumeButtons by remember { mutableStateOf(prefs.getBoolean("lock_volume_buttons", false)) }

    val posePortInt = portText.toIntOrNull()
    val hmdPortInt = hmdPortText.toIntOrNull()
    val vrVideoPortInt = vrVideoPortText.toIntOrNull()
    val vrPortError = when {
        vrVideoPortInt == null || vrVideoPortInt !in 1..65535 -> "Enter a valid port (1–65535)"
        vrVideoPortInt == posePortInt -> "VR port must differ from controller port ($posePortInt)"
        vrVideoPortInt == hmdPortInt -> "VR port must differ from HMD port ($hmdPortInt)"
        else -> null
    }

    var pingStatus by remember { mutableStateOf("Not tested") }
    var pingColor by remember { mutableStateOf(Color.Gray) }
    var isPinging by remember { mutableStateOf(false) }

    var trackingStatus by remember { mutableStateOf("Idle") }
    var trackingColor by remember { mutableStateOf(Color.Gray) }
    var quatDisplay by remember { mutableStateOf("1.00, 0.00, 0.00, 0.00") }

    val poseState = remember { PoseStateHolder() }

    var isMenuTouchDown by remember { mutableStateOf(false) }
    var isGripTouchDown by remember { mutableStateOf(false) }
    var isTriggerTouchDown by remember { mutableStateOf(false) }
    var isVolTriggerHeld by remember { mutableStateOf(false) }
    var isVolGripHeld by remember { mutableStateOf(false) }

    val effectiveTrigger = isTriggerTouchDown || isVolTriggerHeld
    val effectiveGrip = isGripTouchDown || isVolGripHeld

    SideEffect {
        poseState.hand = selectedHand
        poseState.menu = isMenuTouchDown
        poseState.grip = effectiveGrip
        poseState.trigger = if (effectiveTrigger) 1.0f else 0.0f
    }

    val keepAwake = isStreaming || showVrScreen
    DisposableEffect(keepAwake) {
        val window = activity?.window
        val wifiLock = if (keepAwake) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            runCatching {
                wifiManager?.createWifiLock(
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                    "OpenVRTest:UdpStreaming"
                )?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            null
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            runCatching {
                if (wifiLock?.isHeld == true) wifiLock.release()
            }
        }
    }

    val activeSenderState = remember { mutableStateOf<UdpPoseSender?>(null) }

    LaunchedEffect(isStreaming, isMenuTouchDown, effectiveGrip, effectiveTrigger) {
        if (isStreaming) {
            poseState.menu = isMenuTouchDown
            poseState.grip = effectiveGrip
            poseState.trigger = if (effectiveTrigger) 1.0f else 0.0f
            activeSenderState.value?.notifyUpdate()
        }
    }

    // Intercept hardware Volume Up/Down when locked to Trigger/Grip and prevent default system volume action
    DisposableEffect(mainActivity, lockVolumeButtons, showVrScreen) {
        if (lockVolumeButtons && !showVrScreen && mainActivity != null) {
            mainActivity.volumeKeyHandler = { event ->
                when (event.keyCode) {
                    KeyEvent.KEYCODE_VOLUME_UP -> {
                        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                            isVolTriggerHeld = true
                            poseState.trigger = 1.0f
                            if (isStreaming) activeSenderState.value?.notifyUpdate()
                        } else if (event.action == KeyEvent.ACTION_UP) {
                            isVolTriggerHeld = false
                            poseState.trigger = if (isTriggerTouchDown) 1.0f else 0.0f
                            if (isStreaming) activeSenderState.value?.notifyUpdate()
                        }
                        true
                    }
                    KeyEvent.KEYCODE_VOLUME_DOWN -> {
                        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                            isVolGripHeld = true
                            poseState.grip = true
                            if (isStreaming) activeSenderState.value?.notifyUpdate()
                        } else if (event.action == KeyEvent.ACTION_UP) {
                            isVolGripHeld = false
                            poseState.grip = isGripTouchDown
                            if (isStreaming) activeSenderState.value?.notifyUpdate()
                        }
                        true
                    }
                    else -> false
                }
            }
        } else {
            mainActivity?.volumeKeyHandler = null
            isVolTriggerHeld = false
            isVolGripHeld = false
        }
        onDispose {
            mainActivity?.volumeKeyHandler = null
            isVolTriggerHeld = false
            isVolGripHeld = false
        }
    }

    LaunchedEffect(isStreaming) {
        if (!isStreaming) return@LaunchedEffect
        while (true) {
            val q = poseState.lastRelQuat
            quatDisplay = "%.2f, %.2f, %.2f, %.2f".format(q.w, q.x, q.y, q.z)
            trackingStatus = poseState.statusText
            trackingColor = poseState.statusColor
            delay(100.milliseconds)
        }
    }

    DisposableEffect(isStreaming, pcIp, portText, selectedHand) {
        if (!isStreaming) {
            poseState.statusText = "Idle"
            poseState.statusColor = Color.Gray
            trackingStatus = "Idle"
            trackingColor = Color.Gray
            return@DisposableEffect onDispose {}
        }

        poseState.resetOrigins()

        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

        if (rotationSensor == null) {
            trackingStatus = "No gyro/rotation sensor found"
            trackingColor = Color(0xFFD32F2F)
            isStreaming = false
            return@DisposableEffect onDispose {}
        }

        val targetPort = portText.toIntOrNull() ?: selectedHand.defaultPort
        val sender = UdpPoseSender(pcIp.trim(), targetPort, poseState).also { it.start() }
        activeSenderState.value = sender

        // Run gyro callbacks on a dedicated high-priority HandlerThread (never the Main UI thread)
        val sensorThread = HandlerThread("GyroSensorThread", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply {
            start()
        }
        val sensorHandler = Handler(sensorThread.looper)

        val gyroListener = object : SensorEventListener {
            private val rawQuat = FloatArray(4)

            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getQuaternionFromVector(rawQuat, event.values)
                val vrQuat = androidQuatToOpenVr(rawQuat)
                poseState.latestGyroQuat = vrQuat
                if (!poseState.hasGyroOrigin) {
                    poseState.refGyroQuatInv = vrQuat.conjugate()
                    poseState.hasGyroOrigin = true
                }
                sender.notifyUpdate()
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        sensorManager.registerListener(
            gyroListener,
            rotationSensor,
            SensorManager.SENSOR_DELAY_GAME,
            sensorHandler
        )

        poseState.statusText = "Gyro: STREAMING (3DOF)"
        poseState.statusColor = Color(0xFF2E7D32)

        onDispose {
            sensorManager.unregisterListener(gyroListener)
            sensorThread.quitSafely()
            activeSenderState.value = null
            sender.stop()
        }
    }

    fun runPing() {
        val host = pcIp.trim()
        val port = portText.toIntOrNull()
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

    if (showVrScreen && vrVideoPortInt != null && vrPortError == null) {
        VrVideoScreen(
            pcHost = pcIp.trim(),
            port = vrVideoPortInt,
            hmdGyroPort = hmdPortInt ?: 9999,
            onBack = { showVrScreen = false }
        )
        return
    }

    val tabTitles = listOf("Hands", "HMD", "Height")
    val leftHandPortInt = if (selectedHand == VrHand.LEFT) {
        portText.toIntOrNull() ?: VrHand.LEFT.defaultPort
    } else {
        prefs.getString("port_${VrHand.LEFT.name}", VrHand.LEFT.defaultPort.toString())
            ?.toIntOrNull() ?: VrHand.LEFT.defaultPort
    }
    val rightHandPortInt = if (selectedHand == VrHand.RIGHT) {
        portText.toIntOrNull() ?: VrHand.RIGHT.defaultPort
    } else {
        prefs.getString("port_${VrHand.RIGHT.name}", VrHand.RIGHT.defaultPort.toString())
            ?.toIntOrNull() ?: VrHand.RIGHT.defaultPort
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
    ) {
        PrimaryTabRow(selectedTabIndex = selectedTab) {
            tabTitles.forEachIndexed { index, title ->
                Tab(
                    selected = selectedTab == index,
                    onClick = { selectedTab = index },
                    text = { Text(title) }
                )
            }
        }

        when (selectedTab) {
            1 -> {
                HmdControlScreen(
                    pcIp = pcIp,
                    hmdPortText = hmdPortText,
                    hmdState = hmdManualState,
                    configLocked = isStreaming,
                    onOpenConfig = { showConfigDialog = true },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                )
            }
            2 -> {
                HeightControlScreen(
                    pcIp = pcIp,
                    leftHandPort = leftHandPortInt,
                    rightHandPort = rightHandPortInt,
                    hmdPort = hmdPortInt ?: 9999,
                    heightState = heightOffsetState,
                    configLocked = isStreaming,
                    onOpenConfig = { showConfigDialog = true },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                )
            }
            else -> {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
        Text("OpenVR Hand Controller", style = MaterialTheme.typography.headlineSmall)

        // Hand selector (Left / Right)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            VrHand.entries.forEach { hand ->
                val isSelected = selectedHand == hand
                if (isSelected) {
                    Button(
                        onClick = {},
                        enabled = !isStreaming,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(hand.label)
                    }
                } else {
                    OutlinedButton(
                        onClick = {
                            selectedHand = hand
                            portText = prefs.getString("port_${hand.name}", hand.defaultPort.toString())
                                ?: hand.defaultPort.toString()
                            prefs.edit { putString("hand", hand.name) }
                        },
                        enabled = !isStreaming,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(hand.label)
                    }
                }
            }
        }

        // Config (locks all IP/Port fields once tracking starts) + Ping button next to it
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { showConfigDialog = true },
                enabled = !isStreaming,
                modifier = Modifier.weight(1f)
            ) {
                Text(if (isStreaming) "Config (Locked)" else "Config")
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
                text = "${pcIp.trim()}:$portText (VR:$vrVideoPortText)",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )
            Text(
                text = pingStatus,
                color = pingColor,
                style = MaterialTheme.typography.bodySmall
            )
        }

        // Start/Stop Streaming + Recenter
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    val nextStreaming = !isStreaming
                    isStreaming = nextStreaming
                    if (nextStreaming) showConfigDialog = false
                },
                modifier = Modifier.weight(2f),
                colors = if (isStreaming) {
                    ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.buttonColors()
                }
            ) {
                Text(if (isStreaming) "Stop Streaming" else "Start Streaming")
            }

            OutlinedButton(
                onClick = {
                    poseState.recenter()
                    if (isStreaming) activeSenderState.value?.notifyUpdate()
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("Recenter")
            }
        }

        // View VR Screen button
        Button(
            onClick = { showVrScreen = true },
            enabled = pcIp.trim().isNotEmpty() && vrPortError == null,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("View VR Screen")
        }

        if (vrPortError != null) {
            Text(
                text = vrPortError,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Toggle to lock Volume Up/Down to Trigger/Grip and prevent default system volume action
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Lock Vol Up/Down to Trigger/Grip",
                style = MaterialTheme.typography.bodyMedium
            )
            Switch(
                checked = lockVolumeButtons,
                onCheckedChange = { enabled ->
                    lockVolumeButtons = enabled
                    prefs.edit { putBoolean("lock_volume_buttons", enabled) }
                }
            )
        }

        Text(
            text = trackingStatus,
            color = trackingColor,
            style = MaterialTheme.typography.bodyMedium
        )
        Text(
            text = "${selectedHand.label} Quat: $quatDisplay",
            style = MaterialTheme.typography.bodySmall
        )

        Spacer(modifier = Modifier.height(4.dp))

        // Menu & Grip buttons (activate immediately on touch-down, release on lift)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                shape = ButtonDefaults.shape,
                color = if (isMenuTouchDown) Color(0xFF7B1FA2) else MaterialTheme.colorScheme.primary,
                contentColor = Color.White,
                modifier = Modifier
                    .weight(1f)
                    .height(64.dp)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            isMenuTouchDown = true
                            poseState.menu = true
                            activeSenderState.value?.notifyUpdate()
                            try {
                                waitForUpOrCancellation()
                            } finally {
                                isMenuTouchDown = false
                                poseState.menu = false
                                activeSenderState.value?.notifyUpdate()
                            }
                        }
                    }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = if (isMenuTouchDown) "MENU (ON)" else "HOLD MENU",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }

            Surface(
                shape = ButtonDefaults.shape,
                color = if (effectiveGrip) Color(0xFF00796B) else MaterialTheme.colorScheme.primary,
                contentColor = Color.White,
                modifier = Modifier
                    .weight(1f)
                    .height(64.dp)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            isGripTouchDown = true
                            poseState.grip = true
                            activeSenderState.value?.notifyUpdate()
                            try {
                                waitForUpOrCancellation()
                            } finally {
                                isGripTouchDown = false
                                poseState.grip = isVolGripHeld
                                activeSenderState.value?.notifyUpdate()
                            }
                        }
                    }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = if (effectiveGrip) "GRIP (ON)" else "HOLD GRIP",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }

        // Large Trigger Button (activates immediately on touch-down, releases on lift)
        Surface(
            shape = ButtonDefaults.shape,
            color = if (effectiveTrigger) Color(0xFFD32F2F) else MaterialTheme.colorScheme.primary,
            contentColor = Color.White,
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        isTriggerTouchDown = true
                        poseState.trigger = 1.0f
                        activeSenderState.value?.notifyUpdate()
                        try {
                            waitForUpOrCancellation()
                        } finally {
                            isTriggerTouchDown = false
                            poseState.trigger = if (isVolTriggerHeld) 1.0f else 0.0f
                            activeSenderState.value?.notifyUpdate()
                        }
                    }
                }
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = if (effectiveTrigger) "TRIGGERED!" else "TRIGGER",
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
                }
            }
        }
    }

    if (showConfigDialog && !isStreaming) {
        AlertDialog(
            onDismissRequest = { showConfigDialog = false },
            title = { Text("Network Config") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = pcIp,
                        onValueChange = {
                            pcIp = it
                            prefs.edit {putString("pc_ip", it)}
                        },
                        label = { Text("PC IPv4") },
                        enabled = !isStreaming,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = portText,
                        onValueChange = {
                            portText = it.filter { ch -> ch.isDigit() }
                            prefs.edit { putString("port_${selectedHand.name}", portText)}
                        },
                        label = { Text("${selectedHand.label} Port") },
                        enabled = !isStreaming,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = hmdPortText,
                        onValueChange = {
                            hmdPortText = it.filter { ch -> ch.isDigit() }
                            prefs.edit { putString("port_HMD", hmdPortText) }
                        },
                        label = { Text("HMD Port") },
                        enabled = !isStreaming,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = vrVideoPortText,
                        onValueChange = {
                            vrVideoPortText = it.filter { ch -> ch.isDigit() }
                            prefs.edit { putString("vr_video_port", vrVideoPortText)}
                        },
                        label = { Text("VR Port") },
                        enabled = !isStreaming && !showVrScreen,
                        isError = vrPortError != null,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (vrPortError != null) {
                        Text(
                            text = vrPortError,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = { showConfigDialog = false }) {
                    Text("Done")
                }
            }
        )
    }
}
