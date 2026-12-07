package app.rianstudio.norvel.ui

import android.content.Context
import androidx.compose.runtime.Composable
import app.rianstudio.norvel.storage.DeviceStore

@Suppress("UNUSED_PARAMETER")
internal class DevicePairing(context: Context, store: DeviceStore) {
    @Composable
    fun Controls(deviceId: String) = Unit

    fun stop() = Unit
}
