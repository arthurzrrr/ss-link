package com.sslink.android

import android.graphics.Bitmap
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import android.view.FrameMetrics
import android.view.Window
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

class EmulatorActivity : ComponentActivity() {
    private val frameMetrics = AndroidFrameMetrics()
    private var frameMetricsListener: Window.OnFrameMetricsAvailableListener? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hideSystemBars()
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, droppedReports ->
            frameMetrics.record(
                metrics.getMetric(FrameMetrics.TOTAL_DURATION),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) metrics.getMetric(FrameMetrics.GPU_DURATION) else 0L,
                droppedReports
            )
        }
        frameMetricsListener = listener
        window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
        val uri = intent.getStringExtra(EXTRA_ROM_URI)?.let(Uri::parse)
        setContent {
            MaterialTheme {
                EmulatorScreen(uri = uri, frameMetrics = frameMetrics, onExit = { finish() })
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onPause() {
        NativeCore.nativeSetVideoEnabled(false)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        NativeCore.nativeSetVideoEnabled(true)
    }

    override fun onDestroy() {
        frameMetricsListener?.let { window.removeOnFrameMetricsAvailableListener(it) }
        frameMetricsListener = null
        NativeCore.nativeStopGame()
        AzaharGameMemory.invalidate()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ROM_URI = "rom_uri"
    }
}

@Composable
// Rebuild after the optimized Azahar ARM64 core artifact is available.
private fun EmulatorScreen(uri: Uri?, frameMetrics: AndroidFrameMetrics, onExit: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var status by remember { mutableStateOf("Preparing Azahar...") }
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var frameRevision by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(false) }
    var pressedMask by remember { mutableIntStateOf(0) }
    val pressedCounts = remember { IntArray(16) }
    var clockStatus by remember { mutableStateOf("Checking 3DS clock...") }
    var memoryRegionCount by remember { mutableIntStateOf(-1) }
    var gameStatus by remember { mutableStateOf("Waiting for Pokémon X/Y memory...") }
    var performanceStatus by remember { mutableStateOf("Starting performance measurements...") }
    var performanceReport by remember { mutableStateOf("ss-link performance report\nNo gameplay session recorded yet.\n") }
    val exportPerformanceLog = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { destination ->
        if (destination != null) {
            val saved = runCatching {
                context.contentResolver.openOutputStream(destination)?.bufferedWriter(Charsets.UTF_8)?.use {
                    it.write(performanceReport)
                } ?: error("Could not open the selected file.")
            }
            Toast.makeText(
                context,
                if (saved.isSuccess) "Performance log exported." else "Could not export performance log.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    LaunchedEffect(uri) {
        if (uri == null) {
            status = "No game ROM was selected."
            return@LaunchedEffect
        }

        val result = withContext(Dispatchers.IO) {
            AzaharCoreInstaller.installAndStart(context, uri)
        }
        status = result
        running = result.startsWith("Game loaded")

        if (running) {
            val sessionStartedAt = System.nanoTime()
            performanceReport = buildString {
                appendLine("ss-link performance report")
                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                appendLine("Started: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())}")
                appendLine("Target FPS: ${NativeCore.nativeGetFps()}")
                appendLine("Audio sample rate: ${NativeCore.nativeGetSampleRate()} Hz")
                appendLine("ROM: ${uri.lastPathSegment ?: "selected game"}")
                appendLine()
                appendLine("Samples are recorded approximately every 2 seconds.")
                appendLine("Core FPS is not the same as frames actually processed by Android.")
                appendLine("time | core FPS | core ms/frame | video ms/frame | audio samples/frame | playback speed | audio underruns | UI frames | UI avg ms | UI >16.7ms | UI >33.3ms | GPU avg ms | dropped reports")
            }
            val fps = NativeCore.nativeGetFps().coerceIn(10.0, 240.0)
            val frameDurationNanos = (1_000_000_000.0 / fps).toLong()
            val audio = createAudioTrack(NativeCore.nativeGetSampleRate())
            // Never block emulation waiting for the speaker; prefer fresh audio over latency.
            // Reuse PCM arrays instead of allocating a new JNI ShortArray every frame.
            // Six buffers cover the producer, writer and four queued batches.
            val audioBufferPool = Channel<ShortArray>(capacity = 6)
            repeat(6) { audioBufferPool.trySend(ShortArray(8192)) }
            val audioQueue = Channel<AudioBatch>(
                capacity = 4,
                onBufferOverflow = BufferOverflow.DROP_OLDEST,
                onUndeliveredElement = { batch -> audioBufferPool.trySend(batch.samples) }
            )
            audio.play()
            // Give audio its own high-priority thread so frame work cannot starve output.
            val audioWriterDispatcher = Executors.newSingleThreadExecutor { runnable ->
                Thread({
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                    runnable.run()
                }, "ss-link-audio-output")
            }.asCoroutineDispatcher()
            val audioWriter = launch(audioWriterDispatcher) {
                for (batch in audioQueue) {
                    try {
                        var offset = 0
                        while (offset < batch.count) {
                            val written = audio.write(
                                batch.samples, offset, batch.count - offset, AudioTrack.WRITE_BLOCKING
                            )
                            if (written <= 0) break
                            offset += written
                        }
                    } finally {
                        audioBufferPool.trySend(batch.samples)
                    }
                }
            }
            val overworldSync = RoomSession.current?.let { room ->
                Gen6OverworldSync(room) { message ->
                    gameStatus = "Multiplayer: $message"
                }
            }
            var frameCounter = 0
            var overworldBootstrapAttempted = false
            var metricsStartedAt = System.nanoTime()
            var coreTimeNanos = 0L
            var videoTimeNanos = 0L
            var audioSampleTotal = 0L
            var lastUnderrunCount = audio.underrunCount
            // Match audio duration to emulation speed without lowering its pitch.
            // The previous implementation changed speed AND pitch together, making
            // voices and music sound unnaturally low whenever emulation slowed down.
            var audioSpeed = 1.0f
            var audioSpeedWindowStartedAt = System.nanoTime()
            var audioSpeedWindowFrames = 0
            var reusablePixels: IntArray? = null
            var reusableBitmap: Bitmap? = null
            var reusableWidth = 0
            var reusableHeight = 0
            var performanceHintSession: PerformanceHintManager.Session? = null
            var performanceHintAttempted = false
            val emulationDispatcher = Executors.newSingleThreadExecutor { runnable ->
                Thread({
                    Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
                    runnable.run()
                }, "ss-link-azahar-emulation")
            }.asCoroutineDispatcher()
            try {
                while (isActive) {
                    val frameStartedAt = System.nanoTime()
                    frameCounter += 1
                    val output = withContext(emulationDispatcher) {
                        val workStartedAt = System.nanoTime()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !performanceHintAttempted) {
                            performanceHintAttempted = true
                            performanceHintSession = runCatching {
                                context.getSystemService(PerformanceHintManager::class.java)
                                    ?.createHintSession(intArrayOf(Process.myTid()), frameDurationNanos)
                            }.getOrNull()
                        }
                        val clockUpdated = NativeCore.nativeSetGameClock(AzaharGameClock.millisecondsSince2000())
                        val coreStartedAt = System.nanoTime()
                        NativeCore.nativeRunFrame()
                        overworldSync?.afterFrame()
                        val coreElapsed = System.nanoTime() - coreStartedAt
                        val videoStartedAt = System.nanoTime()
                        val probe = if (frameCounter % 120 == 0) AzaharGameProbe.inspect() else null
                        val bootstrapStatus = if (
                            !overworldBootstrapAttempted &&
                            probe?.status == "Pokémon X/Y detected: save is running."
                        ) {
                            overworldBootstrapAttempted = true
                            val tails = AzaharCoreInstaller.programTails
                            val runtime = tails?.let { Gen6OverworldBootstrap.prepare(it) }
                            when {
                                tails == null -> "Overworld validation: unsupported or unreadable 3DS ROM header."
                                runtime == null -> "Overworld validation: executable layout did not match; no hooks installed."
                                else -> "Overworld validation passed for ${tails.gameCode}; character injection is not enabled."
                            }
                        } else null
                        val width = NativeCore.nativeGetVideoWidth()
                        val height = NativeCore.nativeGetVideoHeight()
                        var bitmap: Bitmap? = null
                        if (width > 0 && height > 0 && width * height <= 4_000_000) {
                            if (reusablePixels == null || reusableWidth != width || reusableHeight != height) {
                                reusablePixels = IntArray(width * height)
                                reusableBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                                reusableWidth = width
                                reusableHeight = height
                            }
                            val pixels = reusablePixels
                            val targetBitmap = reusableBitmap
                            if (pixels != null && targetBitmap != null &&
                                NativeCore.nativeCopyVideoFrame(pixels)) {
                                targetBitmap.setPixels(pixels, 0, width, 0, 0, width, height)
                                bitmap = targetBitmap
                            }
                        }
                        val videoElapsed = System.nanoTime() - videoStartedAt
                        val audioBuffer = audioBufferPool.tryReceive().getOrNull()
                        val audioBatch = if (audioBuffer != null) {
                            val count = NativeCore.nativeDrainAudio(audioBuffer)
                            if (count > 0) AudioBatch(audioBuffer, count) else {
                                audioBufferPool.trySend(audioBuffer)
                                null
                            }
                        } else null
                        val actualWorkNanos = (System.nanoTime() - workStartedAt).coerceAtLeast(1L)
                        runCatching { performanceHintSession?.reportActualWorkDuration(actualWorkNanos) }
                        QuadFrame(bitmap, audioBatch, clockUpdated, probe, bootstrapStatus, coreElapsed, videoElapsed)
                    }
                    clockStatus = if (output.clockUpdated) {
                        "3DS clock: active"
                    } else {
                        "3DS clock: unavailable in core"
                    }
                    output.probe?.let { probe ->
                        memoryRegionCount = probe.regionCount
                        gameStatus = probe.status
                    }
                    output.bootstrapStatus?.let { gameStatus = it }

                    output.bitmap?.let { frame = it; frameRevision += 1 }
                    output.audio?.let { batch ->
                        if (audioQueue.trySend(batch).isFailure) {
                            audioBufferPool.trySend(batch.samples)
                        }
                    }
                    audioSpeedWindowFrames += 1
                    if (audioSpeedWindowFrames >= 30) {
                        val now = System.nanoTime()
                        val elapsed = (now - audioSpeedWindowStartedAt).coerceAtLeast(1L)
                        val measuredFps = audioSpeedWindowFrames * 1_000_000_000.0 / elapsed
                        val targetSpeed = (measuredFps / fps).toFloat().coerceIn(0.25f, 1.0f)
                        // A slower correction avoids audible tempo modulation when FPS fluctuates.
                        audioSpeed = (audioSpeed * 0.85f + targetSpeed * 0.15f)
                            .coerceIn(0.25f, 1.0f)
                        runCatching {
                            audio.setPlaybackParams(
                                audio.playbackParams.setSpeed(audioSpeed).setPitch(1.0f)
                            )
                        }
                        audioSpeedWindowFrames = 0
                        audioSpeedWindowStartedAt = now
                    }
                    coreTimeNanos += output.coreTimeNanos
                    videoTimeNanos += output.videoTimeNanos
                    audioSampleTotal += output.audio?.count ?: 0
                    if (frameCounter % 120 == 0) {
                        val now = System.nanoTime()
                        val elapsed = (now - metricsStartedAt).coerceAtLeast(1L)
                        val measuredFps = 120.0 * 1_000_000_000.0 / elapsed
                        val underruns = audio.underrunCount
                        val underrunDelta = (underruns - lastUnderrunCount).coerceAtLeast(0)
                        val uiMetrics = frameMetrics.snapshotAndReset()
                        performanceReport += String.format(
                            java.util.Locale.US,
                            "%.1fs | %.1f | %.2f | %.2f | %.0f | %.2fx | +%d | %d | %.2f | %d | %d | %.2f | %d\n",
                            (now - sessionStartedAt) / 1_000_000_000.0,
                            measuredFps,
                            coreTimeNanos / 120_000_000.0,
                            videoTimeNanos / 120_000_000.0,
                            audioSampleTotal / 120.0,
                            audioSpeed,
                            underrunDelta,
                            uiMetrics.frameCount,
                            uiMetrics.averageMs,
                            uiMetrics.over16Ms,
                            uiMetrics.over33Ms,
                            uiMetrics.averageGpuMs,
                            uiMetrics.droppedReports
                        )
                        performanceStatus = String.format(
                            java.util.Locale.US,
                            "FPS %.1f • core %.1f ms • video %.1f ms • audio %.0f samples/frame • x%.2f • underruns +%d",
                            measuredFps,
                            coreTimeNanos / 120_000_000.0,
                            videoTimeNanos / 120_000_000.0,
                            audioSampleTotal / 120.0,
                            audioSpeed,
                            underrunDelta
                        )
                        lastUnderrunCount = underruns
                        coreTimeNanos = 0L
                        videoTimeNanos = 0L
                        audioSampleTotal = 0L
                        metricsStartedAt = now
                    }
                    val remainingNanos = frameDurationNanos - (System.nanoTime() - frameStartedAt)
                    if (remainingNanos > 0) delay((remainingNanos / 1_000_000L).coerceAtLeast(1L))
                }
            } finally {
                withContext(NonCancellable + emulationDispatcher) {
                    runCatching { performanceHintSession?.close() }
                    performanceHintSession = null
                }
                emulationDispatcher.close()
                audioQueue.close()
                audioWriter.join()
                audioBufferPool.close()
                audioWriterDispatcher.close()
                audio.pause()
                audio.flush()
                audio.release()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF101218))
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("ss-link • Azahar", color = Color.White, fontSize = 18.sp)
            Button(onClick = onExit) { Text("Exit") }
        }

        Text(status, color = Color(0xFFB8C0CE), fontSize = 12.sp)
        Text(
            text = "$clockStatus • Memory: ${if (memoryRegionCount < 0) "waiting" else "$memoryRegionCount regions"}",
            color = Color(0xFF8FBAA2),
            fontSize = 11.sp
        )
        Text(gameStatus, color = Color(0xFFB8C0CE), fontSize = 11.sp)
        Text(performanceStatus, color = Color(0xFF8FBAA2), fontSize = 11.sp)
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { exportPerformanceLog.launch("ss-link-performance.txt") },
            enabled = performanceReport.contains("time | core FPS | core ms/frame")
        ) {
            Text("Export Performance Log (.txt)")
        }
        Spacer(Modifier.height(10.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color.Black, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            val currentFrame = frame
            val currentFrameRevision = frameRevision
            if (currentFrame != null && currentFrameRevision >= 0) {
                Image(
                    bitmap = currentFrame.asImageBitmap(),
                    contentDescription = "Nintendo 3DS screen",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures(onPress = { point ->
                                val px = ((point.x / size.width) * 65534f - 32767f).toInt()
                                val py = ((point.y / size.height) * 65534f - 32767f).toInt()
                                NativeCore.nativeSetPointer(px, py, true)
                                tryAwaitRelease()
                                NativeCore.nativeSetPointer(px, py, false)
                            })
                        }
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { point ->
                                    val px = ((point.x / size.width) * 65534f - 32767f).toInt()
                                    val py = ((point.y / size.height) * 65534f - 32767f).toInt()
                                    NativeCore.nativeSetPointer(px, py, true)
                                },
                                onDrag = { change, _ ->
                                    val px = ((change.position.x / size.width) * 65534f - 32767f).toInt()
                                    val py = ((change.position.y / size.height) * 65534f - 32767f).toInt()
                                    NativeCore.nativeSetPointer(px, py, true)
                                    change.consume()
                                },
                                onDragEnd = { NativeCore.nativeSetPointer(0, 0, false) },
                                onDragCancel = { NativeCore.nativeSetPointer(0, 0, false) }
                            )
                        }
                )
            } else {
                Text("Waiting for the first frame...", color = Color.White)
            }

            OshanotterOverlay { bits, down ->
                for (bit in 0 until pressedCounts.size) {
                    if ((bits and (1 shl bit)) != 0) {
                        pressedCounts[bit] = if (down) {
                            pressedCounts[bit] + 1
                        } else {
                            (pressedCounts[bit] - 1).coerceAtLeast(0)
                        }
                    }
                }
                var nextMask = 0
                for (bit in 0 until pressedCounts.size) {
                    if (pressedCounts[bit] > 0) nextMask = nextMask or (1 shl bit)
                }
                pressedMask = nextMask
                NativeCore.nativeSetJoypadMask(nextMask)
            }
        }
    }

}

