// RianStudio design system · instruments (5.0): the metric readout and the calibrated parts that carry the signal.
// 6.0: the readout and the meter are also what the home hero card is made of.
// 6.1: readouts use the numeral face (RianFontMetric); a meter with a real scale can carry a ruler.
// Copy next to RianTheme.kt. Specs: references/components.md "Readouts and Instrument Parts".

package com.rianstudio.designsystem.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** The one number a screen is about (time, amount, progress): the numeral face at 600, tabular figures, tight tracking. */
val MetricStyle = TextStyle(
    fontFamily = RianFontMetric, fontWeight = FontWeight(600), fontSize = 57.sp, lineHeight = 64.sp,
    letterSpacing = (-0.02).em, fontFeatureSettings = "tnum",
)

/** The same readout inside a home hero card, where it shares the card with a name, a meter and a button. */
val MetricStyleCompact = MetricStyle.copy(fontSize = 44.sp, lineHeight = 48.sp)

/**
 * A readout: the value in the numeral face, the unit or denominator one step smaller and quieter, on the same baseline.
 * @param compact true inside a home hero card (44 sp); false where the number has the screen to itself (57 sp).
 */
@Composable
fun RianMetric(value: String, unit: String? = null, modifier: Modifier = Modifier, compact: Boolean = false) {
    Row(modifier, verticalAlignment = Alignment.Bottom) {
        Text(value, style = if (compact) MetricStyleCompact else MetricStyle, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.alignByBaseline())
        if (unit != null) {
            Text(
                unit, style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.alignByBaseline().padding(start = 4.dp),
            )
        }
    }
}

/**
 * Progress with a known number of parts (files merged, pages signed): lit cells are the signal, the rest are unlit.
 * @param onTint true inside the home hero card (primaryContainer). On the card the lit cells use `signalOnTint`, a tone
 *   generated to read at ≥3:1 against the card colour (the plain signal is 1.04:1 on dark Car Log); the unlit cells are
 *   `onPrimaryContainer` at 18%, so the bar's parts read in both light and dark mode.
 */
@Composable
fun RianSegmentMeter(lit: Int, cells: Int, modifier: Modifier = Modifier, height: Dp = 8.dp, label: String = "$lit of $cells", onTint: Boolean = false) {
    val unlit = if (onTint) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceContainerHighest
    val cell = if (onTint) RianTheme.colors.signalOnTint else RianTheme.colors.signal
    Row(modifier.fillMaxWidth().height(height).semantics { contentDescription = label }, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(cells) { i ->
            Box(
                Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(3.dp))
                    .background(if (i < lit) cell else unlit),
            )
        }
    }
}

/**
 * The same meter for a measured quantity (72% business, 4.2 of 11.8 MB): the last lit cell is filled in proportion, so
 * the bar never rounds the number the readout shows.
 * @param fraction 0..1 of the whole bar.
 */
@Composable
fun RianSegmentMeter(fraction: Float, cells: Int, label: String, modifier: Modifier = Modifier, height: Dp = 8.dp, onTint: Boolean = false) {
    val unlit = if (onTint) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceContainerHighest
    val cell = if (onTint) RianTheme.colors.signalOnTint else RianTheme.colors.signal
    val lit = fraction.coerceIn(0f, 1f) * cells
    Row(modifier.fillMaxWidth().height(height).semantics { contentDescription = label }, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(cells) { i ->
            val part = (lit - i).coerceIn(0f, 1f)
            Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(unlit)) {
                if (part > 0f) Box(Modifier.fillMaxHeight().fillMaxWidth(part).background(cell))
            }
        }
    }
}

/**
 * A scale under a meter (6.1), in the meter's own unit: one tick per [step], a longer one every [major] steps and at
 * both ends, and the two end values written out ("0" … "12 pages"). Only for a quantity that has a real upper bound
 * (pages of a file, a share of 100%, the size before compressing). A number with no bound — an amount owed, a running
 * total — gets a readout and no ruler: a scale that measures nothing is the "fake instrument" in references/tells.md.
 * Decorative for assistive technology: the meter above it carries the label.
 */
@Composable
fun RianRuler(top: Float, step: Float, start: String, end: String, modifier: Modifier = Modifier, major: Int = 5) {
    val ink = MaterialTheme.colorScheme.onSurface
    val figures = MaterialTheme.typography.labelSmall.copy(fontFamily = RianFontMetric, fontWeight = FontWeight(400), fontFeatureSettings = "tnum")
    Column(modifier.fillMaxWidth().clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Canvas(Modifier.fillMaxWidth().height(7.dp)) {
            val w = 1.dp.toPx()
            fun tick(x: Float, big: Boolean) = drawLine(
                color = ink.copy(alpha = if (big) 0.7f else 0.4f), strokeWidth = w,
                start = Offset(x, 0f), end = Offset(x, (if (big) 7.dp else 4.dp).toPx()),
            )
            var k = 0
            while (k * step < top - 1e-4f) {
                tick(w / 2 + (size.width - w) * (k * step / top), k % major == 0)
                k++
            }
            tick(size.width - w / 2, true)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(start, style = figures, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(end, style = figures, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** "Compressing", "Syncing": an 8 dp signal dot. Flat — no glow (the brand is flat). */
@Composable
fun RianStatusDot(modifier: Modifier = Modifier) {
    Box(modifier.size(8.dp).clip(CircleShape).background(RianTheme.colors.signal))
}

/** A week or a month: only the highlighted bar (today, the selected day) is the signal. */
@Composable
fun RianBarChart(values: List<Float>, highlight: Int, modifier: Modifier = Modifier, height: Dp = 96.dp) {
    val max = values.maxOrNull()?.takeIf { it > 0f } ?: 1f
    Row(modifier.fillMaxWidth().height(height), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
        values.forEachIndexed { i, v ->
            Box(
                Modifier.weight(1f).fillMaxHeight(v / max).clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                    .background(if (i == highlight) RianTheme.colors.signal else MaterialTheme.colorScheme.surfaceContainerHighest),
            )
        }
    }
}
