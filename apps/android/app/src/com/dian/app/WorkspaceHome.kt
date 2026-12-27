package com.dian.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dian.model.CanvasInfo
import com.dian.model.Narrative
import com.dian.model.Scene
import kotlinx.coroutines.delay

private const val BADGE_COLOR_ANIM_MS = 420
private val WELCOME_WIDE_BREAKPOINT = 600.dp
private val SHORT_HEIGHT_BREAKPOINT = 500.dp
private val CANVAS_GRID_MIN_WIDTH = 260.dp
private val HOME_FAB_SIZE = 56.dp
private val HOME_FAB_CLEARANCE = 88.dp
private val HOME_CARD_GAP = 10.dp
private val HOME_CARD_PAD = 14.dp
private const val FAB_OPEN_ROTATION = 45f
private const val HERO_PANE_WEIGHT = 1.1f
private const val ACTION_PANE_WEIGHT = 0.9f
private const val HERO_PILL_ALPHA = 0.72f
private const val CARD_BORDER_ALPHA = 0.75f
private const val PULL_VISIBLE_FRACTION = 0.08f
private const val PULL_REQUEST_SETTLE_MS = 100L
private val PULL_INDICATOR_SIZE = 34.dp
private val PULL_INDICATOR_TOP_PAD = 12.dp

internal enum class CustomGlyph {
    TIMELINE_DETAIL
}

internal data class RadialMenuItem(
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val enabled: Boolean = true,
    val contentDescription: String = label,
    val customGlyph: CustomGlyph? = null,
    val onClick: () -> Unit,
)

internal class HomeCallbacks(
    val delete: (String) -> Unit,
    val navigate: (String?) -> Unit,
    val create: () -> Unit,
    val refresh: () -> Unit,
    val upgradeMultitrack: (() -> Unit)? = null,
    val recordToday: (() -> Unit)? = null,
    val todayLabel: String = "",
)

