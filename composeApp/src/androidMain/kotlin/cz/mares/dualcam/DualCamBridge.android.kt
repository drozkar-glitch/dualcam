package cz.mares.dualcam

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.Rational
import android.util.Size
import android.view.Surface
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ConcurrentCamera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

private tailrec fun Context.findLifecycleOwner(): LifecycleOwner? = when (this) {
    is LifecycleOwner -> this
    is ContextWrapper -> baseContext.findLifecycleOwner()
    else -> null
}

private fun requiredAndroidPermissions(): Array<String> {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        arrayOf(Manifest.permission.CAMERA)
    } else {
        arrayOf(Manifest.permission.CAMERA, Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }
}

private fun hasAllRequiredPermissions(context: Context): Boolean {
    return requiredAndroidPermissions().all { perm ->
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }
}

private fun currentSurfaceRotation(context: Context): Int {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        runCatching { context.display.rotation }.getOrDefault(Surface.ROTATION_0)
    } else {
        @Suppress("DEPRECATION")
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        @Suppress("DEPRECATION")
        wm?.defaultDisplay?.rotation ?: Surface.ROTATION_0
    }
}

private class AndroidDualCamController(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner?,
    private val cameraExecutor: ExecutorService,
    private val onLaunchPermission: (Array<String>) -> Unit
) : DualCamController {

    override var hasPermission by mutableStateOf(hasAllRequiredPermissions(context))
    override var permissionRequestedOnce by mutableStateOf(false)
    override var runMode by mutableStateOf(CameraRunMode.INITIALIZING)
    override var currentZoomRatio by mutableStateOf(1f)
    override var maxSupportedZoom by mutableStateOf(5f)
    override var hasCapturedPhoto by mutableStateOf(false)
    override var isInAppPreviewOpen by mutableStateOf(false)

    var lastPreviewBitmap by mutableStateOf<Bitmap?>(null)
        private set
    private var lastSavedUri: Uri? = null

    val backPreviewView = PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
    }

    val frontPreviewView = PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
    }

    private var cameraProvider: ProcessCameraProvider? = null
    private var backCamera: Camera? = null
    private var backCapture: ImageCapture? = null
    private var frontCapture: ImageCapture? = null
    private var lastIsPortrait: Boolean = true
    private var desiredZoomRatio: Float = 1f

    fun refreshPermissionState() {
        hasPermission = hasAllRequiredPermissions(context)
    }

    override fun requestPermission() {
        permissionRequestedOnce = true
        onLaunchPermission(requiredAndroidPermissions())
    }

    override fun openSystemSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    override fun setZoom(ratio: Float) {
        desiredZoomRatio = ratio
        applyZoomToBackCamera()
    }

    override fun focusAt(normX: Float, normY: Float) {
        val cam = backCamera ?: return
        val clampedX = normX.coerceIn(0f, 1f)
        val clampedY = normY.coerceIn(0f, 1f)
        runCatching {
            val viewW = backPreviewView.width.toFloat()
            val viewH = backPreviewView.height.toFloat()
            val point = if (viewW > 1f && viewH > 1f) {
                backPreviewView.meteringPointFactory.createPoint(
                    clampedX * viewW,
                    clampedY * viewH
                )
            } else {
                SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(clampedX, clampedY)
            }
            val action = FocusMeteringAction.Builder(
                point,
                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
            )
                .setAutoCancelDuration(3, TimeUnit.SECONDS)
                .build()
            cam.cameraControl.startFocusAndMetering(action)
        }
    }

    override fun openGallery(): String? {
        val savedUri = lastSavedUri
        if (savedUri != null) {
            val viewPhotoIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(savedUri, "image/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { context.startActivity(viewPhotoIntent) }.isSuccess) {
                return null
            }
        }

        val galleryCategoryIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_APP_GALLERY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(galleryCategoryIntent) }.isSuccess) {
            return null
        }

        val mediaBucketIntent = Intent(
            Intent.ACTION_VIEW,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(mediaBucketIntent) }.isSuccess) {
            return null
        }

        if (lastPreviewBitmap != null) {
            isInAppPreviewOpen = true
            return null
        }

        return "Galerie není v zařízení dostupná"
    }

    override fun closeInAppPreview() {
        isInAppPreviewOpen = false
    }

    override fun shareLastPhoto() {
        val uri = lastSavedUri ?: return
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "Sdílet snímek").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(chooser) }
    }

    private fun applyZoomToBackCamera() {
        val cam = backCamera ?: return
        val zoomState = cam.cameraInfo.zoomState.value
        val minZ = zoomState?.minZoomRatio ?: 1f
        val maxZ = (zoomState?.maxZoomRatio ?: 5f).coerceAtLeast(minZ)
        maxSupportedZoom = maxZ
        val clamped = desiredZoomRatio.coerceIn(minZ, maxZ)
        currentZoomRatio = clamped
        cam.cameraControl.setZoomRatio(clamped)
    }

    fun bindCameras(isPortrait: Boolean) {
        lastIsPortrait = isPortrait
        val owner = lifecycleOwner ?: run {
            runMode = CameraRunMode.UNAVAILABLE
            return
        }
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            val provider = runCatching { future.get() }.getOrNull() ?: run {
                runMode = CameraRunMode.UNAVAILABLE
                return@addListener
            }
            cameraProvider = provider
            bindWithProvider(provider, owner, isPortrait)
        }, ContextCompat.getMainExecutor(context))
    }

    private fun bindWithProvider(
        provider: ProcessCameraProvider,
        owner: LifecycleOwner,
        isPortrait: Boolean
    ) {
        runCatching { provider.unbindAll() }
        backCamera = null

        val rotation = currentSurfaceRotation(context)
        val rational = if (isPortrait) Rational(9, 16) else Rational(16, 9)
        val viewPort = ViewPort.Builder(rational, rotation).build()

        val concurrentPair = provider.availableConcurrentCameraInfos.firstOrNull { list ->
            list.any { it.lensFacing == CameraSelector.LENS_FACING_BACK } &&
                list.any { it.lensFacing == CameraSelector.LENS_FACING_FRONT }
        }

        if (concurrentPair != null) {
            val backSelector = concurrentPair.first { it.lensFacing == CameraSelector.LENS_FACING_BACK }.cameraSelector
            val frontSelector = concurrentPair.first { it.lensFacing == CameraSelector.LENS_FACING_FRONT }.cameraSelector

            val boundHigh = tryBindConcurrent(
                provider = provider,
                owner = owner,
                backSelector = backSelector,
                frontSelector = frontSelector,
                rotation = rotation,
                viewPort = viewPort,
                useSafeFallbackResolution = false
            )
            if (boundHigh) return

            val boundSafe = tryBindConcurrent(
                provider = provider,
                owner = owner,
                backSelector = backSelector,
                frontSelector = frontSelector,
                rotation = rotation,
                viewPort = viewPort,
                useSafeFallbackResolution = true
            )
            if (boundSafe) return
        }

        val hasBack = runCatching { provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) }.getOrDefault(false)
        if (hasBack) {
            val boundSingle = tryBindSingleBack(provider, owner, rotation, viewPort)
            if (boundSingle) return
        }

        runMode = CameraRunMode.SIMULATED_PREVIEW
    }

    private fun tryBindConcurrent(
        provider: ProcessCameraProvider,
        owner: LifecycleOwner,
        backSelector: CameraSelector,
        frontSelector: CameraSelector,
        rotation: Int,
        viewPort: ViewPort,
        useSafeFallbackResolution: Boolean
    ): Boolean {
        return runCatching {
            provider.unbindAll()

            val strategy = if (!useSafeFallbackResolution) {
                ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY
            } else {
                ResolutionStrategy(
                    Size(1920, 1080),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                )
            }
            val selector = ResolutionSelector.Builder()
                .setResolutionStrategy(strategy)
                .build()

            val bPreview = Preview.Builder()
                .setTargetRotation(rotation)
                .build()
                .also { it.setSurfaceProvider(backPreviewView.surfaceProvider) }

            val fPreview = Preview.Builder()
                .setTargetRotation(rotation)
                .build()
                .also { it.setSurfaceProvider(frontPreviewView.surfaceProvider) }

            val bCap = ImageCapture.Builder()
                .setCaptureMode(
                    if (!useSafeFallbackResolution) {
                        ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
                    } else {
                        ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
                    }
                )
                .setTargetRotation(rotation)
                .setResolutionSelector(selector)
                .build()

            val fCap = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setTargetRotation(rotation)
                .setResolutionSelector(selector)
                .build()

            val backGroup = UseCaseGroup.Builder()
                .addUseCase(bPreview)
                .addUseCase(bCap)
                .setViewPort(viewPort)
                .build()

            val frontGroup = UseCaseGroup.Builder()
                .addUseCase(fPreview)
                .addUseCase(fCap)
                .build()

            val concurrent = provider.bindToLifecycle(
                listOf(
                    ConcurrentCamera.SingleCameraConfig(backSelector, backGroup, owner),
                    ConcurrentCamera.SingleCameraConfig(frontSelector, frontGroup, owner)
                )
            )

            backCapture = bCap
            frontCapture = fCap
            backCamera = concurrent.cameras.firstOrNull {
                it.cameraInfo.lensFacing == CameraSelector.LENS_FACING_BACK
            }
            runMode = CameraRunMode.CONCURRENT_DUAL
            applyZoomToBackCamera()
            true
        }.getOrDefault(false)
    }

    private fun tryBindSingleBack(
        provider: ProcessCameraProvider,
        owner: LifecycleOwner,
        rotation: Int,
        viewPort: ViewPort
    ): Boolean {
        return runCatching {
            provider.unbindAll()
            val selector = ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                .build()

            val bPreview = Preview.Builder()
                .setTargetRotation(rotation)
                .build()
                .also { it.setSurfaceProvider(backPreviewView.surfaceProvider) }

            val bCap = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setTargetRotation(rotation)
                .setResolutionSelector(selector)
                .build()

            val group = UseCaseGroup.Builder()
                .addUseCase(bPreview)
                .addUseCase(bCap)
                .setViewPort(viewPort)
                .build()

            backCamera = provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, group)
            backCapture = bCap
            frontCapture = null
            runMode = CameraRunMode.SEQUENTIAL_FALLBACK
            applyZoomToBackCamera()
            true
        }.getOrDefault(false)
    }

    private suspend fun recordSavedPhoto(composed: Bitmap, savedUri: Uri) {
        val thumb = createDownscaledPreview(composed)
        withContext(Dispatchers.Main) {
            lastSavedUri = savedUri
            lastPreviewBitmap = thumb
            hasCapturedPhoto = true
        }
    }

    override suspend fun capturePhoto(spec: PipPlacementSpec): CaptureOutcome {
        return when (runMode) {
            CameraRunMode.CONCURRENT_DUAL -> captureConcurrent(spec)
            CameraRunMode.SEQUENTIAL_FALLBACK -> captureSequential(spec)
            CameraRunMode.SIMULATED_PREVIEW -> captureSimulated(spec)
            else -> CaptureOutcome(false, "Kamera se ještě připravuje")
        }
    }

    private suspend fun captureConcurrent(spec: PipPlacementSpec): CaptureOutcome {
        val bCap = backCapture ?: return CaptureOutcome(false, "Zadní kamera není připravená")
        val fCap = frontCapture ?: return CaptureOutcome(false, "Přední kamera není připravená")

        return withContext(Dispatchers.IO) {
            val rotation = currentSurfaceRotation(context)
            bCap.targetRotation = rotation
            fCap.targetRotation = rotation

            val backBmp = takeBitmapFromCapture(bCap, cameraExecutor, mirrorHorizontally = false)
            val frontBmp = takeBitmapFromCapture(fCap, cameraExecutor, mirrorHorizontally = true)

            if (backBmp == null || frontBmp == null) {
                backBmp?.recycle()
                frontBmp?.recycle()
                return@withContext CaptureOutcome(false, "Nepodařilo se vyfotit obě kamery")
            }

            val composed = composeDualBitmap(backBmp, frontBmp, spec)
            backBmp.recycle()
            frontBmp.recycle()

            val savedUri = saveBitmapToGallery(context, composed)
            if (savedUri != null) {
                recordSavedPhoto(composed, savedUri)
                composed.recycle()
                CaptureOutcome(true, "Uloženo do galerie")
            } else {
                composed.recycle()
                CaptureOutcome(false, "Uložení snímku selhalo")
            }
        }
    }

    private suspend fun captureSequential(spec: PipPlacementSpec): CaptureOutcome {
        val provider = cameraProvider ?: return CaptureOutcome(false, "Kamera není dostupná")
        val owner = lifecycleOwner ?: return CaptureOutcome(false, "Chybí aktivní okno")
        val bCap = backCapture ?: return CaptureOutcome(false, "Zadní kamera není připravená")

        val rotation = currentSurfaceRotation(context)
        bCap.targetRotation = rotation

        val backBmp = withContext(Dispatchers.IO) {
            takeBitmapFromCapture(bCap, cameraExecutor, mirrorHorizontally = false)
        } ?: return CaptureOutcome(false, "Vyfocení zadní kamery selhalo")

        val hasFront = runCatching { provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrDefault(false)
        val frontBmp = if (hasFront) {
            val tempFrontCap = withContext(Dispatchers.Main) {
                runCatching {
                    provider.unbindAll()
                    val cap = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .setTargetRotation(rotation)
                        .build()
                    provider.bindToLifecycle(owner, CameraSelector.DEFAULT_FRONT_CAMERA, cap)
                    cap
                }.getOrNull()
            }
            delay(260)
            val snapped = if (tempFrontCap != null) {
                withContext(Dispatchers.IO) {
                    takeBitmapFromCapture(tempFrontCap, cameraExecutor, mirrorHorizontally = true)
                }
            } else {
                null
            }
            withContext(Dispatchers.Main) {
                bindWithProvider(provider, owner, lastIsPortrait)
            }
            snapped ?: createSyntheticSampleBitmap(isFront = true, isPortrait = spec.isPortrait)
        } else {
            createSyntheticSampleBitmap(isFront = true, isPortrait = spec.isPortrait)
        }

        return withContext(Dispatchers.IO) {
            val composed = composeDualBitmap(backBmp, frontBmp, spec)
            backBmp.recycle()
            frontBmp.recycle()
            val savedUri = saveBitmapToGallery(context, composed)
            if (savedUri != null) {
                recordSavedPhoto(composed, savedUri)
                composed.recycle()
                CaptureOutcome(true, "Uloženo do galerie")
            } else {
                composed.recycle()
                CaptureOutcome(false, "Uložení snímku selhalo")
            }
        }
    }

    private suspend fun captureSimulated(spec: PipPlacementSpec): CaptureOutcome {
        return withContext(Dispatchers.IO) {
            val backBmp = createSyntheticSampleBitmap(isFront = false, isPortrait = spec.isPortrait)
            val frontBmp = createSyntheticSampleBitmap(isFront = true, isPortrait = spec.isPortrait)
            val composed = composeDualBitmap(backBmp, frontBmp, spec)
            backBmp.recycle()
            frontBmp.recycle()
            val savedUri = saveBitmapToGallery(context, composed)
            if (savedUri != null) {
                recordSavedPhoto(composed, savedUri)
                composed.recycle()
                CaptureOutcome(true, "Ukázkový snímek uložen")
            } else {
                composed.recycle()
                CaptureOutcome(false, "Uložení snímku selhalo")
            }
        }
    }
}

