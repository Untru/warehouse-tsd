package com.warehouse.tsd.feature.receiving

import android.view.ViewGroup
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.warehouse.tsd.core.scanner.CameraBarcodeAnalyzer
import java.util.concurrent.Executors

/**
 * Полноэкранный оверлей сканирования штрихкодов камерой (CameraX + Bundled ML Kit, 100% оффлайн).
 * Поддерживает фонарик (Torch), потоковый режим и защиту от многократного срабатывания на один кадр.
 */
@Composable
fun CameraScannerOverlay(
    onBarcodeScanned: (rawBarcode: String, symbology: String) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }

    var torchEnabled by remember { mutableStateOf(false) }
    var continuousMode by remember { mutableStateOf(false) }
    var lastDetectedCode by remember { mutableStateOf<String?>(null) }
    var lastDetectedAtMs by remember { mutableLongStateOf(0L) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var cameraError by remember { mutableStateOf<String?>(null) }

    val analyzer = remember {
        CameraBarcodeAnalyzer { raw, symbology ->
            val now = System.currentTimeMillis()
            // Защита от 30 FPS повторов одного и того же штрихкода в кадре (окно 1.4 сек)
            if (raw == lastDetectedCode && (now - lastDetectedAtMs) < 1_400L) {
                return@CameraBarcodeAnalyzer
            }
            lastDetectedCode = raw
            lastDetectedAtMs = now
            ContextCompat.getMainExecutor(context).execute {
                onBarcodeScanned(raw, symbology)
                if (!continuousMode) {
                    onClose()
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { boundCamera?.cameraControl?.enableTorch(false) }
            runCatching { analyzer.close() }
            runCatching { analysisExecutor.shutdown() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        AndroidView(
            factory = { ctx ->
                val previewView = PreviewView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                }

                val providerFuture = ProcessCameraProvider.getInstance(ctx)
                providerFuture.addListener(
                    {
                        runCatching {
                            val provider = providerFuture.get()
                            val preview = Preview.Builder().build().also {
                                it.surfaceProvider = previewView.surfaceProvider
                            }
                            val imageAnalysis = ImageAnalysis.Builder()
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                                .also { it.setAnalyzer(analysisExecutor, analyzer) }

                            provider.unbindAll()
                            boundCamera = provider.bindToLifecycle(
                                lifecycleOwner,
                                CameraSelector.DEFAULT_BACK_CAMERA,
                                preview,
                                imageAnalysis,
                            )
                        }.onFailure { err ->
                            cameraError = "Не удалось запустить камеру: ${err.message}"
                        }
                    },
                    ContextCompat.getMainExecutor(ctx),
                )
                previewView
            },
            modifier = Modifier.fillMaxSize(),
        )

        // Верхняя панель статуса
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(Color(0xAA0F172A))
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Text(
                "Сканер камеры (ML Kit Offline)",
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                cameraError ?: "Наведите рамку на EAN-13, Code128, GS1 DataMatrix или QR",
                color = if (cameraError != null) Color(0xFFFCA5A5) else Color(0xFFCBD5E1),
                style = MaterialTheme.typography.bodySmall,
            )
            lastDetectedCode?.let {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Последний скан: $it",
                    color = Color(0xFF86EFAC),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        // Прицельная рамка по центру
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .width(270.dp)
                .height(170.dp)
                .border(3.dp, Color(0xFF22C55E), RoundedCornerShape(14.dp))
        )

        // Нижняя панель управления: фонарик, потоковый режим и закрытие
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(Color(0xCC0F172A))
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Потоковый режим (не закрывать после скана)", color = Color.White, style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = continuousMode,
                    onCheckedChange = { continuousMode = it },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        torchEnabled = !torchEnabled
                        boundCamera?.cameraControl?.enableTorch(torchEnabled)
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (torchEnabled) "Фонарик: ВКЛ" else "Фонарик: ВЫКЛ", color = Color.White)
                }
                Button(
                    onClick = onClose,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Закрыть")
                }
            }
        }
    }
}
