package me.wickyplays.openvrtest.screens

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Handler
import android.os.Looper
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import me.wickyplays.openvrtest.R
import me.wickyplays.openvrtest.obj.HmdGyroSender
import me.wickyplays.openvrtest.obj.VrVideoReceiver
import androidx.core.content.edit

private val DisconnectedBgColor = Color(0xFF1E1E1E)

@Composable
fun VrVideoScreen(
    pcHost: String,
    port: Int = 9996,
    hmdGyroPort: Int = 9999,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val activity = context as? Activity
    val prefs = remember { context.getSharedPreferences("openvr_prefs", Context.MODE_PRIVATE) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val receiverHolder = remember(pcHost, port) { arrayOfNulls<VrVideoReceiver>(1) }
    val gyroSenderState = remember { mutableStateOf<HmdGyroSender?>(null) }

    var isStreaming by remember(pcHost, port) { mutableStateOf(false) }
    var showOffsetPanel by remember { mutableStateOf(false) }

    var yawOffsetDeg by remember { mutableFloatStateOf(prefs.getFloat("hmd_yaw_offset", 0f)) }
    var pitchOffsetDeg by remember { mutableFloatStateOf(prefs.getFloat("hmd_pitch_offset", 0f)) }
    var hmdPosX by remember { mutableFloatStateOf(prefs.getFloat("hmd_pos_x", 0.0f)) }
    var hmdPosY by remember { mutableFloatStateOf(prefs.getFloat("hmd_pos_y", 1.60f)) }
    var hmdPosZ by remember { mutableFloatStateOf(prefs.getFloat("hmd_pos_z", 0.0f)) }

    DisposableEffect(pcHost, hmdGyroPort) {
        val gyroSender = HmdGyroSender(
            context = context,
            host = pcHost,
            port = hmdGyroPort
        ).also {
            it.setRotationOffset(yawOffsetDeg, pitchOffsetDeg)
            it.start()
        }
        gyroSenderState.value = gyroSender

        onDispose {
            gyroSenderState.value = null
            gyroSender.stop()
        }
    }

    DisposableEffect(activity) {
        val prevOrientation = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE

        val window = activity?.window
        val prevCutoutMode = window?.attributes?.layoutInDisplayCutoutMode
        if (window != null) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (activity != null && prevOrientation != null) {
                activity.requestedOrientation = prevOrientation
            }
            if (window != null) {
                if (prevCutoutMode != null) {
                    window.attributes = window.attributes.apply {
                        layoutInDisplayCutoutMode = prevCutoutMode
                    }
                }
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    DisposableEffect(pcHost, port) {
        onDispose {
            receiverHolder[0]?.stop()
            receiverHolder[0] = null
        }
    }

    fun updateRotOffset(newYaw: Float, newPitch: Float) {
        yawOffsetDeg = newYaw.coerceIn(-180f, 180f)
        pitchOffsetDeg = newPitch.coerceIn(-85f, 85f)
        prefs.edit {
            putFloat("hmd_yaw_offset", yawOffsetDeg)
                .putFloat("hmd_pitch_offset", pitchOffsetDeg)
        }
        gyroSenderState.value?.setRotationOffset(yawOffsetDeg, pitchOffsetDeg)
    }

    fun updatePosOffset(nx: Float, ny: Float, nz: Float) {
        hmdPosX = nx.coerceIn(-2.0f, 2.0f)
        hmdPosY = ny.coerceIn(0.2f, 3.0f)
        hmdPosZ = nz.coerceIn(-2.5f, 2.5f)
        prefs.edit {
            putFloat("hmd_pos_x", hmdPosX)
                .putFloat("hmd_pos_y", hmdPosY)
                .putFloat("hmd_pos_z", hmdPosZ)
        }
        gyroSenderState.value?.sendPosition(hmdPosX, hmdPosY, hmdPosZ)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(if (isStreaming) Color.Black else DisconnectedBgColor),
        contentAlignment = Alignment.Center
    ) {
        // Keep 16:9 aspect ratio centered so ultra-wide phones don't stretch the eyes
        AndroidView(
            modifier = Modifier
                .fillMaxHeight()
                .aspectRatio(16f / 9f),
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            receiverHolder[0]?.stop()
                            receiverHolder[0] = VrVideoReceiver(
                                host = pcHost,
                                port = port,
                                surface = holder.surface,
                                onStreamingChanged = { streaming ->
                                    mainHandler.post { isStreaming = streaming }
                                }
                            ).also { it.start() }
                        }

                        override fun surfaceChanged(
                            holder: SurfaceHolder,
                            format: Int,
                            width: Int,
                            height: Int
                        ) = Unit

                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            receiverHolder[0]?.stop()
                            receiverHolder[0] = null
                            mainHandler.post { isStreaming = false }
                        }
                    })
                }
            }
        )

        if (!isStreaming) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(DisconnectedBgColor),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Disconnected",
                    color = Color.White,
                    style = MaterialTheme.typography.titleLarge
                )
            }
        }

        // Top-left small Back icon button
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .align(Alignment.TopStart)
                .safeDrawingPadding()
                .padding(8.dp)
                .size(36.dp)
                .background(Color.Black.copy(alpha = 0.5f), CircleShape)
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_arrow_back),
                contentDescription = "Back",
                tint = Color.White,
                modifier = Modifier.size(20.dp)
            )
        }

        // Top-right small HMD Offset toggle icon button
        IconButton(
            onClick = { showOffsetPanel = !showOffsetPanel },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .safeDrawingPadding()
                .padding(8.dp)
                .size(36.dp)
                .background(
                    if (showOffsetPanel) MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                    else Color.Black.copy(alpha = 0.5f),
                    CircleShape
                )
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_tune),
                contentDescription = "HMD Offset",
                tint = Color.White,
                modifier = Modifier.size(20.dp)
            )
        }

        // Collapsible HMD panel
        if (showOffsetPanel) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .safeDrawingPadding()
                    .padding(top = 50.dp, end = 8.dp, bottom = 8.dp)
                    .width(240.dp)
                    .background(Color.Black.copy(alpha = 0.84f), RoundedCornerShape(12.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "HMD Calibrate",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge
                    )
                    OutlinedButton(
                        onClick = {
                            updateRotOffset(0f, 0f)
                            updatePosOffset(0.0f, 1.60f, 0.0f)
                            gyroSenderState.value?.recenter()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(26.dp)
                    ) {
                        Text("Reset", fontSize = 11.sp, color = Color.White)
                    }
                }

                // Up / Down / Left / Right HMD calibration D-pad (2° step)
                Button(
                    onClick = { updateRotOffset(yawOffsetDeg, pitchOffsetDeg + 2f) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray),
                    modifier = Modifier.size(width = 74.dp, height = 30.dp)
                ) {
                    Text("▲ Up", fontSize = 11.sp, color = Color.White)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { updateRotOffset(yawOffsetDeg + 2f, pitchOffsetDeg) },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray),
                        modifier = Modifier
                            .weight(1f)
                            .height(30.dp)
                    ) {
                        Text("◀ Left", fontSize = 11.sp, color = Color.White)
                    }
                    Button(
                        onClick = {
                            updateRotOffset(0f, 0f)
                            gyroSenderState.value?.recenter()
                        },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(30.dp)
                    ) {
                        Text("Center", fontSize = 11.sp)
                    }
                    Button(
                        onClick = { updateRotOffset(yawOffsetDeg - 2f, pitchOffsetDeg) },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray),
                        modifier = Modifier
                            .weight(1f)
                            .height(30.dp)
                    ) {
                        Text("Right ▶", fontSize = 11.sp, color = Color.White)
                    }
                }

                Button(
                    onClick = { updateRotOffset(yawOffsetDeg, pitchOffsetDeg - 2f) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray),
                    modifier = Modifier.size(width = 74.dp, height = 30.dp)
                ) {
                    Text("▼ Down", fontSize = 11.sp, color = Color.White)
                }

                Text(
                    text = "L/R: %+.0f°   U/D: %+.0f°".format(yawOffsetDeg, pitchOffsetDeg),
                    color = Color.LightGray,
                    fontSize = 11.sp
                )

                OffsetStepperRow(
                    label = "Pos X",
                    valueText = "%+.2fm".format(hmdPosX),
                    onDec = { updatePosOffset(hmdPosX - 0.05f, hmdPosY, hmdPosZ) },
                    onInc = { updatePosOffset(hmdPosX + 0.05f, hmdPosY, hmdPosZ) }
                )
                OffsetStepperRow(
                    label = "Pos Y",
                    valueText = "%.2fm".format(hmdPosY),
                    onDec = { updatePosOffset(hmdPosX, hmdPosY - 0.05f, hmdPosZ) },
                    onInc = { updatePosOffset(hmdPosX, hmdPosY + 0.05f, hmdPosZ) }
                )
                OffsetStepperRow(
                    label = "Pos Z",
                    valueText = "%+.2fm".format(hmdPosZ),
                    onDec = { updatePosOffset(hmdPosX, hmdPosY, hmdPosZ - 0.05f) },
                    onInc = { updatePosOffset(hmdPosX, hmdPosY, hmdPosZ + 0.05f) }
                )
            }
        }
    }
}

@Composable
private fun OffsetStepperRow(
    label: String,
    valueText: String,
    onDec: () -> Unit,
    onInc: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = label,
            color = Color.LightGray,
            fontSize = 11.sp,
            modifier = Modifier.width(38.dp)
        )
        Button(
            onClick = onDec,
            contentPadding = PaddingValues(0.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray),
            modifier = Modifier.size(width = 34.dp, height = 26.dp)
        ) {
            Text("-", fontSize = 13.sp, color = Color.White)
        }
        Text(
            text = valueText,
            color = Color.White,
            fontSize = 11.sp,
            modifier = Modifier.weight(1f)
        )
        Button(
            onClick = onInc,
            contentPadding = PaddingValues(0.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray),
            modifier = Modifier.size(width = 34.dp, height = 26.dp)
        ) {
            Text("+", fontSize = 13.sp, color = Color.White)
        }
    }
}
