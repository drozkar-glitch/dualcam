package cz.mares.dualcam

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

interface DualCamController {
    val hasPermission: Boolean
    val permissionRequestedOnce: Boolean
    val runMode: CameraRunMode
    val currentZoomRatio: Float
    val maxSupportedZoom: Float

    fun requestPermission()
    fun openSystemSettings()
    fun setZoom(ratio: Float)
    suspend fun capturePhoto(spec: PipPlacementSpec): CaptureOutcome
}

@Composable
expect fun rememberDualCamController(isPortrait: Boolean): DualCamController

@Composable
expect fun DualCamBackPreview(
    controller: DualCamController,
    modifier: Modifier = Modifier
)

@Composable
expect fun DualCamFrontPreview(
    controller: DualCamController,
    shape: PipShapeType,
    modifier: Modifier = Modifier
)
