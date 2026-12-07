package app.rianstudio.norvel.core.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailDefaults
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.material3.WideNavigationRailValue
import androidx.compose.material3.rememberWideNavigationRailState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.rianstudio.designsystem.theme.MediaShape
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianMetric
import com.rianstudio.designsystem.theme.RianStatusDot
import com.rianstudio.designsystem.theme.RianStudioCard
import com.rianstudio.designsystem.theme.RianTheme
import com.rianstudio.designsystem.theme.RianType
import com.rianstudio.designsystem.theme.rianSegmentShape
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import app.rianstudio.norvel.design.R as DesignR

internal enum class NorvelWindowClass { COMPACT, MEDIUM, EXPANDED }

internal fun norvelWindowClass(widthDp: Int): NorvelWindowClass = when {
    widthDp < 600 -> NorvelWindowClass.COMPACT
    widthDp < 840 -> NorvelWindowClass.MEDIUM
    else -> NorvelWindowClass.EXPANDED
}

internal data class NorvelNavItem<T>(
    val route: T,
    val label: String,
    @DrawableRes val icon: Int,
    @DrawableRes val selectedIcon: Int,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun <T> NorvelNavigationScaffold(
    current: T,
    items: List<NorvelNavItem<T>>,
    onSelect: (T) -> Unit,
    onReselect: () -> Unit,
    showNav: Boolean = true,
    content: @Composable (NorvelWindowClass) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val windowClass = norvelWindowClass(maxWidth.value.toInt())
        if (windowClass == NorvelWindowClass.COMPACT) {
            val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
            Scaffold(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                bottomBar = {
                    if (showNav && !imeVisible) {
                        Column(Modifier.fillMaxWidth()) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                            ShortNavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                                items.forEach { item ->
                                    val selected = item.route == current
                                    ShortNavigationBarItem(
                                        selected = selected,
                                        onClick = { if (selected) onReselect() else onSelect(item.route) },
                                        icon = {
                                            Icon(
                                                painterResource(if (selected) item.selectedIcon else item.icon),
                                                contentDescription = null,
                                            )
                                        },
                                        label = { Text(item.label) },
                                    )
                                }
                            }
                        }
                    }
                },
            ) { padding ->
                val bottom = padding.calculateBottomPadding()
                Box(
                    Modifier.fillMaxSize()
                        .padding(bottom = bottom)
                        .consumeWindowInsets(PaddingValues(bottom = bottom)),
                ) {
                    content(windowClass)
                }
            }
        } else {
            val expanded = windowClass == NorvelWindowClass.EXPANDED
            val railState = rememberWideNavigationRailState(
                initialValue = if (expanded) WideNavigationRailValue.Expanded else WideNavigationRailValue.Collapsed,
            )
            LaunchedEffect(expanded) {
                if (expanded) railState.expand() else railState.collapse()
            }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                Row(Modifier.fillMaxSize()) {
                    WideNavigationRail(
                        state = railState,
                        colors = WideNavigationRailDefaults.colors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                    ) {
                        items.forEach { item ->
                            val selected = item.route == current
                            WideNavigationRailItem(
                                railExpanded = railState.targetValue == WideNavigationRailValue.Expanded,
                                selected = selected,
                                onClick = { if (selected) onReselect() else onSelect(item.route) },
                                icon = {
                                    Icon(
                                        painterResource(if (selected) item.selectedIcon else item.icon),
                                        contentDescription = null,
                                    )
                                },
                                label = { Text(item.label) },
                            )
                        }
                    }
                    VerticalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        content(windowClass)
                    }
                }
            }
        }
    }
}

