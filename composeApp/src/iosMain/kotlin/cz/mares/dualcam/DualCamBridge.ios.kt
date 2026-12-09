@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package cz.mares.dualcam

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.AVFoundation.*
import platform.CoreGraphics.*
import platform.Foundation.*
import platform.Photos.*
import platform.QuartzCore.CAShapeLayer
import platform.QuartzCore.CATransaction
import platform.UIKit.*
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_get_main_queue
import kotlin.coroutines.resume

private class PhotoCaptureDelegate(
    private val onFinished: (UIImage?, PhotoCaptureDelegate) -> Unit
) : NSObject(), AVCapturePhotoCaptureDelegateProtocol {
    override fun captureOutput(
        output: AVCapturePhotoOutput,
        didFinishProcessingPhoto: AVCapturePhoto,
        error: NSError?
    ) {
        if (error != null) {
            onFinished(null, this)
            return
        }
        val data = didFinishProcessingPhoto.fileDataRepresentation()
        val image = if (data != null) UIImage.imageWithData(data) else null
        onFinished(image, this)
    }
}

private class CameraPreviewHostView : UIView(frame = CGRectZero.readValue()) {
    val previewLayer = AVCaptureVideoPreviewLayer().apply {
        videoGravity = AVLayerVideoGravityResizeAspectFill
    }
    private val shapeMaskLayer = CAShapeLayer()
    var maskShape: PipShapeType? = null
        set(value) {
            field = value
            updateLayers()
        }

    init {
        userInteractionEnabled = false
        clipsToBounds = true
        layer.addSublayer(previewLayer)
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        updateLayers()
    }

    fun updateLayers() {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        previewLayer.frame = bounds
        val currentMask = maskShape
        if (currentMask == null) {
            layer.mask = null
        } else {
            val (w, h) = bounds.useContents { size.width to size.height }
            if (w > 1.0 && h > 1.0) {
                val bezier = buildIosPipBezierPath(
                    shape = currentMask,
                    x = 0.0,
                    y = 0.0,
                    w = w,
                    h = h,
                    cornerR = w * (currentMask.cornerRadiusDp.toDouble() / currentMask.baseWidthDp.toDouble())
                )
                shapeMaskLayer.frame = bounds
                shapeMaskLayer.path = bezier.CGPath
                layer.mask = shapeMaskLayer
            }
        }
        CATransaction.commit()
    }
}

