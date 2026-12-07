package app.rianstudio.norvel.core.reminders

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReminderDateTimePicker(initial: Long, onSelect: (Long) -> Unit, onDismiss: () -> Unit) {
    val zone = remember { ZoneId.systemDefault() }
    val seed = remember { Instant.ofEpochMilli(initial).atZone(zone) }
    val date = rememberDatePickerState(initialSelectedDateMillis = seed.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    val time = rememberTimePickerState(initialHour = seed.hour, initialMinute = seed.minute,
        is24Hour = android.text.format.DateFormat.is24HourFormat(LocalContext.current))
    var choosingTime by remember { mutableStateOf(false) }
    var overlaps by remember { mutableStateOf(emptyList<ReminderMoment>()) }
    var error by remember { mutableStateOf("") }
    val secure = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)
    fun select(moment: ReminderMoment) {
        if (moment.at <= System.currentTimeMillis()) {
            error = "请选择将来的复查时间。"
            overlaps = emptyList()
        } else onSelect(moment.at)
    }
    if (!choosingTime) {
        DatePickerDialog(onDismissRequest = onDismiss, properties = secure,
            confirmButton = { TextButton(enabled = date.selectedDateMillis != null, onClick = {
                choosingTime = true
                error = ""
            }) { Text("选择时刻") } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("返回提醒") } }
        ) { DatePicker(state = date) }
    } else if (overlaps.isNotEmpty()) {
        AlertDialog(onDismissRequest = { overlaps = emptyList() }, properties = secure,
            title = { Text("这个时刻在当天出现两次") }, text = {
                Column {
                    Text(zone.id)
                    overlaps.forEach { moment ->
                        TextButton(enabled = moment.at > System.currentTimeMillis(), onClick = { select(moment) }) { Text(reviewTime(moment.at, zone)) }
                    }
                }
            }, confirmButton = { TextButton(onClick = { overlaps = emptyList() }) { Text("重新选择时刻") } })
    } else {
        AlertDialog(onDismissRequest = onDismiss, properties = secure,
            title = { Text("选择复查时刻") }, text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(zone.id)
                    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                    TimePicker(time)
                }
            }, confirmButton = { TextButton(onClick = {
                val day = Instant.ofEpochMilli(checkNotNull(date.selectedDateMillis)).atZone(ZoneOffset.UTC).toLocalDate()
                val moments = reminderMoments(day, LocalTime.of(time.hour, time.minute), zone)
                val now = System.currentTimeMillis()
                when {
                    moments.isEmpty() -> error = "当地时钟会跳过这个时刻，请重新选择。"
                    moments.none { it.at > now } -> error = "请选择将来的复查时间。"
                    moments.size == 1 -> select(moments.single())
                    else -> overlaps = moments
                }
            }) { Text("核对所选时间") } },
            dismissButton = { TextButton(onClick = { choosingTime = false }) { Text("返回日期") } })
    }
}