@Composable
internal fun NorvelCard(
    modifier: Modifier = Modifier,
    shape: Shape = ContinuousRoundedRectangle(20.dp),
    color: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    border: BorderStroke? = RianDefaults.hairlineBorder(),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier = modifier.fillMaxWidth(), shape = shape, color = color, border = border) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NorvelTopBar(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    scrollBehavior: TopAppBarScrollBehavior? = null,
    hazeState: HazeState? = null,
) {
    val tabHeaderHeight = (56 * LocalDensity.current.fontScale.coerceIn(1f, 2f)).dp
    val barModifier = if (hazeState != null) {
        Modifier.fillMaxWidth().hazeEffect(state = hazeState, style = RianDefaults.hazeBarStyle())
    } else {
        Modifier.fillMaxWidth()
    }
    val barColors = if (hazeState != null) {
        val clearSurface = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0f)
        TopAppBarDefaults.topAppBarColors(
            containerColor = clearSurface,
            scrolledContainerColor = clearSurface,
        )
    } else {
        RianDefaults.topAppBarColors()
    }
    Column(barModifier) {
        TopAppBar(
            title = {
                Text(
                    title,
                    style = if (onBack == null) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
            },
            navigationIcon = {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(DesignR.drawable.ic_rs_back), contentDescription = norvelString(DesignR.string.norvel_nav_back))
                    }
                }
            },
            actions = actions,
            expandedHeight = if (onBack == null) tabHeaderHeight else TopAppBarDefaults.TopAppBarExpandedHeight,
            scrollBehavior = scrollBehavior,
            colors = barColors,
        )
        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun NorvelHeroCard(
    title: String,
    metricValue: String,
    metricUnit: String?,
    supporting: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    actionEnabled: Boolean = true,
    @DrawableRes leadingIcon: Int? = null,
    showStatusDot: Boolean = false,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.primaryContainer, // lint-allow: theme-colour-surface (hero card)
        shape = MediaShape,
        border = RianDefaults.hairlineBorder(alpha = 0.55f),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (showStatusDot) {
                    RianStatusDot()
                } else if (leadingIcon != null) {
                    Icon(
                        painterResource(leadingIcon),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = RianTheme.colors.signalOnTint,
                    )
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            RianMetric(metricValue, metricUnit, compact = true)
            if (supporting.isNotEmpty()) {
                Text(
                    supporting,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Button(
                onClick = onAction,
                enabled = actionEnabled,
                shape = ContinuousCapsule,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) { Text(actionLabel) }
        }
    }
}

@Composable
internal fun NorvelBrandMark(
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    shape: Shape = ContinuousRoundedRectangle(18.dp),
) {
    Image(
        painterResource(DesignR.drawable.ic_norvel),
        contentDescription = null,
        modifier = modifier.size(size).clip(shape),
    )
}

@Composable
internal fun NorvelStatusPill(
    text: String,
    modifier: Modifier = Modifier,
    showDot: Boolean = false,
    @DrawableRes icon: Int? = null,
    accentIcon: Boolean = false,
) {
    Surface(
        modifier = modifier,
        shape = ContinuousCapsule,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = RianDefaults.hairlineBorder(alpha = 0.7f),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (showDot) {
                RianStatusDot()
            } else if (icon != null) {
                Icon(
                    painterResource(icon),
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = if (accentIcon) RianTheme.colors.signal else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun NorvelEmptyStateCard(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    useBrandMark: Boolean = false,
    badge: (@Composable () -> Unit)? = null,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = ContinuousRoundedRectangle(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = RianDefaults.hairlineBorder(),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (useBrandMark) {
                NorvelBrandMark(size = 56.dp, shape = ContinuousRoundedRectangle(18.dp))
            } else if (icon != null) {
                Surface(
                    Modifier.size(52.dp),
                    shape = ContinuousRoundedRectangle(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painterResource(icon),
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = RianTheme.colors.signal,
                        )
                    }
                }
            }
            badge?.invoke()
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (actions != null) {
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    content = actions,
                )
            }
        }
    }
}

@Composable
internal fun NorvelSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    topPadding: Dp = 20.dp,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().padding(top = topPadding, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction, colors = RianDefaults.textButtonColors()) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
internal fun NorvelSegmentedGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
}

@Composable
internal fun NorvelSegmentedItem(
    index: Int,
    count: Int,
    headline: String,
    supporting: String? = null,
    @DrawableRes leadingIcon: Int? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    val shape = rianSegmentShape(index, count)
    val ink = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    val rowModifier = if (onClick != null) {
        Modifier.fillMaxWidth()
            .clip(shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
    } else {
        Modifier.fillMaxWidth()
    }
    Surface(
        modifier = rowModifier,
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = RianDefaults.hairlineBorder(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (leadingIcon != null) {
                Surface(
                    Modifier.size(38.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painterResource(leadingIcon),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = ink,
                        )
                    }
                }
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(headline, style = MaterialTheme.typography.bodyLarge, color = ink)
                if (supporting != null) {
                    Text(
                        supporting,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            when {
                trailing != null -> trailing()
                onClick != null -> Icon(
                    painterResource(DesignR.drawable.ic_rs_chevron_right),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun NorvelStatusBanner(
    message: String,
    isError: Boolean,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val container = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerLow
    val contentColor = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface
    val iconRes = if (isError) DesignR.drawable.ic_rs_error else DesignR.drawable.ic_rs_info
    Surface(
        modifier.fillMaxWidth(),
        shape = ContinuousRoundedRectangle(18.dp),
        color = container,
        border = if (isError) null else RianDefaults.hairlineBorder(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                Icon(
                    painterResource(iconRes),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(message, style = MaterialTheme.typography.bodyMedium, color = contentColor)
            }
            if (actionLabel != null && onAction != null) {
                TextButton(onClick = onAction, colors = RianDefaults.textButtonColors()) {
                    Text(actionLabel)
                }
            }
        }
    }
}

@Composable
internal fun NorvelListDetailPane(
    windowClass: NorvelWindowClass,
    hasSelection: Boolean,
    listPane: @Composable () -> Unit,
    detailPane: @Composable () -> Unit,
    emptyDetail: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (windowClass == NorvelWindowClass.COMPACT) {
        Box(modifier.fillMaxSize()) {
            if (hasSelection) detailPane() else listPane()
        }
    } else {
        Row(modifier.fillMaxSize()) {
            Box(Modifier.width(360.dp).fillMaxHeight()) { listPane() }
            VerticalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
                    if (hasSelection) detailPane() else emptyDetail()
                }
            }
        }
    }
}

@Composable
internal fun NorvelAboutSection(
    appName: String,
    versionName: String,
    privacySummary: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        NorvelCard(shape = ContinuousRoundedRectangle(18.dp)) {
            Row(
                Modifier.padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painterResource(DesignR.drawable.ic_norvel),
                    contentDescription = null,
                    modifier = Modifier.size(44.dp).clip(ContinuousRoundedRectangle(12.dp)),
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(appName, style = MaterialTheme.typography.titleMedium)
                    Text(norvelString(DesignR.string.norvel_about_version, versionName), style = RianType.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        NorvelCard(shape = ContinuousRoundedRectangle(18.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(norvelString(DesignR.string.norvel_about_privacy_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(privacySummary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        RianStudioCard(
            lockup = painterResource(DesignR.drawable.ic_rs_lockup),
            tools = emptyList(),
            moreUrl = "https://rianstudio.com",
            blurb = norvelString(DesignR.string.norvel_about_maintained_by, appName),
        )
    }
}