@Composable
actual fun rememberDualCamController(isPortrait: Boolean): DualCamController {
    val context = LocalContext.current
    val lifecycleOwner = remember(context) { context.findLifecycleOwner() }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }

    var controllerRef by remember { mutableStateOf<AndroidDualCamController?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        controllerRef?.refreshPermissionState()
    }

    val controller = remember(context, lifecycleOwner) {
        AndroidDualCamController(
            context = context,
            lifecycleOwner = lifecycleOwner,
            cameraExecutor = cameraExecutor,
            onLaunchPermission = { perms -> permissionLauncher.launch(perms) }
        ).also { controllerRef = it }
    }

    LaunchedEffect(Unit) {
        if (!controller.hasPermission) {
            controller.requestPermission()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                controller.refreshPermissionState()
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(observer)
        onDispose {
            lifecycleOwner?.lifecycle?.removeObserver(observer)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            cameraExecutor.shutdown()
        }
    }

    LaunchedEffect(controller.hasPermission, isPortrait) {
        if (controller.hasPermission) {
            controller.bindCameras(isPortrait)
        }
    }

    return controller
}

@Composable
actual fun DualCamBackPreview(
    controller: DualCamController,
    modifier: Modifier
) {
    val androidCtrl = controller as? AndroidDualCamController
    if (androidCtrl == null || androidCtrl.runMode == CameraRunMode.SIMULATED_PREVIEW) {
        SimulatedCameraBackdrop(isFront = false, modifier = modifier)
    } else {
        AndroidView(
            factory = { androidCtrl.backPreviewView },
            modifier = modifier
        )
    }
}

