package app.rianstudio.norvel.core.reminders

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

@Composable
internal fun reviewDue(at: Long): Boolean {
    var reached by remember(at) { mutableStateOf(at <= System.currentTimeMillis()) }
    LaunchedEffect(at) {
        while (true) {
            val remaining = at - System.currentTimeMillis()
            reached = remaining <= 0
            delay(if (reached) 60_000 else remaining.coerceIn(1, 60_000))
        }
    }
    return reached
}
