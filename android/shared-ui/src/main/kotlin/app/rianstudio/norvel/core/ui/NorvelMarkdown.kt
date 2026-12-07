package app.rianstudio.norvel.core.ui

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.rememberMarkdownState
import com.rianstudio.designsystem.theme.RianType

private val NoOpUriHandler = object : UriHandler {
    // Untrusted model output links must never silently launch external handlers or intents.
    override fun openUri(uri: String) = Unit
}

@Composable
internal fun NorvelMarkdown(
    content: String,
    modifier: Modifier = Modifier,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    val state = rememberMarkdownState(
        content = content,
        lookupLinks = true,
        retainState = true,
        immediate = true,
    )
    CompositionLocalProvider(LocalUriHandler provides NoOpUriHandler) {
        SelectionContainer {
            Markdown(
                markdownState = state,
                colors = markdownColor(
                    text = textColor,
                    codeBackground = MaterialTheme.colorScheme.surfaceContainerHigh,
                    inlineCodeBackground = MaterialTheme.colorScheme.surfaceContainerHigh,
                    dividerColor = MaterialTheme.colorScheme.outlineVariant,
                    tableBackground = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
                typography = markdownTypography(
                    code = RianType.mono,
                    inlineCode = RianType.mono,
                ),
                modifier = modifier,
                loading = { loadModifier ->
                    Text(content, modifier = loadModifier, color = textColor)
                },
                error = { errModifier ->
                    Text(content, modifier = errModifier, color = textColor)
                },
            )
        }
    }
}
