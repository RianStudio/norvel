package app.rianstudio.norvel.ui

import android.content.res.Configuration.UI_MODE_NIGHT_NO
import android.content.res.Configuration.UI_MODE_NIGHT_YES
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.tooling.preview.Preview
import com.rianstudio.designsystem.theme.ContrastLevel
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianTheme
import app.rianstudio.norvel.storage.DeviceIdentity
import app.rianstudio.norvel.storage.DeviceSnapshot
import app.rianstudio.norvel.storage.Memory
import app.rianstudio.norvel.storage.StoreIssue

@Preview(name = "Light phone", widthDp = 393, heightDp = 852, uiMode = UI_MODE_NIGHT_NO)
@Preview(name = "Dark phone", widthDp = 393, heightDp = 852, uiMode = UI_MODE_NIGHT_YES)
@Preview(name = "200% font", widthDp = 393, heightDp = 852, fontScale = 2f, uiMode = UI_MODE_NIGHT_NO)
@Preview(name = "Tablet", widthDp = 1024, heightDp = 800, uiMode = UI_MODE_NIGHT_NO)
@Composable
private fun ReadyPreview() {
    val deviceId = "77d6a18e-4722-4fd9-8795-229158d217bf"
    val snapshot = DeviceSnapshot(
        identity = DeviceIdentity(deviceId, "", "Norvel", 0),
        latest = Memory("b6d37add-fee6-4fe1-b026-c99eddb95ed3", "I prefer black coffee without sugar.", "device", deviceId, 0, 0, 1),
    )
    PreviewContent(Screen.Ready(snapshot), draft = "Friday evening walk.")
}

@Preview(name = "Setup", widthDp = 393, heightDp = 852, uiMode = UI_MODE_NIGHT_NO)
@Composable
private fun SetupPreview() = PreviewContent(Screen.Setup)

@Preview(name = "High contrast dark", widthDp = 393, heightDp = 852, uiMode = UI_MODE_NIGHT_YES)
@Composable
private fun HighContrastSetupPreview() = PreviewContent(Screen.Setup, contrast = ContrastLevel.High)

@Preview(name = "Storage error", widthDp = 393, heightDp = 852, uiMode = UI_MODE_NIGHT_YES)
@Composable
private fun StorageErrorPreview() = PreviewContent(Screen.Error(StoreIssue.STORAGE_UNAVAILABLE))

@Composable
private fun PreviewContent(screen: Screen, draft: String = "", contrast: ContrastLevel = ContrastLevel.Standard) {
    RianTheme(product = Product.Norvel, contrast = contrast) {
        DeviceScreen(
            screen, remember { TextFieldState(draft) },
            initialize = {}, retry = {}, save = {}, manageMemories = {}, openBackup = {},
        )
    }
}
