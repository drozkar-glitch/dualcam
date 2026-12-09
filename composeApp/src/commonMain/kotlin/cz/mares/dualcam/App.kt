package cz.mares.dualcam

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun App(
    previewMode: Boolean = false,
    forceDarkTheme: Boolean? = null
) {
    val darkTheme = forceDarkTheme ?: isSystemInDarkTheme()
    DualCamTheme(darkTheme = darkTheme) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
            ) {
                val isPortrait = maxHeight >= maxWidth
                if (previewMode) {
                    DualCamViewfinderLayout(
                        isPortrait = isPortrait,
                        controller = null,
                        runMode = CameraRunMode.CONCURRENT_DUAL
                    )
                } else {
                    val controller = rememberDualCamController(isPortrait = isPortrait)
                    if (controller.hasPermission) {
                        DualCamViewfinderLayout(
                            isPortrait = isPortrait,
                            controller = controller,
                            runMode = controller.runMode
                        )
                    } else {
                        PermissionRequestContent(
                            requestedOnce = controller.permissionRequestedOnce,
                            onRequest = { controller.requestPermission() },
                            onOpenSettings = { controller.openSystemSettings() }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DualCamViewfinderLayout(
    isPortrait: Boolean,
    controller: DualCamController?,
    runMode: CameraRunMode
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    val zoomPresets = remember { listOf(1f, 2f, 5f) }
    var zoomIdx by rememberSaveable { mutableStateOf(0) }
    var shapeOrdinal by rememberSaveable { mutableStateOf(0) }
    var pipNormX by rememberSaveable { mutableStateOf(0.04f) }
    var pipNormY by rememberSaveable { mutableStateOf(0.04f) }
    var showInfoDialog by rememberSaveable { mutableStateOf(false) }

    var isCapturing by remember { mutableStateOf(false) }
    var statusToastText by remember { mutableStateOf<String?>(null) }
    var statusToastTick by remember { mutableStateOf(0) }

    var focusPointNorm by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var focusTick by remember { mutableStateOf(0) }

    val currentShape = PipShapeType.entries[shapeOrdinal.coerceIn(0, PipShapeType.entries.lastIndex)]
    val targetRatio = if (isPortrait) 9f / 16f else 16f / 9f

    LaunchedEffect(statusToastTick) {
        if (statusToastText != null) {
            delay(1800)
            statusToastText = null
        }
    }

    LaunchedEffect(focusTick) {
        if (focusPointNorm != null) {
            delay(1100)
            focusPointNorm = null
        }
    }

    LaunchedEffect(controller, zoomIdx) {
        controller?.setZoom(zoomPresets[zoomIdx.coerceIn(0, zoomPresets.lastIndex)])
    }

    val focusScale by animateFloatAsState(
        targetValue = if (focusPointNorm != null) 1f else 1.26f,
        animationSpec = tween(durationMillis = 220)
    )

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = if (isPortrait) 8.dp else 10.dp, vertical = 6.dp)
    ) {
        val availW = maxWidth
        val availH = maxHeight
        val containerRatio = availW.value / availH.value.coerceAtLeast(1f)

        val (vfWidth, vfHeight) = if (containerRatio > targetRatio) {
            (availH * targetRatio) to availH
        } else {
            availW to (availW / targetRatio)
        }

        val scaleDown = minOf(
            1f,
            (vfWidth.value * 0.40f) / currentShape.baseWidthDp,
            (vfHeight.value * 0.44f) / currentShape.baseHeightDp
        ).coerceAtLeast(0.55f)

        val pipWidthDp = (currentShape.baseWidthDp * scaleDown).dp
        val pipHeightDp = (currentShape.baseHeightDp * scaleDown).dp
        val scaledCornerDp = (currentShape.cornerRadiusDp * scaleDown).dp
        val pipComposeShape = currentShape.toComposeShape(scaledCornerDp)

        val vfWidthPx = with(density) { vfWidth.toPx() }.coerceAtLeast(1f)
        val vfHeightPx = with(density) { vfHeight.toPx() }.coerceAtLeast(1f)
        val pipWidthPx = with(density) { pipWidthDp.toPx() }.coerceAtLeast(1f)
        val pipHeightPx = with(density) { pipHeightDp.toPx() }.coerceAtLeast(1f)
        val reticleSizePx = with(density) { 56.dp.toPx() }

        val maxTravelXPx = (vfWidthPx - pipWidthPx).coerceAtLeast(1f)
        val maxTravelYPx = (vfHeightPx - pipHeightPx).coerceAtLeast(1f)

        val currentOffsetXPx = pipNormX.coerceIn(0f, 1f) * maxTravelXPx
        val currentOffsetYPx = pipNormY.coerceIn(0f, 1f) * maxTravelYPx

        val latestTravelX by rememberUpdatedState(maxTravelXPx)
        val latestTravelY by rememberUpdatedState(maxTravelYPx)
        val latestVfW by rememberUpdatedState(vfWidthPx)
        val latestVfH by rememberUpdatedState(vfHeightPx)

        val showToast: (String) -> Unit = { msg ->
            statusToastText = msg
            statusToastTick++
        }

        val triggerOpenGallery: () -> Unit = {
            if (controller == null) {
                showToast("Otevírání galerie")
            } else {
                val infoMsg = controller.openGallery()
                if (infoMsg != null) {
                    showToast(infoMsg)
                }
            }
        }

        val triggerCapture: () -> Unit = {
            if (!isCapturing) {
                if (controller == null) {
                    showToast("Uloženo do galerie")
                } else {
                    isCapturing = true
                    val spec = PipPlacementSpec(
                        shape = currentShape,
                        isPortrait = isPortrait,
                        targetAspectRatio = targetRatio,
                        pipLeftFraction = (currentOffsetXPx / vfWidthPx).coerceIn(0f, 1f),
                        pipTopFraction = (currentOffsetYPx / vfHeightPx).coerceIn(0f, 1f),
                        pipWidthFraction = (pipWidthPx / vfWidthPx).coerceIn(0.05f, 1f),
                        pipHeightFraction = (pipHeightPx / vfHeightPx).coerceIn(0.05f, 1f),
                        cornerRadiusFractionOfPipW = if (currentShape == PipShapeType.ROUNDED_RECT) {
                            (with(density) { scaledCornerDp.toPx() } / pipWidthPx).coerceIn(0f, 0.5f)
                        } else {
                            0f
                        }
                    )
                    scope.launch {
                        val outcome = controller.capturePhoto(spec)
                        isCapturing = false
                        showToast(outcome.message)
                    }
                }
            }
        }

        // HLEDÁČEK S OBĚMA KAMERAMI A KLEPNUTÍM PRO ZAOSTŘENÍ (levý horní roh zcela volný)
        Box(
            modifier = Modifier
                .size(vfWidth, vfHeight)
                .align(Alignment.Center)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF0B101B))
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                    shape = RoundedCornerShape(22.dp)
                )
        ) {
            if (controller == null) {
                SimulatedCameraBackdrop(isFront = false, modifier = Modifier.fillMaxSize())
            } else {
                DualCamBackPreview(
                    controller = controller,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Vrstva pro zaostření a měření expozice klepnutím (Tap-to-Focus)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(controller) {
                        detectTapGestures { tapOffset ->
                            val normX = (tapOffset.x / latestVfW).coerceIn(0f, 1f)
                            val normY = (tapOffset.y / latestVfH).coerceIn(0f, 1f)
                            controller?.focusAt(normX, normY)
                            focusPointNorm = normX to normY
                            focusTick++
                        }
                    }
            )

            // Animovaný zaostřovací terčík v místě dotyku
            val activeFocus = focusPointNorm
            if (activeFocus != null) {
                val fx = (activeFocus.first * vfWidthPx - reticleSizePx * 0.5f)
                    .coerceIn(4f, (vfWidthPx - reticleSizePx - 4f).coerceAtLeast(4f))
                val fy = (activeFocus.second * vfHeightPx - reticleSizePx * 0.5f)
                    .coerceIn(4f, (vfHeightPx - reticleSizePx - 4f).coerceAtLeast(4f))
                FocusReticleVector(
                    modifier = Modifier
                        .offset { IntOffset(fx.roundToInt(), fy.roundToInt()) }
                        .size(56.dp)
                        .graphicsLayer {
                            scaleX = focusScale
                            scaleY = focusScale
                        }
                )
            }

            // PŘESOUVATELNÝ VÝŘEZ PŘEDNÍ KAMERY (PiP)
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            currentOffsetXPx.roundToInt(),
                            currentOffsetYPx.roundToInt()
                        )
                    }
                    .size(pipWidthDp, pipHeightDp)
                    .clip(pipComposeShape)
                    .background(Color(0xFF162033))
                    .border(
                        width = 2.dp,
                        color = Color.White.copy(alpha = 0.85f),
                        shape = pipComposeShape
                    )
            ) {
                if (controller == null) {
                    SimulatedCameraBackdrop(isFront = true, modifier = Modifier.fillMaxSize())
                } else {
                    DualCamFrontPreview(
                        controller = controller,
                        shape = currentShape,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                // Dotyková vrstva nad PiP náhledem pro plynulý posun bez spuštění ostření pod ním
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                pipNormX = (pipNormX + dragAmount.x / latestTravelX).coerceIn(0f, 1f)
                                pipNormY = (pipNormY + dragAmount.y / latestTravelY).coerceIn(0f, 1f)
                            }
                        }
                )
            }
        }

        // NEBLOKUJÍCÍ OZNÁMENÍ (bez potvrzovacího okna po vyfocení)
        AnimatedVisibility(
            visible = statusToastText != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 14.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                tonalElevation = 4.dp,
                shadowElevation = 6.dp
            ) {
                Text(
                    text = statusToastText.orEmpty(),
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }

        // PLOVOUCÍ MINIMALISTICKÉ OVLÁDÁNÍ (>= 48.dp dotykové plochy)
        val requestedZoom = zoomPresets[zoomIdx.coerceIn(0, zoomPresets.lastIndex)]
        val zoomLabel = "${requestedZoom.roundToInt()}x"
        val hasPhotoBadge = controller?.hasCapturedPhoto == true

        if (isPortrait) {
            // Vpravo nahoře: Galerie + Info (levý horní roh zůstává 100% volný pro PiP)
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 12.dp, end = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FloatingCircleButton(
                    onClick = triggerOpenGallery,
                    sizeDp = 48
                ) {
                    GalleryVectorIcon(
                        tint = MaterialTheme.colorScheme.onSurface,
                        hasBadge = hasPhotoBadge,
                        badgeColor = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                }

                FloatingCircleButton(
                    onClick = { showInfoDialog = true },
                    sizeDp = 48
                ) {
                    InfoVectorIcon(
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 22.dp, start = 24.dp, end = 24.dp)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                FloatingCircleButton(
                    onClick = { shapeOrdinal = currentShape.next().ordinal },
                    sizeDp = 52
                ) {
                    ShapeVectorIcon(
                        shape = currentShape,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(24.dp)
                    )
                }

                ShutterFloatingButton(
                    isCapturing = isCapturing,
                    sizeDp = 74,
                    onClick = triggerCapture
                )

                FloatingCircleButton(
                    onClick = { zoomIdx = (zoomIdx + 1) % zoomPresets.size },
                    sizeDp = 52
                ) {
                    Text(
                        text = zoomLabel,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        } else {
            // V režimu na šířku: Info u pravého horního okraje a 4 akční tlačítka v pravém sloupci
            FloatingCircleButton(
                onClick = { showInfoDialog = true },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 12.dp, end = 74.dp),
                sizeDp = 48
            ) {
                InfoVectorIcon(
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(21.dp)
                )
            }

            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 14.dp, top = 8.dp, bottom = 8.dp)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceEvenly,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                FloatingCircleButton(
                    onClick = triggerOpenGallery,
                    sizeDp = 48
                ) {
                    GalleryVectorIcon(
                        tint = MaterialTheme.colorScheme.onSurface,
                        hasBadge = hasPhotoBadge,
                        badgeColor = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                }

                FloatingCircleButton(
                    onClick = { shapeOrdinal = currentShape.next().ordinal },
                    sizeDp = 50
                ) {
                    ShapeVectorIcon(
                        shape = currentShape,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(23.dp)
                    )
                }

                ShutterFloatingButton(
                    isCapturing = isCapturing,
                    sizeDp = 68,
                    onClick = triggerCapture
                )

                FloatingCircleButton(
                    onClick = { zoomIdx = (zoomIdx + 1) % zoomPresets.size },
                    sizeDp = 50
                ) {
                    Text(
                        text = zoomLabel,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Vestavěný prohlížeč posledního snímku (využitý na iOS po ručním klepnutí na ikonu Galerie)
        if (controller != null && controller.isInAppPreviewOpen) {
            InAppLastPhotoOverlay(controller = controller)
        }
    }

    if (showInfoDialog) {
        DualCamInfoDialog(
            runMode = runMode,
            currentShape = currentShape,
            onDismiss = { showInfoDialog = false }
        )
    }
}

@Composable
private fun InAppLastPhotoOverlay(controller: DualCamController) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xF2080C14))
            .clickable(enabled = true, onClick = {})
    ) {
        DualCamLastPhotoPreview(
            controller = controller,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 72.dp)
        )

        Text(
            text = "Poslední vyfocený snímek",
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 20.dp, top = 22.dp)
        )

        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 12.dp, end = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FloatingCircleButton(
                onClick = { controller.shareLastPhoto() },
                sizeDp = 48
            ) {
                ShareVectorIcon(
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(21.dp)
                )
            }

            FloatingCircleButton(
                onClick = { controller.closeInAppPreview() },
                sizeDp = 48
            ) {
                CloseVectorIcon(
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(21.dp)
                )
            }
        }
    }
}

