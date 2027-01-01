package com.sslink.android

import android.content.Context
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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class EmulatorActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.getStringExtra(EXTRA_ROM_URI)?.let(Uri::parse)
        setContent {
            MaterialTheme {
                EmulatorScreen(uri = uri, onExit = { finish() })
            }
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
            val audio = createAudioTrack()
            audio.play()
            try {
                while (isActive) {
                    val output = withContext(Dispatchers.Default) {
                        NativeCore.nativeRunFrame()
                        val width = NativeCore.nativeGetVideoWidth()
                        val height = NativeCore.nativeGetVideoHeight()
                        val pixels = NativeCore.nativeGetVideoFrame()
                        val samples = NativeCore.nativeDrainAudio()
                        QuadFrame(width, height, pixels, samples)
                    }

                    if (output.width > 0 && output.height > 0 &&
                        output.pixels.size == output.width * output.height) {
                        frame = Bitmap.createBitmap(
                            output.pixels, output.width, output.height, Bitmap.Config.ARGB_8888
                        )
                    }
                    if (output.audio.isNotEmpty()) {
                        withContext(Dispatchers.IO) {
                            audio.write(output.audio, 0, output.audio.size)
                        }
                    }
                    delay(1)
                }
            } finally {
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
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Text("Aguardando o primeiro frame...", color = Color.White)
            }
        }

        Spacer(Modifier.height(10.dp))
        Text("Controles básicos", color = Color(0xFFB8C0CE), fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PadButton("↑", 4, pressedMask) { pressedMask = it }
            PadButton("↓", 5, pressedMask) { pressedMask = it }
            PadButton("←", 6, pressedMask) { pressedMask = it }
            PadButton("→", 7, pressedMask) { pressedMask = it }
            Spacer(Modifier.width(8.dp))
            PadButton("B", 0, pressedMask) { pressedMask = it }
            PadButton("A", 8, pressedMask) { pressedMask = it }
            PadButton("Y", 1, pressedMask) { pressedMask = it }
            PadButton("X", 9, pressedMask) { pressedMask = it }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PadButton("L", 10, pressedMask) { pressedMask = it }
            PadButton("START", 3, pressedMask) { pressedMask = it }
            PadButton("SELECT", 2, pressedMask) { pressedMask = it }
            PadButton("R", 11, pressedMask) { pressedMask = it }
        }
    }

    LaunchedEffect(pressedMask) {
        NativeCore.nativeSetJoypadMask(pressedMask)
    }
}

private data class QuadFrame(
    val width: Int,
    val height: Int,
    val pixels: IntArray,
    val audio: ShortArray
)

@Composable
private fun PadButton(label: String, bit: Int, mask: Int, onMaskChange: (Int) -> Unit) {
    Button(
        onClick = { onMaskChange(mask xor (1 shl bit)) },
        modifier = Modifier.defaultMinSize(minWidth = 42.dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
    ) {
        Text(label, fontSize = 11.sp)
    }
}

private fun createAudioTrack(): AudioTrack {
    val sampleRate = 32728
    val minimum = AudioTrack.getMinBufferSize(
        sampleRate,
        AudioFormat.CHANNEL_OUT_STEREO,
        AudioFormat.ENCODING_PCM_16BIT
    ).coerceAtLeast(sampleRate / 4)
    return AudioTrack(
        AudioManager.STREAM_MUSIC,
        sampleRate,
        AudioFormat.CHANNEL_OUT_STEREO,
        AudioFormat.ENCODING_PCM_16BIT,
        minimum,
        AudioTrack.MODE_STREAM
    )
}