@Composable
internal fun WelcomePanel(
    busy: Boolean,
    pick: (Boolean) -> Unit,
    startupStatus: StartupStatus = StartupStatus.Idle,
    onRetryStartup: () -> Unit = {},
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= WELCOME_WIDE_BREAKPOINT
        val short = maxHeight < SHORT_HEIGHT_BREAKPOINT
        val outerPadding = if (wide && !short) AppSpace.extraLarge else AppSpace.medium
        if (wide) {
            Row(
                Modifier.fillMaxSize().padding(outerPadding),
                horizontalArrangement = Arrangement.spacedBy(AppSpace.large),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    Modifier.weight(HERO_PANE_WEIGHT).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
                ) {
                    WelcomeIntroduction()
                }
                Surface(
                    modifier = Modifier.weight(ACTION_PANE_WEIGHT),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(
                        Modifier.verticalScroll(rememberScrollState())
                            .padding(if (short) AppSpace.medium else AppSpace.large),
                        verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
                    ) {
                        Text("选择本地工作区", style = MaterialTheme.typography.headlineSmall)
                        WelcomeStartupBanner(startupStatus, busy, onRetryStartup)
                        ThemeModeChoiceStrip()
                        WorkspaceHelpCard()
                        WelcomeActionButtons(busy, pick)
                    }
                }
            }
        } else {
            Column(
                Modifier.fillMaxSize().padding(AppSpace.medium),
                verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
            ) {
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
                ) {
                    WelcomeIntroduction()
                    WorkspaceHelpCard()
                }
                ThemeModeChoiceStrip()
                WelcomeStartupBanner(startupStatus, busy, onRetryStartup)
                WelcomeActionButtons(busy, pick)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WelcomeActionButtons(busy: Boolean, pick: (Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
        ExpressiveButton(
            onClick = { pick(true) },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(AppIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(AppSpace.small))
            Text("创建工作区")
        }
        OutlinedButton(
            onClick = { pick(false) },
            enabled = !busy,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.fillMaxWidth().heightIn(min = ButtonDefaults.MediumContainerHeight),
            contentPadding = PaddingValues(horizontal = AppSpace.large, vertical = AppSpace.medium),
        ) {
            Icon(AppIcons.Library, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(AppSpace.small))
            Text("打开已有工作区")
        }
    }
}

@Composable
private fun WorkspaceHelpCard() {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Text(
            stringResource(R.string.workspace_help, stringResource(R.string.app_name)),
            Modifier.padding(AppSpace.medium),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun WelcomeIntroduction() {
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(AppSpace.large),
            verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
        ) {
            StatusPill(
                text = "思路，在这里生长",
                icon = EditorIcons.Logo,
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
                contentColor = MaterialTheme.colorScheme.onSurface,
            )
            Text("一处内容，\n多条思路", style = MaterialTheme.typography.displaySmall)
            Text(
                "时间线记录演变，导图展开主题。模块可在不同画布共享，位置与子画布各自独立。",
                style = MaterialTheme.typography.bodyLarge,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
                verticalArrangement = Arrangement.spacedBy(AppSpace.small),
            ) {
                val pillColor = MaterialTheme.colorScheme.surface.copy(alpha = HERO_PILL_ALPHA)
                val pillInk = MaterialTheme.colorScheme.onSurface
                StatusPill("发散导图", AppIcons.Mindmap, pillColor, pillInk)
                StatusPill("时间线叙事", AppIcons.Timeline, pillColor, pillInk)
                StatusPill("本地 Markdown", AppIcons.Tag, pillColor, pillInk)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CanvasList(scene: Scene, busy: Boolean, actions: HomeCallbacks) {
    val rootCanvases = scene.canvases.filter { it.owner == null }
    val pullState = rememberPullToRefreshState()
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    var pullRequested by remember { mutableStateOf(false) }
    val latestBusy by rememberUpdatedState(busy)
    LaunchedEffect(busy, pullRequested) {
        if (pullRequested && !busy) {
            delay(PULL_REQUEST_SETTLE_MS)
            if (!latestBusy) pullRequested = false
        }
    }
    val crossedThreshold = pullState.distanceFraction >= 1f
    LaunchedEffect(crossedThreshold) {
        if (crossedThreshold && !busy) feedback.pulseFeedback(view, HapticStyle.CRISP_CLICK)
    }
    var fabExpanded by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize().semantics { contentDescription = "我的画布" }) {
        val padding = adaptivePagePadding(maxWidth)
        PullToRefreshBox(
            isRefreshing = pullRequested,
            onRefresh = {
                if (!busy) {
                    pullRequested = true
                    actions.refresh()
                }
            },
            state = pullState,
            modifier = Modifier.fillMaxSize(),
            indicator = {
                val fraction = pullState.distanceFraction.coerceIn(0f, 1f)
                if (pullRequested || fraction > PULL_VISIBLE_FRACTION) {
                    Box(Modifier.align(Alignment.TopCenter).padding(top = PULL_INDICATOR_TOP_PAD)) {
                        MatrixMorphLoader(
                            color = MaterialTheme.colorScheme.primary,
                            size = PULL_INDICATOR_SIZE,
                            pullProgress = fraction,
                            active = pullRequested,
                        )
                    }
                }
            },
        ) {
            HomeCanvasGrid(scene, rootCanvases, padding, busy, actions)
        }
        HomeBottomRadialFab(
            expanded = fabExpanded,
            busy = busy,
            actions = actions,
            onToggle = { fabExpanded = !fabExpanded },
            onDismiss = { fabExpanded = false },
        )
    }
}

@Composable
private fun HomeCanvasGrid(
    scene: Scene,
    rootCanvases: List<CanvasInfo>,
    padding: Dp,
    busy: Boolean,
    actions: HomeCallbacks,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(CANVAS_GRID_MIN_WIDTH),
        modifier = Modifier.fillMaxSize(),
        contentPadding =
            PaddingValues(
                start = padding,
                top = AppSpace.tiny,
                end = padding,
                bottom = padding + HOME_FAB_CLEARANCE,
            ),
        horizontalArrangement = Arrangement.spacedBy(HOME_CARD_GAP),
        verticalArrangement = Arrangement.spacedBy(HOME_CARD_GAP),
    ) {
        if (scene.graphSchema == 2) {
            actions.upgradeMultitrack?.let { upgrade ->
                item(span = { GridItemSpan(maxLineSpan) }) {
                    OutlinedButton(onClick = upgrade, enabled = !busy) { Text("升级多轨时间线") }
                }
            }
        }
        if (rootCanvases.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) { EmptyCanvasPrompt() }
        }
        items(rootCanvases, key = { it.id }) { canvas ->
            CanvasGridCard(scene.workspace, canvas, busy, actions)
        }
        if (scene.missingModules.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                MissingModulesBanner(scene.missingModules.size)
            }
        }
    }
}

@Composable
private fun HomeBottomRadialFab(
    expanded: Boolean,
    busy: Boolean,
    actions: HomeCallbacks,
    onToggle: () -> Unit,
    onDismiss: () -> Unit,
) {
    val items = buildList {
        actions.recordToday?.let { today ->
            add(RadialMenuItem("记今天", AppIcons.Edit, !busy, onClick = today))
        }
        add(RadialMenuItem("新建画布", AppIcons.Add, !busy, onClick = actions.create))
    }
    val rotation by
        animateFloatAsState(
            targetValue = if (expanded) FAB_OPEN_ROTATION else 0f,
            animationSpec =
                spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
            label = "homeFabRotation",
        )
    RadialArcMenuOverlay(
        expanded = expanded,
        items = items,
        onDismiss = onDismiss,
        modifier = Modifier.fillMaxSize(),
    ) {
        Surface(
            onClick = onToggle,
            enabled = !busy,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier =
                Modifier.size(HOME_FAB_SIZE).semantics {
                    contentDescription = if (expanded) "收起快捷操作" else "快捷新建与记今天"
                },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    AppIcons.Add,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp).graphicsLayer { rotationZ = rotation },
                )
            }
        }
    }
}