@Composable
actual fun DualCamFrontPreview(
    controller: DualCamController,
    shape: PipShapeType,
    modifier: Modifier
) {
    val androidCtrl = controller as? AndroidDualCamController
    if (androidCtrl != null && androidCtrl.runMode == CameraRunMode.CONCURRENT_DUAL) {
        AndroidView(
            factory = { androidCtrl.frontPreviewView },
            modifier = modifier
        )
    } else {
        SimulatedCameraBackdrop(isFront = true, modifier = modifier)
    }
}

@Composable
actual fun DualCamLastPhotoPreview(
    controller: DualCamController,
    modifier: Modifier
) {
    val androidCtrl = controller as? AndroidDualCamController
    val bmp = androidCtrl?.lastPreviewBitmap
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Poslední vyfocený snímek",
                contentScale = ContentScale.Fit,
                modifier = Modifier.matchParentSize()
            )
        }
    }
}

private fun createDownscaledPreview(source: Bitmap): Bitmap {
    val maxSide = 1280f
    val longest = maxOf(source.width, source.height).toFloat().coerceAtLeast(1f)
    if (longest <= maxSide) {
        return source.copy(Bitmap.Config.ARGB_8888, false)
    }
    val scale = maxSide / longest
    val w = (source.width * scale).roundToInt().coerceAtLeast(1)
    val h = (source.height * scale).roundToInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(source, w, h, true)
}