@Composable
private fun OshanotterOverlay(onButtonChange: (Int, Boolean) -> Unit) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // Minimal floating controls: the original gray bitmap is no longer drawn.
        // Touch hitboxes remain independent and preserve the diagonal combinations.
        OverlayVisualButton(0.116f, 0.875f, 0.085f, 0.055f, "◀")
        OverlayVisualButton(0.314f, 0.875f, 0.085f, 0.055f, "▶")
        OverlayVisualButton(0.21481f, 0.827f, 0.085f, 0.055f, "▲")
        OverlayVisualButton(0.21481f, 0.923f, 0.085f, 0.055f, "▼")

        OverlayVisualButton(0.890f, 0.873f, 0.072f, 0.072f, "A", round = true)
        OverlayVisualButton(0.777f, 0.93667f, 0.072f, 0.072f, "B", round = true)
        OverlayVisualButton(0.777f, 0.81167f, 0.072f, 0.072f, "X", round = true)
        OverlayVisualButton(0.669f, 0.873f, 0.072f, 0.072f, "Y", round = true)

        OverlayVisualButton(0.076f, 0.758f, 0.105f, 0.048f, "L")
        OverlayVisualButton(0.9232f, 0.758f, 0.105f, 0.048f, "R")
        OverlayVisualButton(0.414f, 0.9505f, 0.080f, 0.040f, "SEL")
        OverlayVisualButton(0.591f, 0.9505f, 0.080f, 0.040f, "START")

        // D-pad and diagonal hit zones.
        TouchZone(0.116f, 0.875f, 0.178f, 0.070f, 1 shl 6, onButtonChange)
        TouchZone(0.314f, 0.875f, 0.178f, 0.070f, 1 shl 7, onButtonChange)
        TouchZone(0.21481f, 0.827f, 0.144f, 0.088f, 1 shl 4, onButtonChange)
        TouchZone(0.21481f, 0.923f, 0.144f, 0.088f, 1 shl 5, onButtonChange)
        TouchZone(0.110f, 0.824f, 0.090f, 0.052f, (1 shl 4) or (1 shl 6), onButtonChange)
        TouchZone(0.319f, 0.824f, 0.090f, 0.052f, (1 shl 4) or (1 shl 7), onButtonChange)
        TouchZone(0.110f, 0.924f, 0.090f, 0.052f, (1 shl 5) or (1 shl 6), onButtonChange)
        TouchZone(0.319f, 0.924f, 0.090f, 0.052f, (1 shl 5) or (1 shl 7), onButtonChange)

        // Face buttons and shoulder/menu controls.
        TouchZone(0.890f, 0.873f, 0.146f, 0.072f, 1 shl 8, onButtonChange)
        TouchZone(0.777f, 0.93667f, 0.146f, 0.072f, 1 shl 0, onButtonChange)
        TouchZone(0.777f, 0.81167f, 0.146f, 0.072f, 1 shl 9, onButtonChange)
        TouchZone(0.669f, 0.873f, 0.146f, 0.072f, 1 shl 1, onButtonChange)
        TouchZone(0.076f, 0.758f, 0.184f, 0.070f, 1 shl 10, onButtonChange)
        TouchZone(0.9232f, 0.758f, 0.184f, 0.070f, 1 shl 11, onButtonChange)
        TouchZone(0.414f, 0.9505f, 0.112f, 0.054f, 1 shl 2, onButtonChange)
        TouchZone(0.591f, 0.9505f, 0.112f, 0.054f, 1 shl 3, onButtonChange)
    }
}

