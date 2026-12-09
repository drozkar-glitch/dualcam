package cz.mares.dualcam

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview

@Preview(
    name = "DualCam Light",
    widthDp = 412,
    heightDp = 915,
    showBackground = true
)
@Composable
fun DualCamLightPreview() {
    App(previewMode = true, forceDarkTheme = false)
}

@Preview(
    name = "DualCam Dark",
    widthDp = 412,
    heightDp = 915,
    showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Composable
fun DualCamDarkPreview() {
    App(previewMode = true, forceDarkTheme = true)
}
