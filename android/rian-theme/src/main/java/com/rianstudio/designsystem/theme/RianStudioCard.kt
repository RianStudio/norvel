// RianStudio design system · the RianStudio card for About pages (references/brand.md "RianStudio Card").
// The developer credit: lockup, tagline, the other RianStudio apps, a link to the developer page. Brand layer, so it is
// neutral in every app (no theme colour, no signal) and the same on both platforms apart from the native shapes.
// Assets: `rianstudio-logo/assets/lockups/lockup-ink.svg` as a VectorDrawable (tinted onSurface here); each other app's
// icon from `objects.py render`. Copy next to RianTheme.kt.

package com.rianstudio.designsystem.theme

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** Another RianStudio app shown in the card: its name, launcher icon and Google Play page. */
data class RianStudioTool(val name: String, val icon: Painter, val url: String)

/**
 * Put it under the app's icon, name and version on the About page, above the legal rows; once per app.
 * @param tools the other apps, current app excluded; shows at most four, the developer page has the rest.
 * @param moreUrl the Google Play developer page.
 * @param blurb one line naming this app: "PDF is one of a set of small, precise tools from RianStudio."
 */
@Composable
fun RianStudioCard(
    lockup: Painter,
    tools: List<RianStudioTool>,
    moreUrl: String,
    modifier: Modifier = Modifier,
    tagline: String = "Small tools. Exact results.",
    blurb: String? = null,
) {
    val uri = LocalUriHandler.current
    val ratio = lockup.intrinsicSize.let { if (it.height > 0f && it.width > 0f) it.width / it.height else 4.4f }
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MediaShape) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Image(
                lockup, contentDescription = "RianStudio",
                modifier = Modifier.height(22.dp).aspectRatio(ratio),
                colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurface),
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(tagline, style = MaterialTheme.typography.titleLarge)
                if (blurb != null) Text(blurb, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (tools.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    tools.take(4).forEach { tool ->
                        Column(
                            Modifier.clip(MaterialTheme.shapes.medium)
                                .clickable(role = Role.Button, onClickLabel = "Open in Google Play") { uri.openUri(tool.url) }
                                .padding(4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            // Android launcher icons are adaptive icons; the circle is the most common mask.
                            Image(tool.icon, contentDescription = null, modifier = Modifier.size(56.dp).clip(CircleShape))
                            Text(tool.name, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            // A single secondary action is an outlined capsule; grey fill reads as a disabled primary (5.2).
            OutlinedButton(onClick = { uri.openUri(moreUrl) }, modifier = Modifier.heightIn(min = 48.dp), colors = RianDefaults.outlinedButtonColors()) {
                Text("More from RianStudio")
            }
        }
    }
}