private suspend fun takeBitmapFromCapture(
    capture: ImageCapture,
    executor: ExecutorService,
    mirrorHorizontally: Boolean
): Bitmap? = suspendCancellableCoroutine { cont ->
    capture.takePicture(
        executor,
        object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val transformed = try {
                    val raw = image.toBitmap()
                    val crop = image.cropRect
                    val safeLeft = crop.left.coerceIn(0, (raw.width - 1).coerceAtLeast(0))
                    val safeTop = crop.top.coerceIn(0, (raw.height - 1).coerceAtLeast(0))
                    val safeW = crop.width().coerceIn(1, raw.width - safeLeft)
                    val safeH = crop.height().coerceIn(1, raw.height - safeTop)

                    val matrix = Matrix().apply {
                        postRotate(image.imageInfo.rotationDegrees.toFloat())
                        if (mirrorHorizontally) {
                            postScale(-1f, 1f)
                        }
                    }
                    val rotated = Bitmap.createBitmap(raw, safeLeft, safeTop, safeW, safeH, matrix, true)
                    if (rotated !== raw) {
                        raw.recycle()
                    }
                    rotated
                } catch (_: Throwable) {
                    null
                } finally {
                    image.close()
                }
                if (cont.isActive) {
                    cont.resume(transformed)
                } else {
                    transformed?.recycle()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                if (cont.isActive) {
                    cont.resume(null)
                }
            }
        }
    )
}