@Composable
private fun CanvasGridCard(
    workspaceId: String,
    canvas: CanvasInfo,
    busy: Boolean,
    actions: HomeCallbacks,
) {
    val timeline = canvas.narrative == Narrative.TIMELINE
    val border =
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = CARD_BORDER_ALPHA))
    val container = MaterialTheme.colorScheme.surfaceContainerLow
    val ink = MaterialTheme.colorScheme.onSurface
    Card(
        onClick = { actions.navigate(canvas.id) },
        enabled = !busy,
        colors =
            CardDefaults.cardColors(
                containerColor = container,
                contentColor = ink,
                disabledContainerColor = container,
                disabledContentColor = ink,
            ),
        border = border,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(HOME_CARD_PAD),
            verticalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            CanvasCardBadgeRow(workspaceId, canvas.id, timeline) {
                CanvasDeleteMenu(canvas.title, !busy) { actions.delete(canvas.id) }
            }
            Text(
                canvas.title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CanvasCardBadgeRow(
    workspaceId: String,
    canvasId: String,
    timeline: Boolean,
    content: @Composable () -> Unit,
) {
    val accentSeed =
        if (LocalThemePaletteController.current?.mode == ThemePaletteMode.CANVAS_ACCENT) {
            LocalCanvasAccentStore.current?.colorFor(workspaceId, canvasId)
        } else {
            null
        }
    val dark = isSystemInDarkTheme()
    val targetColors =
        accentSeed?.let { resolveCanvasBadgeColors(it, dark) }
            ?: CanvasBadgeColors(
                container =
                    if (timeline) MaterialTheme.colorScheme.tertiaryContainer
                    else MaterialTheme.colorScheme.primaryContainer,
                content =
                    if (timeline) MaterialTheme.colorScheme.onTertiaryContainer
                    else MaterialTheme.colorScheme.onPrimaryContainer,
            )
    val containerColor by
        animateColorAsState(
            targetValue = targetColors.container,
            animationSpec = tween(BADGE_COLOR_ANIM_MS),
            label = "canvasBadgeContainer",
        )
    val contentColor by
        animateColorAsState(
            targetValue = targetColors.content,
            animationSpec = tween(BADGE_COLOR_ANIM_MS),
            label = "canvasBadgeContent",
        )
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusPill(
            text = if (timeline) "时间线" else "发散导图",
            icon = if (timeline) AppIcons.Timeline else AppIcons.Mindmap,
            containerColor = containerColor,
            contentColor = contentColor,
        )
        content()
    }
}

@Composable
private fun EmptyCanvasPrompt() {
    Column(
        Modifier.fillMaxWidth().padding(vertical = AppSpace.extraLarge),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
    ) {
        MatrixMorphLoader(
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
            size = 42.dp,
            active = false,
            pullProgress = 1f,
        )
        Text(
            "轻点下方 + 创建首张画布",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MissingModulesBanner(count: Int) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(AppSpace.medium),
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Warning, contentDescription = null, modifier = Modifier.size(20.dp))
            Text("$count 个模块文件缺失，下拉刷新以重新核对。")
        }
    }
}