@Composable
private fun BoxWithConstraintsScope.OverlayVisualButton(
    x: Float,
    y: Float,
    widthFraction: Float,
    heightFraction: Float,
    label: String,
    round: Boolean = false
) {
    val buttonWidth = maxWidth * widthFraction
    val buttonHeight = maxHeight * heightFraction
    val shape = if (round) CircleShape else RoundedCornerShape(12.dp)
    Box(
        modifier = Modifier
            .offset(
                x = maxWidth * x - buttonWidth / 2,
                y = maxHeight * y - buttonHeight / 2
            )
            .size(buttonWidth, buttonHeight)
            .clip(shape)
            .background(Color(0x553D4C63))
            .border(1.dp, Color(0x99FFFFFF), shape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = if (label.length > 1) 9.sp else 16.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun BoxWithConstraintsScope.TouchZone(
    x: Float,
    y: Float,
    widthFraction: Float,
    heightFraction: Float,
    bits: Int,
    onButtonChange: (Int, Boolean) -> Unit
) {
    val zoneWidth = maxWidth * widthFraction
    val zoneHeight = maxHeight * heightFraction
    Box(
        modifier = Modifier
            .offset(
                x = maxWidth * x - zoneWidth / 2,
                y = maxHeight * y - zoneHeight / 2
            )
            .size(zoneWidth, zoneHeight)
            .pointerInput(bits) {
                detectTapGestures(onPress = {
                    onButtonChange(bits, true)
                    tryAwaitRelease()
                    onButtonChange(bits, false)
                })
            }
    )
}

private data class AudioBatch(
    val samples: ShortArray,
    val count: Int
)

private data class QuadFrame(
    val bitmap: Bitmap?,
    val audio: AudioBatch?,
    val clockUpdated: Boolean,
    val probe: GameProbeResult?,
    val bootstrapStatus: String?,
    val coreTimeNanos: Long,
    val videoTimeNanos: Long
)

private data class GameProbeResult(
    val status: String,
    val regionCount: Int
)

/** Reads the same validated Pokémon X/Y process-pointer chain used by the desktop Gen 6 engine. */
private object AzaharGameProbe {
    private const val GAME_POINTER = 0x005E9E90L
    private const val RUNNING_OFFSET = 0x1CL
    private const val GAME_DATA_CLASS = 0x0059AE00L
    private const val UINT32_MAX = 0xFFFF_FFFFL

    fun inspect(): GameProbeResult {
        val regions = AzaharGameMemory.regions()

        fun readU32(address: Long): Long? {
            if (address < 0 || address > UINT32_MAX - 3) return null
            if (regions.none { it.contains(address, 4) }) return null
            return NativeCore.nativeReadGameMemoryU32(address).takeIf { it >= 0L }
        }

        val holder = readU32(GAME_POINTER)
            ?: return GameProbeResult("Process memory is not available yet.", regions.size)
        if (holder == 0L) return GameProbeResult("Waiting for Pokémon X/Y to start.", regions.size)

        val running = readU32(holder + RUNNING_OFFSET)
            ?: return GameProbeResult("Game pointer is not accessible yet.", regions.size)
        if (running == 0L) return GameProbeResult("Pokémon X/Y: title screen.", regions.size)

        val gameData = readU32(running)
            ?: return GameProbeResult("Loading Pokémon X/Y data...", regions.size)
        if (gameData == 0L) return GameProbeResult("Pokémon X/Y has not started a save yet.", regions.size)

        val classId = readU32(gameData)
        return if (classId == GAME_DATA_CLASS) {
            GameProbeResult("Pokémon X/Y detected: save is running.", regions.size)
        } else {
            GameProbeResult("Program detected, but it does not match the supported X/Y version.", regions.size)
        }
    }
}

@Composable
private fun HoldPadButton(
    label: String,
    bit: Int,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    small: Boolean = false,
    onButtonChange: (Int, Boolean) -> Unit
) {
    val shape = if (small) RoundedCornerShape(10.dp) else CircleShape
    val fill = if (accent) Color(0xFF344B70) else Color(0xFF303744)
    val outline = if (accent) Color(0xFF668BC5) else Color(0xFF566171)

    Box(
        modifier = modifier
            .clip(shape)
            .background(fill)
            .border(1.dp, outline, shape)
            .pointerInput(bit) {
                detectTapGestures(onPress = {
                    onButtonChange(bit, true)
                    tryAwaitRelease()
                    onButtonChange(bit, false)
                })
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = if (small) 9.sp else 15.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = if (small) 0.sp else 0.3.sp
        )
    }
}

@Composable
private fun HoldPadChordButton(
    label: String,
    firstBit: Int,
    secondBit: Int,
    modifier: Modifier = Modifier,
    onButtonChange: (Int, Boolean) -> Unit
) {
    val bits = (1 shl firstBit) or (1 shl secondBit)
    val shape = RoundedCornerShape(11.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Color(0xFF303744))
            .border(1.dp, Color(0xFF566171), shape)
            .pointerInput(bits) {
                detectTapGestures(onPress = {
                    onButtonChange(bits, true)
                    tryAwaitRelease()
                    onButtonChange(bits, false)
                })
            },
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

private fun createAudioTrack(sampleRate: Int): AudioTrack {
    val channelMask = AudioFormat.CHANNEL_OUT_STEREO
    val encoding = AudioFormat.ENCODING_PCM_16BIT
    val minimum = AudioTrack.getMinBufferSize(sampleRate, channelMask, encoding)
        // Keep the device buffer bounded: enough to absorb short scheduling gaps
        // without adding half a second of audio latency.
        .coerceAtLeast(sampleRate)
    val format = AudioFormat.Builder()
        .setEncoding(encoding)
        .setSampleRate(sampleRate)
        .setChannelMask(channelMask)
        .build()
    val attributes = android.media.AudioAttributes.Builder()
        .setUsage(android.media.AudioAttributes.USAGE_GAME)
        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    return AudioTrack.Builder()
        .setAudioAttributes(attributes)
        .setAudioFormat(format)
        .setBufferSizeInBytes(minimum)
        .setTransferMode(AudioTrack.MODE_STREAM)
        .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        .build()
}


/** Measures Android window frame processing independently from the emulator core. */
private class AndroidFrameMetrics {
    private var frames = 0L
    private var totalNanos = 0L
    private var gpuFrames = 0L
    private var gpuNanos = 0L
    private var over16Ms = 0L
    private var over33Ms = 0L
    private var dropped = 0L

    @Synchronized
    fun record(total: Long, gpu: Long, droppedReports: Int) {
        if (total > 0L) {
            frames++
            totalNanos += total
            if (total > 16_700_000L) over16Ms++
            if (total > 33_300_000L) over33Ms++
        }
        if (gpu > 0L) {
            gpuFrames++
            gpuNanos += gpu
        }
        dropped += droppedReports.coerceAtLeast(0)
    }

    @Synchronized
    fun snapshotAndReset(): Snapshot {
        val result = Snapshot(
            frames,
            if (frames > 0) totalNanos / frames / 1_000_000.0 else 0.0,
            over16Ms,
            over33Ms,
            if (gpuFrames > 0) gpuNanos / gpuFrames / 1_000_000.0 else 0.0,
            dropped
        )
        frames = 0L
        totalNanos = 0L
        gpuFrames = 0L
        gpuNanos = 0L
        over16Ms = 0L
        over33Ms = 0L
        dropped = 0L
        return result
    }

    data class Snapshot(
        val frameCount: Long,
        val averageMs: Double,
        val over16Ms: Long,
        val over33Ms: Long,
        val averageGpuMs: Double,
        val droppedReports: Long
    )
}