private fun centerCropToRatio(source: Bitmap, targetRatio: Float): Bitmap {
    val srcRatio = source.width.toFloat() / source.height.toFloat().coerceAtLeast(1f)
    var cropW = source.width
    var cropH = source.height
    if (srcRatio > targetRatio) {
        cropW = (source.height * targetRatio).roundToInt().coerceIn(1, source.width)
    } else {
        cropH = (source.width / targetRatio).roundToInt().coerceIn(1, source.height)
    }
    val cropX = ((source.width - cropW) / 2).coerceAtLeast(0)
    val cropY = ((source.height - cropH) / 2).coerceAtLeast(0)
    return Bitmap.createBitmap(source, cropX, cropY, cropW, cropH)
}

private fun buildAndroidPipPath(
    shape: PipShapeType,
    width: Float,
    height: Float,
    cornerRadiusPx: Float
): AndroidPath {
    return AndroidPath().apply {
        when (shape) {
            PipShapeType.ROUNDED_RECT -> {
                addRoundRect(RectF(0f, 0f, width, height), cornerRadiusPx, cornerRadiusPx, AndroidPath.Direction.CW)
            }
            PipShapeType.CIRCLE -> {
                addOval(RectF(0f, 0f, width, height), AndroidPath.Direction.CW)
            }
            PipShapeType.HEART -> {
                moveTo(width * 0.50f, height * 0.22f)
                cubicTo(width * 0.65f, 0f, width, height * 0.04f, width, height * 0.38f)
                cubicTo(width, height * 0.68f, width * 0.68f, height * 0.86f, width * 0.50f, height * 0.98f)
                cubicTo(width * 0.32f, height * 0.86f, 0f, height * 0.68f, 0f, height * 0.38f)
                cubicTo(0f, height * 0.04f, width * 0.35f, 0f, width * 0.50f, height * 0.22f)
                close()
            }
        }
    }
}

