package com.sslink.android

import android.graphics.Bitmap
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

class EmulatorActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hideSystemBars()
        val uri = intent.getStringExtra(EXTRA_ROM_URI)?.let(Uri::parse)
        setContent {
            MaterialTheme {
                EmulatorScreen(uri = uri, onExit = { finish() })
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

    override fun onDestroy() {
        NativeCore.nativeStopGame()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ROM_URI = "rom_uri"
    }
}

@Composable
private fun EmulatorScreen(uri: Uri?, onExit: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var status by remember { mutableStateOf("Preparando Azahar...") }
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var running by remember { mutableStateOf(false) }
    var pressedMask by remember { mutableIntStateOf(0) }
    var clockStatus by remember { mutableStateOf("Verificando relógio do 3DS...") }
    var memoryRegionCount by remember { mutableIntStateOf(-1) }
    var gameStatus by remember { mutableStateOf("Aguardando leitura de Pokémon X/Y...") }

    LaunchedEffect(uri) {
        if (uri == null) {
            status = "Nenhuma ROM foi selecionada."
            return@LaunchedEffect
        }

        val result = withContext(Dispatchers.IO) {
            AzaharCoreInstaller.installAndStart(context, uri)
        }
        status = result
        running = result.startsWith("Jogo carregado")

        if (running) {
            val fps = NativeCore.nativeGetFps().coerceIn(10.0, 240.0)
            val frameDurationNanos = (1_000_000_000.0 / fps).toLong()
            val audio = createAudioTrack(NativeCore.nativeGetSampleRate())
            // Keep every audio chunk: dropping old PCM blocks creates audible gaps.
            // A deeper queue also absorbs short CPU/rendering spikes on slower phones.
            val audioQueue = Channel<ShortArray>(capacity = 24)
            audio.play()
            val audioWriter = launch(Dispatchers.IO) {
                for (samples in audioQueue) {
                    var offset = 0
                    while (offset < samples.size) {
                        val written = audio.write(
                            samples, offset, samples.size - offset, AudioTrack.WRITE_BLOCKING
                        )
                        if (written <= 0) break
                        offset += written
                    }
                }
            }
            var frameCounter = 0
            try {
                while (isActive) {
                    val frameStartedAt = System.nanoTime()
                    frameCounter += 1
                    val output = withContext(Dispatchers.Default) {
                        val clockUpdated = NativeCore.nativeSetGameClock(AzaharGameClock.millisecondsSince2000())
                        NativeCore.nativeRunFrame()
                        val probe = if (frameCounter % 120 == 0) AzaharGameProbe.inspect() else null
                        val width = NativeCore.nativeGetVideoWidth()
                        val height = NativeCore.nativeGetVideoHeight()
                        val pixels = NativeCore.nativeGetVideoFrame()
                        val bitmap = if (width > 0 && height > 0 &&
                            pixels.size == width * height) {
                            Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
                        } else null
                        val samples = NativeCore.nativeDrainAudio()
                        QuadFrame(bitmap, samples, clockUpdated, probe)
                    }
                    clockStatus = if (output.clockUpdated) {
                        "Relógio do 3DS: ativo"
                    } else {
                        "Relógio do 3DS: indisponível no núcleo"
                    }
                    output.probe?.let { probe ->
                        memoryRegionCount = probe.regionCount
                        gameStatus = probe.status
                    }

                    output.bitmap?.let { frame = it }
                    if (output.audio.isNotEmpty()) {
                        audioQueue.send(output.audio)
                    }
                    val remainingNanos = frameDurationNanos - (System.nanoTime() - frameStartedAt)
                    if (remainingNanos > 0) delay((remainingNanos / 1_000_000L).coerceAtLeast(1L))
                }
            } finally {
                audioQueue.close()
                audioWriter.join()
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
            Button(onClick = onExit) { Text("Sair") }
        }

        Text(status, color = Color(0xFFB8C0CE), fontSize = 12.sp)
        Text(
            text = "$clockStatus • Memória: ${if (memoryRegionCount < 0) "aguardando" else "$memoryRegionCount regiões"}",
            color = Color(0xFF8FBAA2),
            fontSize = 11.sp
        )
        Text(gameStatus, color = Color(0xFFB8C0CE), fontSize = 11.sp)
        Spacer(Modifier.height(10.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color.Black, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            val currentFrame = frame
            if (currentFrame != null) {
                Image(
                    bitmap = currentFrame.asImageBitmap(),
                    contentDescription = "Tela do Nintendo 3DS",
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
                Text("Aguardando o primeiro frame...", color = Color.White)
            }

            // Lightweight translucent touch overlay inspired by Azahar's Android layout.
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp)
                    .background(Color(0xCC171C25), RoundedCornerShape(14.dp))
                    .border(1.dp, Color(0x665F6C80), RoundedCornerShape(14.dp))
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                HoldPadButton("L", 10, Modifier.width(48.dp).height(30.dp), accent = true) { bit, down ->
                    pressedMask = if (down) pressedMask or (1 shl bit) else pressedMask and (1 shl bit).inv()
                }
                HoldPadButton("SELECT", 2, Modifier.width(58.dp).height(27.dp), small = true) { bit, down ->
                    pressedMask = if (down) pressedMask or (1 shl bit) else pressedMask and (1 shl bit).inv()
                }
                HoldPadButton("START", 3, Modifier.width(58.dp).height(27.dp), small = true) { bit, down ->
                    pressedMask = if (down) pressedMask or (1 shl bit) else pressedMask and (1 shl bit).inv()
                }
                HoldPadButton("R", 11, Modifier.width(48.dp).height(30.dp), accent = true) { bit, down ->
                    pressedMask = if (down) pressedMask or (1 shl bit) else pressedMask and (1 shl bit).inv()
                }
            }

            // Eight-way digital D-pad: diagonals press two Libretro directions together.
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
                    .background(Color(0xAA171C25), RoundedCornerShape(18.dp))
                    .border(1.dp, Color(0x665F6C80), RoundedCornerShape(18.dp))
                    .padding(5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    HoldPadChordButton("↖", 4, 6, Modifier.size(36.dp)) { bits, down ->
                        pressedMask = if (down) pressedMask or bits else pressedMask and bits.inv()
                    }
                    HoldPadButton("↑", 4, Modifier.size(36.dp)) { bit, down ->
                        pressedMask = if (down) pressedMask or (1 shl bit) else pressedMask and (1 shl bit).inv()
                    }
                    HoldPadChordButton("↗", 4, 7, Modifier.size(36.dp)) { bits, down ->
                        pressedMask = if (down) pressedMask or bits else pressedMask and bits.inv()
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    HoldPadButton("←", 6, Modifier.size(36.dp)) { bit, down ->
                        pressedMask = if (down) pressedMask or (1 shl bit) else pressedMask and (1 shl bit).inv()
                    }
                    Box(Modifier.size(36.dp).padding(7.dp).background(Color(0xFF252B36), CircleShape))
                    HoldPadButton("→", 7, Modifier.size(36.dp)) { bit, down ->
                        pressedMask = if (down) pressedMask or (1 shl bit) else pressedMask and (1 shl bit).inv()
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    HoldPadChordButton("↙", 5, 6, Modifier.size(36.dp)) { bits, down ->
                        pressedMask = if (down) pressedMask or bits else pressedMask and bits.inv()
                    }
                    HoldPadButton("↓", 5, Modifier.size(36.dp)) { bit, down ->
                        pressedMask = if (down) pressedMask or (1 shl bit) else pressedMask and (1 shl bit).inv()
                    }
                    HoldPadChordButton("↘", 5, 7, Modifier.size(36.dp)) { bits, down ->
                        pressedMask = if (down) pressedMask or bits else pressedMask and bits.inv()
                    }
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .background(Color(0xAA171C25), RoundedCornerShape(18.dp))
                    .border(1.dp, Color(0x665F6C80), RoundedCornerShape(18.dp))
                    .padding(5.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                HoldPadButton("X", 9, Modifier.size(42.dp), accent = true) { bit, down ->
                    pressedMask = if (down) pressedMask or (1 shl bit) else pressedMask and (1 shl bit).inv()
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    HoldPadButton("Y", 1, Modifier.size(42.dp), accent = true) { bit, down ->
                        pressedMask = if (down) pressedMask or (1 shl bit) else pressedMask and (1 shl bit).inv()
                    }
                    Spacer(Modifier.width(24.dp))
                    HoldPadButton("A", 8, Modifier.size(42.dp), accent = true) { bit, down ->
                        pressedMask = if (down) pressedMask or (1 shl bit) else pressedMask and (1 shl bit).inv()
                    }
                }
                HoldPadButton("B", 0, Modifier.size(42.dp), accent = true) { bit, down ->
                    pressedMask = if (down) pressedMask or (1 shl bit) else pressedMask and (1 shl bit).inv()
                }
            }
        }
    }

    LaunchedEffect(pressedMask) {
        NativeCore.nativeSetJoypadMask(pressedMask)
    }
}

private data class QuadFrame(
    val bitmap: Bitmap?,
    val audio: ShortArray,
    val clockUpdated: Boolean,
    val probe: GameProbeResult?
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
            val bytes = NativeCore.nativeReadGameMemory(address, 4)
            if (bytes.size != 4) return null
            return (bytes[0].toLong() and 0xFF) or
                ((bytes[1].toLong() and 0xFF) shl 8) or
                ((bytes[2].toLong() and 0xFF) shl 16) or
                ((bytes[3].toLong() and 0xFF) shl 24)
        }

        val holder = readU32(GAME_POINTER)
            ?: return GameProbeResult("Memória do processo ainda não disponível.", regions.size)
        if (holder == 0L) return GameProbeResult("Aguardando Pokémon X/Y iniciar.", regions.size)

        val running = readU32(holder + RUNNING_OFFSET)
            ?: return GameProbeResult("Ponteiro do jogo ainda não está acessível.", regions.size)
        if (running == 0L) return GameProbeResult("Pokémon X/Y: menu inicial.", regions.size)

        val gameData = readU32(running)
            ?: return GameProbeResult("Carregando dados de Pokémon X/Y...", regions.size)
        if (gameData == 0L) return GameProbeResult("Pokémon X/Y ainda não iniciou a partida.", regions.size)

        val classId = readU32(gameData)
        return if (classId == GAME_DATA_CLASS) {
            GameProbeResult("Pokémon X/Y detectado: partida em execução.", regions.size)
        } else {
            GameProbeResult("Programa detectado, mas não corresponde à versão X/Y suportada.", regions.size)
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
    val minimum = AudioTrack.getMinBufferSize(
        sampleRate,
        AudioFormat.CHANNEL_OUT_STEREO,
        AudioFormat.ENCODING_PCM_16BIT
    ).coerceAtLeast(sampleRate)
    return AudioTrack(
        AudioManager.STREAM_MUSIC,
        sampleRate,
        AudioFormat.CHANNEL_OUT_STEREO,
        AudioFormat.ENCODING_PCM_16BIT,
        minimum,
        AudioTrack.MODE_STREAM
    )
}
