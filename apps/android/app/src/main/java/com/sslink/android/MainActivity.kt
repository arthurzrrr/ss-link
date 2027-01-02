
package com.sslink.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.sslink.android.ui.theme.SSLinkAndroidTheme
import java.security.SecureRandom

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            SSLinkAndroidTheme {
                MainScreen()
            }
        }
    }
}

private const val ROOM_ALPHABET =
    "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

private fun generateRoomCode(): String {
    val random = SecureRandom()
    return buildString {
        repeat(6) {
            append(ROOM_ALPHABET[random.nextInt(ROOM_ALPHABET.length)])
        }
    }
}

private fun generateQrCode(content: String): Bitmap {
    val size = 400
    val matrix = QRCodeWriter().encode(
        content,
        BarcodeFormat.QR_CODE,
        size,
        size
    )

    val bitmap = Bitmap.createBitmap(
        size,
        size,
        Bitmap.Config.ARGB_8888
    )

    for (x in 0 until size) {
        for (y in 0 until size) {
            bitmap.setPixel(
                x,
                y,
                if (matrix[x, y]) Color.Black.toArgb()
                else android.graphics.Color.WHITE
            )
        }
    }

    return bitmap
}

@Composable
fun MainScreen() {
    var roomCode by remember { mutableStateOf("") }
    var status by remember {
        mutableStateOf("Conecte-se com seus amigos para jogar juntos.")
    }
    var connected by remember { mutableStateOf(false) }
    var players by remember { mutableStateOf(emptyList<RoomPlayer>()) }

    val context = LocalContext.current
    val romPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
                // Alguns provedores não oferecem permissão persistente; a cópia é imediata.
            }
            context.startActivity(
                Intent(context, EmulatorActivity::class.java)
                    .putExtra(EmulatorActivity.EXTRA_ROM_URI, uri.toString())
            )
        }
    }

    val backgroundColor = Color(0xFF090D18)
    val cardColor = Color(0xB31A2030)
    val accentColor = Color(0xFFEAF1FF)
    val greenColor = Color(0xFF9CE8C0)

    val connection = remember {
        RoomConnection { message ->
            status = message
            when {
                message.startsWith("Conectado à sala!") -> connected = true
                message.startsWith("Erro de conexão:") ||
                    message.startsWith("Conexão encerrada.") ||
                    message.startsWith("Entrada recusada:") -> connected = false
                // Avisos de entrada/saída de outros jogadores não encerram nossa sessão.
            }
        }
    }

    // Leitor de QR Code
    val scanLauncher = rememberLauncherForActivityResult(
        contract = ScanContract()
    ) { result ->

        val scannedContent = result.contents?.trim()

        if (scannedContent != null) {
            val scannedCode = scannedContent.uppercase()

            if (
                scannedCode.length == 6 &&
                scannedCode.all { it in ROOM_ALPHABET }
            ) {
                roomCode = scannedCode
                connection.connect(scannedCode)
            } else {
                status = "QR Code inválido. Escaneie o código de uma sala ss-link."
            }
        }
    }

    DisposableEffect(connection) {
        connection.onPlayers = { updatedPlayers ->
            players = updatedPlayers
        }

        onDispose {
            connection.disconnect()
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        modifier = Modifier.fillMaxSize()
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize()) {
            AnimatedMeshBackground()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {

            Text(
                text = "ss-link",
                fontSize = 36.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-1).sp,
                color = Color.White
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "DUAS PARTIDAS. UM MUNDO COMPARTILHADO.",
                fontSize = 10.sp,
                letterSpacing = 2.1.sp,
                color = Color(0xFFB7C1D4)
            )

            Spacer(modifier = Modifier.height(20.dp))

            OutlinedButton(
                onClick = { romPicker.launch(arrayOf("*/*")) },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(16.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x66FFFFFF)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
            ) {
                Text("Abrir jogo", fontWeight = FontWeight.Medium)
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (connected) {

                // LOBBY

                Text(
                    text = "SALA DE ESPERA",
                    fontSize = 13.sp,
                    letterSpacing = 2.sp,
                    color = accentColor,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(20.dp))

                Text(
                    text = "Sala",
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )

                Spacer(modifier = Modifier.height(24.dp))

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = cardColor
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {

                        Text(
                            text = "Jogadores",
                            color = Color.White,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold
                        )

                        val orderedPlayers = players.sortedBy {
                            if (it.isHost) 0 else 1
                        }

                        PlayerSlot(
                            title = "JOGADOR 1",
                            player = orderedPlayers.getOrNull(0),
                            cardColor = Color(0x8CFFFFFF),
                            greenColor = greenColor
                        )

                        PlayerSlot(
                            title = "JOGADOR 2",
                            player = orderedPlayers.getOrNull(1),
                            cardColor = Color(0xFF292E3A),
                            greenColor = greenColor
                        )

                        Text(
                            text = "${players.size}/2 jogadores conectados",
                            color = Color(0xFFB7C1D4),
                            fontSize = 12.sp,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.End
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = cardColor
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {

                        Text(
                            text = "CÓDIGO DA SALA",
                            color = Color(0xFFD0D8E6),
                            fontSize = 12.sp,
                            letterSpacing = 2.sp
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        TextButton(
                            onClick = {
                                val clipboard =
                                    context.getSystemService(
                                        Context.CLIPBOARD_SERVICE
                                    ) as ClipboardManager

                                clipboard.setPrimaryClip(
                                    ClipData.newPlainText(
                                        "Room Code",
                                        roomCode
                                    )
                                )

                                Toast.makeText(
                                    context,
                                    "Código copiado!",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        ) {
                            Text(
                                text = roomCode,
                                color = greenColor,
                                fontSize = 32.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 5.sp
                            )
                        }

                        Text(
                            text = "Toque no código para copiá-lo",
                            color = Color(0xFF9298A5),
                            fontSize = 12.sp
                        )

                        Spacer(modifier = Modifier.height(22.dp))

                        val qrBitmap = remember(roomCode) {
                            generateQrCode(roomCode)
                        }

                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "QR Code da sala",
                            modifier = Modifier
                                .size(190.dp)
                                .background(
                                    Color.White,
                                    RoundedCornerShape(12.dp)
                                )
                                .padding(10.dp)
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        Text(
                            text = "Compartilhe o código com seu amigo.",
                            color = Color(0xFFADB2BE),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center
                        )

                        Text(
                            text = "O QR Code contém o código da sala.",
                            color = Color(0xFF9298A5),
                            fontSize = 11.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                OutlinedButton(
                    onClick = {
                        connection.disconnect()
                        connected = false
                        players = emptyList()
                        roomCode = ""
                        status = "Você saiu da sala."
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x88FFFFFF)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                ) {
                    Text("Sair da sala")
                }

            } else {

                // TELA INICIAL

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = cardColor
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {

                        Text(
                            text = "Multijogador",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White
                        )

                        Text(
                            text = "Crie uma sala e convide um amigo para jogar.",
                            fontSize = 14.sp,
                            color = Color(0xFFADB2BE)
                        )

                        Button(
                            onClick = {
                                val newCode = generateRoomCode()
                                roomCode = newCode
                                connection.connect(newCode)
                            },
                            enabled = !connected,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xDDEAF1FF),
                                contentColor = Color(0xFF111827)
                            )
                        ) {
                            Text(
                                text = "Criar sala",
                                fontWeight = FontWeight.Bold
                            )
                        }

                        HorizontalDivider(
                            color = Color(0xFF383D49)
                        )

                        OutlinedTextField(
                            value = roomCode,
                            onValueChange = {
                                roomCode = it.uppercase()
                                    .filter { c -> c in ROOM_ALPHABET }
                                    .take(6)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = {
                                Text("Digite o código da sala")
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.Characters
                            ),
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                focusedBorderColor = accentColor,
                                unfocusedBorderColor = Color(0xFF555B68),
                                focusedPlaceholderColor = Color(0xFF9298A5),
                                unfocusedPlaceholderColor = Color(0xFF9298A5),
                                cursorColor = accentColor
                            )
                        )

                        OutlinedButton(
                            onClick = {
                                connection.connect(roomCode)
                            },
                            enabled = !connected && roomCode.length == 6,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp),
                            shape = RoundedCornerShape(16.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x88FFFFFF)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                        ) {
                            Text(
                                text = "Entrar na sala",
                                fontWeight = FontWeight.Bold
                            )
                        }

                        // BOTÃO SCAN QR CODE

                        OutlinedButton(
                            onClick = {
                                val options = ScanOptions().apply {
                                    setDesiredBarcodeFormats(
                                        ScanOptions.QR_CODE
                                    )
                                    setPrompt("Escaneie o QR Code da sala")
                                    setBeepEnabled(false)
                                    setOrientationLocked(false)
                                }

                                scanLauncher.launch(options)
                            },
                            enabled = !connected,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp),
                            shape = RoundedCornerShape(16.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x88FFFFFF)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                        ) {
                            Text(
                                text = "Ler QR Code",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                Text(
                    text = status,
                    fontSize = 13.sp,
                    color = Color(0xFFADB2BE),
                    textAlign = TextAlign.Center
                )
            }

            Spacer(modifier = Modifier.height(32.dp))

            Text(
                text = "ss-link para Android • Em desenvolvimento",
                fontSize = 11.sp,
                color = Color(0xFF656B78)
            )
            }
        }
    }
}

@Composable
private fun AnimatedMeshBackground() {
    val transition = rememberInfiniteTransition(label = "mesh-gradient")
    val driftA = transition.animateFloat(
        initialValue = 0.08f,
        targetValue = 0.82f,
        animationSpec = infiniteRepeatable(
            animation = tween(18000, easing = FastOutSlowInEasing),
            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse
        ),
        label = "mesh-drift-a"
    )
    val driftB = transition.animateFloat(
        initialValue = 0.86f,
        targetValue = 0.18f,
        animationSpec = infiniteRepeatable(
            animation = tween(23000, easing = FastOutSlowInEasing),
            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse
        ),
        label = "mesh-drift-b"
    )
    Canvas(modifier = Modifier.fillMaxSize()) {
        drawRect(color = Color(0xFF090D18))
        drawRect(brush = Brush.radialGradient(
            colors = listOf(Color(0x663F67B8), Color.Transparent),
            center = Offset(size.width * driftA.value, size.height * 0.22f),
            radius = size.maxDimension * 0.82f
        ))
        drawRect(brush = Brush.radialGradient(
            colors = listOf(Color(0x554A9B9A), Color.Transparent),
            center = Offset(size.width * driftB.value, size.height * 0.78f),
            radius = size.maxDimension * 0.76f
        ))
        drawRect(brush = Brush.radialGradient(
            colors = listOf(Color(0x443D4C88), Color.Transparent),
            center = Offset(size.width * 0.52f, size.height * 0.48f),
            radius = size.maxDimension * 0.9f
        ))
    }
}

@Composable
private fun PlayerSlot(
    title: String,
    player: RoomPlayer?,
    cardColor: Color,
    greenColor: Color
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = cardColor
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {

            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = title,
                    color = Color(0xFF9298A5),
                    fontSize = 11.sp,
                    letterSpacing = 1.5.sp
                )

                Spacer(modifier = Modifier.height(5.dp))

                Text(
                    text = player?.name ?: "Aguardando jogador...",
                    color = if (player != null) Color.White
                    else Color(0xFF777E8C),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )

                if (player?.isHost == true) {
                    Text(
                        text = "ANFITRIÃO",
                        color = greenColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Text(
                text = if (player != null) "● CONECTADO" else "○ VAZIO",
                color = if (player != null) greenColor
                else Color(0xFF777E8C),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