@Composable
private fun FloatingCircleButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sizeDp: Int = 52,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.86f),
        tonalElevation = 4.dp,
        shadowElevation = 6.dp
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            content()
        }
    }
}

@Composable
private fun ShutterFloatingButton(
    isCapturing: Boolean,
    sizeDp: Int = 74,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.32f))
            .border(3.dp, Color.White, CircleShape)
            .padding(6.dp)
            .clip(CircleShape)
            .background(if (isCapturing) Color.White.copy(alpha = 0.55f) else Color.White)
            .clickable(enabled = !isCapturing, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (isCapturing) {
            CircularProgressIndicator(
                modifier = Modifier.size(26.dp),
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 2.8.dp
            )
        }
    }
}

@Composable
private fun PermissionRequestContent(
    requestedOnce: Boolean,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier.widthIn(max = 420.dp),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                DualLensVectorIcon(
                    primaryTint = MaterialTheme.colorScheme.primary,
                    accentTint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(76.dp)
                )

                Spacer(modifier = Modifier.height(18.dp))

                Text(
                    text = "DualCam PM",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = "Pro souběžné focení zadní i přední kamerou a uložení složeného snímku do galerie povol přístup k fotoaparátu.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(22.dp))

                Button(
                    onClick = onRequest,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text(
                        text = "Povolit fotoaparát",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp
                    )
                }

                if (requestedOnce) {
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onOpenSettings,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Text(text = "Otevřít nastavení systému")
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                Text(
                    text = "© 2026 Created by Pavel Mareš",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun DualCamInfoDialog(
    runMode: CameraRunMode,
    currentShape: PipShapeType,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                DualLensVectorIcon(
                    primaryTint = MaterialTheme.colorScheme.primary,
                    accentTint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(36.dp)
                )
                Column {
                    Text(
                        text = "DualCam PM",
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = runMode.badgeCz,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "• Klepnutím kamkoliv do hledáčku okamžitě přeostříš a změříš expozici na vybraný bod.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "• Přední výřez (${currentShape.labelCz}) můžeš libovolně přetáhnout prstem a tlačítkem Galerie otevřeš vyfocené snímky.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "© 2026 Created by Pavel Mareš",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("Zavřít")
            }
        }
    )
}