private class IosDualCamController : DualCamController {
    private val hasHardwareCamera: Boolean =
        AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo) != null

    override var hasPermission by mutableStateOf(checkInitialPermission())
    override var permissionRequestedOnce by mutableStateOf(false)
    override var runMode by mutableStateOf(
        if (!hasHardwareCamera) CameraRunMode.SIMULATED_PREVIEW else CameraRunMode.INITIALIZING
    )
    override var currentZoomRatio by mutableStateOf(1f)
    override var maxSupportedZoom by mutableStateOf(5f)
    override var hasCapturedPhoto by mutableStateOf(false)
    override var isInAppPreviewOpen by mutableStateOf(false)

    var lastCapturedImage by mutableStateOf<UIImage?>(null)
        private set

    val backHostView = CameraPreviewHostView()
    val frontHostView = CameraPreviewHostView()

    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var captureSession: AVCaptureSession? = null
    private var backDevice: AVCaptureDevice? = null
    private var backPhotoOutput: AVCapturePhotoOutput? = null
    private var frontPhotoOutput: AVCapturePhotoOutput? = null
    private val activeDelegates = mutableSetOf<PhotoCaptureDelegate>()
    private var desiredZoom: Float = 1f
    private var focusSequence: Int = 0
    private var sessionConfigured = false

    private fun checkInitialPermission(): Boolean {
        if (!hasHardwareCamera) return true
        val status = AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)
        return status == AVAuthorizationStatusAuthorized
    }

    fun refreshPermission() {
        if (!hasHardwareCamera) {
            hasPermission = true
            runMode = CameraRunMode.SIMULATED_PREVIEW
            return
        }
        val status = AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)
        hasPermission = status == AVAuthorizationStatusAuthorized
        if (hasPermission) {
            ensureSessionStarted()
        }
    }

    override fun requestPermission() {
        if (!hasHardwareCamera) {
            hasPermission = true
            runMode = CameraRunMode.SIMULATED_PREVIEW
            return
        }
        permissionRequestedOnce = true
        val status = AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)
        when (status) {
            AVAuthorizationStatusAuthorized -> {
                hasPermission = true
                ensureSessionStarted()
            }
            AVAuthorizationStatusNotDetermined -> {
                AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { granted ->
                    dispatch_async(dispatch_get_main_queue()) {
                        hasPermission = granted
                        if (granted) {
                            ensureSessionStarted()
                        }
                    }
                }
            }
            else -> {
                hasPermission = false
            }
        }
    }

    override fun openSystemSettings() {
        val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return
        UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any>(), null)
    }

    override fun setZoom(ratio: Float) {
        desiredZoom = ratio
        applyZoomToBackDevice()
    }

    override fun focusAt(normX: Float, normY: Float) {
        val dev = backDevice ?: return
        val clampedX = normX.coerceIn(0f, 1f).toDouble()
        val clampedY = normY.coerceIn(0f, 1f).toDouble()

        val (layerW, layerH) = backHostView.bounds.useContents { size.width to size.height }
        val devicePoint = if (layerW > 1.0 && layerH > 1.0) {
            val viewPt = CGPointMake(clampedX * layerW, clampedY * layerH)
            backHostView.previewLayer.captureDevicePointOfInterestForPoint(viewPt)
        } else {
            CGPointMake(clampedX, clampedY)
        }

        if (dev.lockForConfiguration(null)) {
            if (dev.focusPointOfInterestSupported) {
                dev.focusPointOfInterest = devicePoint
            }
            if (dev.isFocusModeSupported(AVCaptureFocusModeAutoFocus)) {
                dev.focusMode = AVCaptureFocusModeAutoFocus
            } else if (dev.isFocusModeSupported(AVCaptureFocusModeContinuousAutoFocus)) {
                dev.focusMode = AVCaptureFocusModeContinuousAutoFocus
            }

            if (dev.exposurePointOfInterestSupported) {
                dev.exposurePointOfInterest = devicePoint
            }
            if (dev.isExposureModeSupported(AVCaptureExposureModeContinuousAutoExposure)) {
                dev.exposureMode = AVCaptureExposureModeContinuousAutoExposure
            } else if (dev.isExposureModeSupported(AVCaptureExposureModeAutoExpose)) {
                dev.exposureMode = AVCaptureExposureModeAutoExpose
            }
            dev.subjectAreaChangeMonitoringEnabled = true
            dev.unlockForConfiguration()
        }

        val currentSeq = ++focusSequence
        mainScope.launch {
            delay(3000)
            if (currentSeq == focusSequence) {
                enableContinuousAutoFocus(dev)
            }
        }
    }

    private fun enableContinuousAutoFocus(dev: AVCaptureDevice) {
        if (dev.lockForConfiguration(null)) {
            val centerPt = CGPointMake(0.5, 0.5)
            if (dev.focusPointOfInterestSupported) {
                dev.focusPointOfInterest = centerPt
            }
            if (dev.isFocusModeSupported(AVCaptureFocusModeContinuousAutoFocus)) {
                dev.focusMode = AVCaptureFocusModeContinuousAutoFocus
            }
            if (dev.exposurePointOfInterestSupported) {
                dev.exposurePointOfInterest = centerPt
            }
            if (dev.isExposureModeSupported(AVCaptureExposureModeContinuousAutoExposure)) {
                dev.exposureMode = AVCaptureExposureModeContinuousAutoExposure
            }
            dev.unlockForConfiguration()
        }
    }

    override fun openGallery(): String? {
        return if (lastCapturedImage != null) {
            isInAppPreviewOpen = true
            null
        } else {
            "Vyfoť první snímek pro rychlý náhled"
        }
    }

    override fun closeInAppPreview() {
        isInAppPreviewOpen = false
    }

    override fun shareLastPhoto() {
        val img = lastCapturedImage ?: return
        val topVc = findTopViewController() ?: return
        val activityVc = UIActivityViewController(
            activityItems = listOf(img),
            applicationActivities = null
        )
        activityVc.popoverPresentationController?.let { popover ->
            popover.sourceView = topVc.view
            val vw = topVc.view.bounds.useContents { size.width }
            popover.sourceRect = CGRectMake((vw - 60.0).coerceAtLeast(16.0), 40.0, 1.0, 1.0)
        }
        topVc.presentViewController(activityVc, animated = true, completion = null)
    }

    private fun applyZoomToBackDevice() {
        val dev = backDevice ?: return
        if (dev.lockForConfiguration(null)) {
            val maxAllowed = minOf(dev.activeFormat.videoMaxZoomFactor, 10.0).coerceAtLeast(1.0)
            maxSupportedZoom = maxAllowed.toFloat()
            val clamped = desiredZoom.toDouble().coerceIn(1.0, maxAllowed)
            dev.videoZoomFactor = clamped
            currentZoomRatio = clamped.toFloat()
            dev.unlockForConfiguration()
        }
    }

    fun ensureSessionStarted() {
        if (!hasHardwareCamera) {
            runMode = CameraRunMode.SIMULATED_PREVIEW
            return
        }
        if (sessionConfigured) {
            val existing = captureSession
            if (existing != null && !existing.running) {
                dispatch_async(dispatch_get_global_queue(0L, 0uL)) {
                    existing.startRunning()
                }
            }
            return
        }
        sessionConfigured = true

        if (AVCaptureMultiCamSession.multiCamSupported && configureMultiCamSession()) {
            return
        }
        if (configureSingleBackSession()) {
            return
        }
        runMode = CameraRunMode.SIMULATED_PREVIEW
    }

    private fun findVideoPort(input: AVCaptureDeviceInput): AVCaptureInputPort? {
        val portsList = input.ports
        for (item in portsList) {
            val port = item as? AVCaptureInputPort
            if (port?.mediaType == AVMediaTypeVideo) {
                return port
            }
        }
        return null
    }

    private fun configureMultiCamSession(): Boolean {
        val backDev = AVCaptureDevice.defaultDeviceWithDeviceType(
            AVCaptureDeviceTypeBuiltInWideAngleCamera,
            AVMediaTypeVideo,
            AVCaptureDevicePositionBack
        ) ?: return false

        val frontDev = AVCaptureDevice.defaultDeviceWithDeviceType(
            AVCaptureDeviceTypeBuiltInWideAngleCamera,
            AVMediaTypeVideo,
            AVCaptureDevicePositionFront
        ) ?: return false

        val backIn = AVCaptureDeviceInput.deviceInputWithDevice(backDev, null) ?: return false
        val frontIn = AVCaptureDeviceInput.deviceInputWithDevice(frontDev, null) ?: return false

        val multiSession = AVCaptureMultiCamSession()
        multiSession.beginConfiguration()

        if (!multiSession.canAddInput(backIn) || !multiSession.canAddInput(frontIn)) {
            multiSession.commitConfiguration()
            return false
        }
        multiSession.addInputWithNoConnections(backIn)
        multiSession.addInputWithNoConnections(frontIn)

        val backPort = findVideoPort(backIn)
        val frontPort = findVideoPort(frontIn)
        if (backPort == null || frontPort == null) {
            multiSession.commitConfiguration()
            return false
        }

        val bOut = AVCapturePhotoOutput()
        val fOut = AVCapturePhotoOutput()
        if (!multiSession.canAddOutput(bOut) || !multiSession.canAddOutput(fOut)) {
            multiSession.commitConfiguration()
            return false
        }
        multiSession.addOutputWithNoConnections(bOut)
        multiSession.addOutputWithNoConnections(fOut)

        val bPhotoConn = AVCaptureConnection.connectionWithInputPorts(listOf(backPort), bOut)
        val fPhotoConn = AVCaptureConnection.connectionWithInputPorts(listOf(frontPort), fOut)
        if (!multiSession.canAddConnection(bPhotoConn) || !multiSession.canAddConnection(fPhotoConn)) {
            multiSession.commitConfiguration()
            return false
        }
        multiSession.addConnection(bPhotoConn)
        multiSession.addConnection(fPhotoConn)

        backHostView.previewLayer.setSessionWithNoConnection(multiSession)
        frontHostView.previewLayer.setSessionWithNoConnection(multiSession)

        val bPrevConn = AVCaptureConnection.connectionWithInputPort(backPort, backHostView.previewLayer)
        val fPrevConn = AVCaptureConnection.connectionWithInputPort(frontPort, frontHostView.previewLayer)
        if (fPrevConn.supportsVideoMirroring) {
            fPrevConn.automaticallyAdjustsVideoMirroring = false
            fPrevConn.videoMirrored = true
        }
        if (multiSession.canAddConnection(bPrevConn)) multiSession.addConnection(bPrevConn)
        if (multiSession.canAddConnection(fPrevConn)) multiSession.addConnection(fPrevConn)

        multiSession.commitConfiguration()

        captureSession = multiSession
        backDevice = backDev
        backPhotoOutput = bOut
        frontPhotoOutput = fOut
        runMode = CameraRunMode.CONCURRENT_DUAL
        enableContinuousAutoFocus(backDev)
        applyZoomToBackDevice()

        dispatch_async(dispatch_get_global_queue(0L, 0uL)) {
            multiSession.startRunning()
        }
        return true
    }

    private fun configureSingleBackSession(): Boolean {
        val backDev = AVCaptureDevice.defaultDeviceWithDeviceType(
            AVCaptureDeviceTypeBuiltInWideAngleCamera,
            AVMediaTypeVideo,
            AVCaptureDevicePositionBack
        ) ?: AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo) ?: return false

        val backIn = AVCaptureDeviceInput.deviceInputWithDevice(backDev, null) ?: return false
        val bOut = AVCapturePhotoOutput()

        val single = AVCaptureSession()
        single.beginConfiguration()
        single.sessionPreset = AVCaptureSessionPresetPhoto
        if (!single.canAddInput(backIn) || !single.canAddOutput(bOut)) {
            single.commitConfiguration()
            return false
        }
        single.addInput(backIn)
        single.addOutput(bOut)
        single.commitConfiguration()

        backHostView.previewLayer.session = single
        captureSession = single
        backDevice = backDev
        backPhotoOutput = bOut
        frontPhotoOutput = null
        runMode = CameraRunMode.SEQUENTIAL_FALLBACK
        enableContinuousAutoFocus(backDev)
        applyZoomToBackDevice()

        dispatch_async(dispatch_get_global_queue(0L, 0uL)) {
            single.startRunning()
        }
        return true
    }

    fun releaseResources() {
        mainScope.cancel()
        val s = captureSession ?: return
        if (s.running) {
            dispatch_async(dispatch_get_global_queue(0L, 0uL)) {
                s.stopRunning()
            }
        }
    }

    private suspend fun captureFromOutput(output: AVCapturePhotoOutput): UIImage? =
        suspendCancellableCoroutine { cont ->
            dispatch_async(dispatch_get_main_queue()) {
                val delegate = PhotoCaptureDelegate { img, self ->
                    activeDelegates.remove(self)
                    if (cont.isActive) {
                        cont.resume(img)
                    }
                }
                activeDelegates.add(delegate)
                val settings = AVCapturePhotoSettings.photoSettings()
                output.capturePhotoWithSettings(settings, delegate)
            }
        }

    private suspend fun recordCapturedIosPhoto(image: UIImage) {
        withContext(Dispatchers.Main) {
            lastCapturedImage = image
            hasCapturedPhoto = true
        }
    }

    override suspend fun capturePhoto(spec: PipPlacementSpec): CaptureOutcome {
        return when (runMode) {
            CameraRunMode.CONCURRENT_DUAL -> {
                val bOut = backPhotoOutput ?: return CaptureOutcome(false, "Zadní kamera není připravená")
                val fOut = frontPhotoOutput ?: return CaptureOutcome(false, "Přední kamera není připravená")
                val backImg = captureFromOutput(bOut)
                val frontImg = captureFromOutput(fOut)
                if (backImg == null || frontImg == null) {
                    return CaptureOutcome(false, "Pořízení snímku selhalo")
                }
                val composed = withContext(Dispatchers.Main) {
                    composeIosDualImage(backImg, frontImg, spec)
                } ?: return CaptureOutcome(false, "Složení snímku selhalo")

                recordCapturedIosPhoto(composed)
                val saved = saveUiImageToPhotos(composed)
                if (saved) CaptureOutcome(true, "Uloženo do fotogalerie")
                else CaptureOutcome(false, "Povol ukládání fotek v nastavení")
            }

            CameraRunMode.SEQUENTIAL_FALLBACK -> {
                val bOut = backPhotoOutput ?: return CaptureOutcome(false, "Kamera není připravená")
                val backImg = captureFromOutput(bOut) ?: return CaptureOutcome(false, "Pořízení zadní fotky selhalo")
                val snappedFront = captureTemporaryFrontPhoto()
                val composed = withContext(Dispatchers.Main) {
                    val validFront = snappedFront ?: createSyntheticIosImage(
                        isFront = true,
                        isPortrait = spec.isPortrait
                    )
                    if (validFront != null) {
                        composeIosDualImage(backImg, validFront, spec)
                    } else {
                        null
                    }
                } ?: return CaptureOutcome(false, "Složení snímku selhalo")

                recordCapturedIosPhoto(composed)
                val saved = saveUiImageToPhotos(composed)
                if (saved) CaptureOutcome(true, "Uloženo do fotogalerie")
                else CaptureOutcome(false, "Povol ukládání fotek v nastavení")
            }

            CameraRunMode.SIMULATED_PREVIEW -> {
                val composed = withContext(Dispatchers.Main) {
                    val backImg = createSyntheticIosImage(isFront = false, isPortrait = spec.isPortrait)
                    val frontImg = createSyntheticIosImage(isFront = true, isPortrait = spec.isPortrait)
                    if (backImg != null && frontImg != null) {
                        composeIosDualImage(backImg, frontImg, spec)
                    } else {
                        null
                    }
                } ?: return CaptureOutcome(false, "Složení ukázky selhalo")

                recordCapturedIosPhoto(composed)
                val saved = saveUiImageToPhotos(composed)
                if (saved) CaptureOutcome(true, "Ukázkový snímek uložen")
                else CaptureOutcome(true, "Ukázkový snímek vytvořen")
            }

            else -> CaptureOutcome(false, "Kamera se ještě připravuje")
        }
    }

    private suspend fun captureTemporaryFrontPhoto(): UIImage? {
        val single = captureSession ?: return null
        val frontDev = AVCaptureDevice.defaultDeviceWithDeviceType(
            AVCaptureDeviceTypeBuiltInWideAngleCamera,
            AVMediaTypeVideo,
            AVCaptureDevicePositionFront
        ) ?: return null
        val frontIn = AVCaptureDeviceInput.deviceInputWithDevice(frontDev, null) ?: return null
        val bOut = backPhotoOutput ?: return null

        val previousInputs = single.inputs.mapNotNull { it as? AVCaptureInput }
        single.beginConfiguration()
        previousInputs.forEach { single.removeInput(it) }
        val switched = if (single.canAddInput(frontIn)) {
            single.addInput(frontIn)
            true
        } else {
            previousInputs.forEach { if (single.canAddInput(it)) single.addInput(it) }
            false
        }
        single.commitConfiguration()

        if (!switched) return null
        delay(280)
        val captured = captureFromOutput(bOut)

        single.beginConfiguration()
        single.removeInput(frontIn)
        previousInputs.forEach { if (single.canAddInput(it)) single.addInput(it) }
        single.commitConfiguration()
        backDevice?.let { enableContinuousAutoFocus(it) }
        applyZoomToBackDevice()
        return captured
    }
}

