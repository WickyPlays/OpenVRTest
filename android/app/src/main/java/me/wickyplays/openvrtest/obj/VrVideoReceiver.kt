package me.wickyplays.openvrtest.obj

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket

class VrVideoReceiver(
    private val host: String,
    private val port: Int = 9996,
    private val surface: Surface,
    private val width: Int = 1280,
    private val height: Int = 720,
    private val onStatus: (String) -> Unit = {},
    private val onStreamingChanged: (Boolean) -> Unit = {}
) {
    @Volatile
    private var running = false
    private var worker: Thread? = null
    @Volatile
    private var socket: Socket? = null

    fun start() {
        if (running) return
        running = true
        worker = Thread { runLoop() }.apply {
            name = "VrVideoReceiver"
            start()
        }
    }

    fun stop() {
        running = false
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        worker?.interrupt()
        worker = null
    }

    private fun runLoop() {
        val targetPort = this.port

        // Auto-reconnect loop so brief Wi-Fi drops or SteamVR restarts recover automatically
        while (running) {
            var codec: MediaCodec? = null
            try {
                onStatus("Connecting to $host:$targetPort...")

                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    }
                }

                codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                    configure(format, surface, null, 0)
                    start()
                }

                val sock = Socket().apply {
                    tcpNoDelay = true
                    receiveBufferSize = 512 * 1024
                    soTimeout = 3000
                    connect(InetSocketAddress(host, targetPort), 3000)
                }
                socket = sock
                onStatus("Connected to $host:$targetPort")

                val input = DataInputStream(BufferedInputStream(sock.getInputStream(), 256 * 1024))
                val bufferInfo = MediaCodec.BufferInfo()
                var receivedFrames = 0L

                while (running) {
                    // 1. Read [4-byte big-endian length][H.264 Annex-B frame]
                    val size = input.readInt()
                    if (size <= 0 || size > 4 * 1024 * 1024) break

                    val frame = ByteArray(size)
                    input.readFully(frame)

                    // 2. Feed compressed frame into hardware decoder
                    var queued = false
                    while (running && !queued) {
                        val inIndex = codec.dequeueInputBuffer(10_000)
                        if (inIndex >= 0) {
                            val inBuf = codec.getInputBuffer(inIndex)!!
                            inBuf.clear()
                            inBuf.put(frame)
                            codec.queueInputBuffer(
                                inIndex,
                                0,
                                size,
                                System.nanoTime() / 1000L,
                                0
                            )
                            queued = true
                        } else {
                            // Drain output buffers to free up decoder slots
                            drainOutput(codec, bufferInfo) {
                                receivedFrames++
                                if (receivedFrames == 1L) {
                                    onStatus("Streaming ($host:$targetPort)")
                                    onStreamingChanged(true)
                                }
                            }
                        }
                    }

                    // 3. Drain all decoded frames and render immediately to Surface
                    drainOutput(codec, bufferInfo) {
                        receivedFrames++
                        if (receivedFrames == 1L) {
                            onStatus("Streaming ($host:$targetPort)")
                            onStreamingChanged(true)
                        }
                    }
                }
            } catch (e: Exception) {
                if (running) {
                    Log.w("VrVideoReceiver", "Stream interrupted, reconnecting: ${e.message}")
                    onStatus("Reconnecting... (${e.javaClass.simpleName})")
                }
            } finally {
                onStreamingChanged(false)
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
                socket = null
                try {
                    codec?.stop()
                } catch (_: Exception) {
                }
                try {
                    codec?.release()
                } catch (_: Exception) {
                }
            }

            if (running) {
                try {
                    Thread.sleep(500)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private inline fun drainOutput(
        codec: MediaCodec,
        bufferInfo: MediaCodec.BufferInfo,
        onRendered: () -> Unit
    ) {
        while (true) {
            val outIndex = codec.dequeueOutputBuffer(bufferInfo, 0)
            when {
                outIndex >= 0 -> {
                    codec.releaseOutputBuffer(outIndex, true)
                    onRendered()
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    Log.d("VrVideoReceiver", "Output format: ${codec.outputFormat}")
                }
                else -> break
            }
        }
    }
}
