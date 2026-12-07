package app.rianstudio.norvel.mail

import android.app.Activity
import android.content.Intent
import android.net.Uri
import app.rianstudio.norvel.editors.SignedEditor
import app.rianstudio.norvel.editors.editorsFor
import app.rianstudio.norvel.editors.openApprovedEditor
import app.rianstudio.norvel.storage.MAIL_SUBJECT
import app.rianstudio.norvel.storage.validMailBody
import app.rianstudio.norvel.storage.validMailRecipient

private fun mailRoute() = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))

internal fun Activity.mailEditors() = editorsFor(mailRoute())

internal fun Activity.openApprovedMail(editor: SignedEditor, address: String, body: String): Boolean {
    if (!validMailRecipient(address) || !validMailBody(body)) return false
    return openApprovedEditor(editor, mailRoute()) {
        putExtra(Intent.EXTRA_EMAIL, arrayOf(address))
        putExtra(Intent.EXTRA_SUBJECT, MAIL_SUBJECT)
        putExtra(Intent.EXTRA_TEXT, body)
    }
}
