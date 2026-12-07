package app.rianstudio.norvel.ui

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import app.rianstudio.norvel.storage.EditorPreviewTime

@Composable
internal fun EditorApprovalButton(
    previewAt: EditorPreviewTime, enabled: Boolean, label: String, reselect: () -> Unit, approve: () -> Unit,
) {
    var expired by remember(previewAt) { mutableStateOf(previewAt.remaining() == null) }
    LaunchedEffect(previewAt) {
        while (!expired) {
            val remaining = previewAt.remaining()
            if (remaining != null) {
                delay(minOf(60_000L, remaining + 1))
            } else expired = true
        }
    }
    Button(enabled = enabled, onClick = {
        if (expired || previewAt.remaining() == null) reselect() else approve()
    }) { Text(if (expired) "Preview expired; check again" else label) }
}
