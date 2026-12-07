package app.rianstudio.norvel.editors

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Base64
import java.security.MessageDigest

internal data class SignedEditor(val component: ComponentName, val label: String, val signer: String)

@Suppress("DEPRECATION")
internal fun Activity.editorsFor(route: Intent): List<SignedEditor> {
    val pm = packageManager
    return pm.queryIntentActivities(route, PackageManager.MATCH_DEFAULT_ONLY).mapNotNull { match ->
        val info = match.activityInfo
        // The resolver applies runtime component overrides. ActivityInfo.enabled is the manifest default.
        if (!info.exported || info.packageName == packageName ||
            (info.permission != null && checkSelfPermission(info.permission) != PackageManager.PERMISSION_GRANTED))
            return@mapNotNull null
        try {
            val pkg = pm.getPackageInfo(info.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val certificates = pkg.signingInfo?.apkContentsSigners ?: return@mapNotNull null
            if (certificates.isEmpty()) return@mapNotNull null
            val digest = MessageDigest.getInstance("SHA-256")
            val signer = certificates.map { Base64.encodeToString(digest.digest(it.toByteArray()), Base64.NO_WRAP) }
                .sorted().joinToString(",")
            SignedEditor(ComponentName(info.packageName, info.name), info.loadLabel(pm).toString(), signer)
        } catch (_: PackageManager.NameNotFoundException) { null }
    }.distinctBy { it.component }.sortedBy { it.component.flattenToString() }
}

internal fun Activity.openApprovedEditor(editor: SignedEditor, route: Intent, fill: Intent.() -> Unit): Boolean {
    if (isFinishing || isDestroyed || editor !in editorsFor(route)) return false
    return try {
        startActivity(route.setComponent(editor.component).apply(fill))
        true
    } catch (_: ActivityNotFoundException) { false }
      catch (_: SecurityException) { false }
}