@Composable
actual fun rememberDualCamController(isPortrait: Boolean): DualCamController {
    val controller = remember { IosDualCamController() }

    LaunchedEffect(Unit) {
        if (!controller.hasPermission) {
            controller.requestPermission()
        } else {
            controller.ensureSessionStarted()
        }
    }

    DisposableEffect(Unit) {
        val center = NSNotificationCenter.defaultCenter
        val observer = center.addObserverForName(
            name = UIApplicationWillEnterForegroundNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue
        ) { _ ->
            controller.refreshPermission()
        }
        onDispose {
            center.removeObserver(observer)
            controller.releaseResources()
        }
    }

    return controller
}

@Composable
actual fun DualCamBackPreview(
    controller: DualCamController,
    modifier: Modifier
) {
    val iosCtrl = controller as? IosDualCamController
    if (iosCtrl == null || iosCtrl.runMode == CameraRunMode.SIMULATED_PREVIEW) {
        SimulatedCameraBackdrop(isFront = false, modifier = modifier)
    } else {
        UIKitView(
            factory = { iosCtrl.backHostView },
            modifier = modifier,
            update = { view -> view.updateLayers() }
        )
    }
}

@Composable
actual fun DualCamFrontPreview(
    controller: DualCamController,
    shape: PipShapeType,
    modifier: Modifier
) {
    val iosCtrl = controller as? IosDualCamController
    if (iosCtrl != null && iosCtrl.runMode == CameraRunMode.CONCURRENT_DUAL) {
        UIKitView(
            factory = {
                iosCtrl.frontHostView.apply {
                    maskShape = shape
                }
            },
            modifier = modifier,
            update = { view ->
                view.maskShape = shape
                view.updateLayers()
            }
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
    val iosCtrl = controller as? IosDualCamController
    val img = iosCtrl?.lastCapturedImage
    UIKitView(
        factory = {
            UIImageView(frame = CGRectZero.readValue()).apply {
                contentMode = UIViewContentMode.UIViewContentModeScaleAspectFit
                clipsToBounds = true
                backgroundColor = UIColor.clearColor
                image = img
            }
        },
        modifier = modifier,
        update = { view ->
            view.image = img
        }
    )
}

private fun findTopViewController(): UIViewController? {
    val scenes = UIApplication.sharedApplication.connectedScenes
    var root: UIViewController? = null
    for (scene in scenes) {
        val windowScene = scene as? UIWindowScene ?: continue
        for (w in windowScene.windows) {
            val win = w as? UIWindow ?: continue
            if (win.keyWindow && win.rootViewController != null) {
                root = win.rootViewController
                break
            }
        }
        if (root != null) break
        val fallbackWin = windowScene.windows.firstOrNull() as? UIWindow
        if (fallbackWin?.rootViewController != null) {
            root = fallbackWin.rootViewController
            break
        }
    }
    var top = root
    while (top?.presentedViewController != null) {
        top = top.presentedViewController
    }
    return top
}

private fun buildIosPipBezierPath(
    shape: PipShapeType,
    x: Double,
    y: Double,
    w: Double,
    h: Double,
    cornerR: Double
): UIBezierPath {
    val rect = CGRectMake(x, y, w, h)
    return when (shape) {
        PipShapeType.ROUNDED_RECT -> UIBezierPath.bezierPathWithRoundedRect(rect, cornerR)
        PipShapeType.CIRCLE -> UIBezierPath.bezierPathWithOvalInRect(rect)
        PipShapeType.HEART -> UIBezierPath().apply {
            moveToPoint(CGPointMake(x + w * 0.50, y + h * 0.22))
            addCurveToPoint(
                CGPointMake(x + w, y + h * 0.38),
                CGPointMake(x + w * 0.65, y),
                CGPointMake(x + w, y + h * 0.04)
            )
            addCurveToPoint(
                CGPointMake(x + w * 0.50, y + h * 0.98),
                CGPointMake(x + w, y + h * 0.68),
                CGPointMake(x + w * 0.68, y + h * 0.86)
            )
            addCurveToPoint(
                CGPointMake(x, y + h * 0.38),
                CGPointMake(x + w * 0.32, y + h * 0.86),
                CGPointMake(x, y + h * 0.68)
            )
            addCurveToPoint(
                CGPointMake(x + w * 0.50, y + h * 0.22),
                CGPointMake(x, y + h * 0.04),
                CGPointMake(x + w * 0.35, y)
            )
            closePath()
        }
    }
}

private fun drawImageAspectFillInRect(
    ctx: CGContextRef?,
    image: UIImage,
    rectX: Double,
    rectY: Double,
    rectW: Double,
    rectH: Double,
    mirrorHorizontally: Boolean,
    clipPath: UIBezierPath
) {
    val (imgW, imgH) = image.size.useContents { width to height }
    if (imgW <= 0.0 || imgH <= 0.0) return

    CGContextSaveGState(ctx)
    clipPath.addClip()

    if (mirrorHorizontally) {
        CGContextTranslateCTM(ctx, rectX * 2.0 + rectW, 0.0)
        CGContextScaleCTM(ctx, -1.0, 1.0)
    }

    val targetRatio = rectW / rectH.coerceAtLeast(1.0)
    val srcRatio = imgW / imgH
    val drawW: Double
    val drawH: Double
    val drawX: Double
    val drawY: Double

    if (srcRatio > targetRatio) {
        drawH = rectH
        drawW = rectH * srcRatio
        drawX = rectX - (drawW - rectW) / 2.0
        drawY = rectY
    } else {
        drawW = rectW
        drawH = rectW / srcRatio
        drawX = rectX
        drawY = rectY - (drawH - rectH) / 2.0
    }

    image.drawInRect(CGRectMake(drawX, drawY, drawW, drawH))
    CGContextRestoreGState(ctx)
}

private fun composeIosDualImage(
    backImg: UIImage,
    frontImg: UIImage,
    spec: PipPlacementSpec
): UIImage? {
    val (rawW, rawH) = backImg.size.useContents { width to height }
    val baseShort = maxOf(minOf(rawW, rawH), 1080.0)
    val outW: Double
    val outH: Double
    if (spec.isPortrait) {
        outW = baseShort
        outH = baseShort / spec.targetAspectRatio.toDouble()
    } else {
        outH = baseShort
        outW = baseShort * spec.targetAspectRatio.toDouble()
    }

    UIGraphicsBeginImageContextWithOptions(CGSizeMake(outW, outH), true, 1.0)
    val ctx = UIGraphicsGetCurrentContext()

    val fullClip = UIBezierPath.bezierPathWithRect(CGRectMake(0.0, 0.0, outW, outH))
    drawImageAspectFillInRect(
        ctx = ctx,
        image = backImg,
        rectX = 0.0,
        rectY = 0.0,
        rectW = outW,
        rectH = outH,
        mirrorHorizontally = false,
        clipPath = fullClip
    )

    val pipW = (outW * spec.pipWidthFraction.toDouble()).coerceAtLeast(24.0)
    val pipH = (outH * spec.pipHeightFraction.toDouble()).coerceAtLeast(24.0)
    val pipX = outW * spec.pipLeftFraction.toDouble()
    val pipY = outH * spec.pipTopFraction.toDouble()
    val cornerR = pipW * spec.cornerRadiusFractionOfPipW.toDouble()

    val pipClip = buildIosPipBezierPath(spec.shape, pipX, pipY, pipW, pipH, cornerR)
    drawImageAspectFillInRect(
        ctx = ctx,
        image = frontImg,
        rectX = pipX,
        rectY = pipY,
        rectW = pipW,
        rectH = pipH,
        mirrorHorizontally = true,
        clipPath = pipClip
    )

    UIColor.whiteColor.colorWithAlphaComponent(0.88).setStroke()
    pipClip.lineWidth = maxOf(3.0, outW * 0.0045)
    pipClip.stroke()

    val composed = UIGraphicsGetImageFromCurrentImageContext()
    UIGraphicsEndImageContext()
    return composed
}

private fun createSyntheticIosImage(isFront: Boolean, isPortrait: Boolean): UIImage? {
    val w = if (isPortrait) 1080.0 else 1920.0
    val h = if (isPortrait) 1920.0 else 1080.0
    UIGraphicsBeginImageContextWithOptions(CGSizeMake(w, h), true, 1.0)
    if (!isFront) {
        UIColor.colorWithRed(0.11, 0.21, 0.34, 1.0).setFill()
    } else {
        UIColor.colorWithRed(0.32, 0.18, 0.68, 1.0).setFill()
    }
    UIRectFill(CGRectMake(0.0, 0.0, w, h))
    val img = UIGraphicsGetImageFromCurrentImageContext()
    UIGraphicsEndImageContext()
    return img
}

private suspend fun saveUiImageToPhotos(image: UIImage): Boolean =
    suspendCancellableCoroutine { cont ->
        PHPhotoLibrary.requestAuthorizationForAccessLevel(PHAccessLevelAddOnly) { status ->
            if (status == PHAuthorizationStatusAuthorized || status == PHAuthorizationStatusLimited) {
                PHPhotoLibrary.sharedPhotoLibrary().performChanges(
                    {
                        PHAssetChangeRequest.creationRequestForAssetFromImage(image)
                    },
                    { success, _ ->
                        if (cont.isActive) {
                            cont.resume(success)
                        }
                    }
                )
            } else {
                if (cont.isActive) {
                    cont.resume(false)
                }
            }
        }
    }
