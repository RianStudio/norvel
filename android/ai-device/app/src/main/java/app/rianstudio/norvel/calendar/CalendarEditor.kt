package app.rianstudio.norvel.calendar

import android.app.Activity
import android.content.Intent
import android.provider.CalendarContract
import app.rianstudio.norvel.editors.SignedEditor
import app.rianstudio.norvel.editors.editorsFor
import app.rianstudio.norvel.editors.openApprovedEditor
import app.rianstudio.norvel.storage.REVIEW_EVENT_DURATION
import app.rianstudio.norvel.storage.REVIEW_EVENT_TITLE

private fun calendarInsert() = Intent(Intent.ACTION_INSERT)
    .setDataAndType(CalendarContract.Events.CONTENT_URI, "vnd.android.cursor.dir/event")

internal fun Activity.calendarEditors() = editorsFor(calendarInsert())

internal fun Activity.openApprovedCalendar(editor: SignedEditor, start: Long) = openApprovedEditor(editor, calendarInsert()) {
    putExtra(CalendarContract.Events.TITLE, REVIEW_EVENT_TITLE)
    putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
    putExtra(CalendarContract.EXTRA_EVENT_END_TIME, Math.addExact(start, REVIEW_EVENT_DURATION))
}