private fun composeDualBitmap(
    backBmp: Bitmap,
    frontBmp: Bitmap,
    spec: PipPlacementSpec
): Bitmap {
    val croppedBack = centerCropToRatio(backBmp, spec.targetAspectRatio)
    val outW = croppedBack.width
    val outH = croppedBack.height

    val result = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    canvas.drawBitmap(croppedBack, 0f, 0f, null)
    if (croppedBack !== backBmp) {
        croppedBack.recycle()
    }

    val pipW = (outW * spec.pipWidthFraction).roundToInt().coerceAtLeast(16)
    val pipH = (outH * spec.pipHeightFraction).roundToInt().coerceAtLeast(16)
    val pipLeft = outW * spec.pipLeftFraction
    val pipTop = outH * spec.pipTopFraction

    val croppedFront = centerCropToRatio(frontBmp, pipW.toFloat() / pipH.toFloat())
    val scaledFront = Bitmap.createScaledBitmap(croppedFront, pipW, pipH, true)
    if (croppedFront !== frontBmp && croppedFront !== scaledFront) {
        croppedFront.recycle()
    }

    val cornerPx = pipW * spec.cornerRadiusFractionOfPipW
    val pipPath = buildAndroidPipPath(spec.shape, pipW.toFloat(), pipH.toFloat(), cornerPx)

    canvas.save()
    canvas.translate(pipLeft, pipTop)
    canvas.clipPath(pipPath)
    canvas.drawBitmap(scaledFront, 0f, 0f, null)
    canvas.restore()

    if (scaledFront !== frontBmp) {
        scaledFront.recycle()
    }

    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = AndroidColor.argb(225, 255, 255, 255)
        strokeWidth = (outW * 0.0045f).coerceAtLeast(3f)
    }
    canvas.save()
    canvas.translate(pipLeft, pipTop)
    canvas.drawPath(pipPath, borderPaint)
    canvas.restore()

    return result
}

private fun createSyntheticSampleBitmap(isFront: Boolean, isPortrait: Boolean): Bitmap {
    val w = if (isPortrait) 1080 else 1920
    val h = if (isPortrait) 1920 else 1080
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.shader = LinearGradient(
        0f,
        0f,
        0f,
        h.toFloat(),
        if (!isFront) {
            intArrayOf(AndroidColor.rgb(29, 53, 87), AndroidColor.rgb(69, 123, 157), AndroidColor.rgb(168, 218, 220))
        } else {
            intArrayOf(AndroidColor.rgb(59, 130, 246), AndroidColor.rgb(109, 40, 217), AndroidColor.rgb(30, 27, 75))
        },
        null,
        Shader.TileMode.CLAMP
    )
    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
    return bmp
}

private fun saveBitmapToGallery(context: Context, bmp: Bitmap): Uri? {
    val fileName = "DualCam_${System.currentTimeMillis()}.jpg"
    return runCatching {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/DualCam")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            val ok = resolver.openOutputStream(uri)?.use { stream ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 96, stream)
            } ?: false
            if (!ok) {
                resolver.delete(uri, null, null)
                return null
            }
            val doneValues = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            resolver.update(uri, doneValues, null, null)
            uri
        } else {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            val ok = resolver.openOutputStream(uri)?.use { stream ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 96, stream)
            } ?: false
            if (!ok) {
                resolver.delete(uri, null, null)
                return null
            }
            uri
        }
    }.getOrNull()
}
