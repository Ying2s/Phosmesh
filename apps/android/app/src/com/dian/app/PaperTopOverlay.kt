package com.dian.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val TOP_SURFACE_ALPHA = 0.94f
private const val TOP_MENU_ALPHA = 0.97f
private const val MENU_ENTER_MS = 180
private const val MENU_EXIT_MS = 150
private const val SEARCH_PARTICLE_COUNT = 12
private const val SEARCH_PARTICLE_MIN = 0.03f
private const val SEARCH_PARTICLE_MAX = 0.88f
private const val SEARCH_FIELD_REVEAL_START = 0.34f
private const val SEARCH_FIELD_REVEAL_SPAN = 0.66f
private const val SEARCH_COLLAPSE_MS = 220
private const val SEARCH_ARC_Y_PX = 18f
private const val SEARCH_DOT_MIN_R = 2.0f
private const val SEARCH_DOT_MAX_R = 4.0f
private const val SEARCH_FULL_RAD = (PI * 2.0).toFloat()
private const val SEARCH_CONTENT_MIN_SCALE = 0.86f
private const val SEARCH_CONTENT_SCALE_SPAN = 0.14f
private val TOP_CIRCLE_SIZE = 44.dp
private val TOP_ICON_SIZE = 20.dp
private val TOP_BADGE_DOT_SIZE = 8.dp
private val TOP_MENU_MIN_W = 236.dp
private val TOP_MENU_MAX_W = 296.dp
private val TOP_MENU_CORNER = 16.dp
private val SEARCH_BAR_MAX_W = 340.dp
private val SEARCH_ICON_BTN_SIZE = 32.dp

internal class PaperTopActions(
    val selectedParentTitle: String?,
    val canAddSelection: Boolean,
    val split: Boolean,
    val canSplit: Boolean,
    val totalPages: Int,
    val onAddSelection: () -> Unit,
    val onOpenJumpDialog: () -> Unit,
    val onToggleSplit: () -> Unit,
    val onSearchSubmit: () -> Unit,
    val onSearchStep: (Boolean) -> Unit,
)

@Composable
internal fun PaperTopOverlay(
    state: PaperReaderState,
    search: PaperSearchState,
    actions: PaperTopActions,
    modifier: Modifier = Modifier,
) {
    var moreOpen by remember { mutableStateOf(false) }
    val supportsSearch =
        (supportsPaperTextSelection() || search.index != null) && actions.totalPages > 0
    LaunchedEffect(search.open) { if (search.open) moreOpen = false }

    Column(
        modifier = modifier.fillMaxWidth().statusBarsPadding().padding(AppSpace.small),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (supportsSearch) {
                PaperParticleSearchControl(
                    search = search,
                    onSubmit = actions.onSearchSubmit,
                    onStep = actions.onSearchStep,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(AppSpace.tiny))
            }
            PaperMoreCircleButton(
                attachEnabled = state.attachToSelectedNode,
                hasValidParent = actions.selectedParentTitle != null,
                onClick = {
                    if (search.open) search.closeAndClear()
                    moreOpen = !moreOpen
                },
            )
        }
        AnimatedVisibility(
            visible = moreOpen,
            enter = fadeIn(tween(MENU_ENTER_MS)) + expandVertically(expandFrom = Alignment.Top),
            exit = fadeOut(tween(MENU_EXIT_MS)) + shrinkVertically(shrinkTowards = Alignment.Top),
        ) {
            PaperMoreMenuCard(
                state = state,
                actions = actions,
                onDismiss = { moreOpen = false },
            )
        }
        if (search.open && (search.noMatch || search.error != null)) {
            PaperSearchStatusPill(search.error ?: "当前文档未找到匹配结果", isError = search.error != null)
        }
    }
}

@Composable
private fun PaperMoreCircleButton(
    attachEnabled: Boolean,
    hasValidParent: Boolean,
    onClick: () -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
    val warnColor = MaterialTheme.colorScheme.error
    Box(contentAlignment = Alignment.TopEnd) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color =
                MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = TOP_SURFACE_ALPHA),
            border =
                BorderStroke(
                    1.2.dp,
                    if (attachEnabled) primary else MaterialTheme.colorScheme.outlineVariant,
                ),
            shadowElevation = 3.dp,
            modifier = Modifier.size(TOP_CIRCLE_SIZE).semantics { contentDescription = "PDF 更多功能" },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    AppIcons.More,
                    contentDescription = null,
                    tint = if (attachEnabled) primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(TOP_ICON_SIZE),
                )
            }
        }
        if (attachEnabled) {
            Canvas(Modifier.padding(3.dp).size(TOP_BADGE_DOT_SIZE)) {
                drawCircle(color = if (hasValidParent) primary else warnColor)
            }
        }
    }
}

@Composable
private fun PaperParticleSearchControl(
    search: PaperSearchState,
    onSubmit: () -> Unit,
    onStep: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val reducedMotion = remember(context) { isReducedMotionEnabled(context) }
    val morph = remember { Animatable(if (search.open) 1f else 0f) }
    LaunchedEffect(search.open, reducedMotion) {
        if (reducedMotion) {
            morph.snapTo(if (search.open) 1f else 0f)
        } else if (search.open) {
            morph.animateTo(
                1f,
                spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
        } else {
            morph.animateTo(0f, tween(SEARCH_COLLAPSE_MS))
        }
    }
    val progress = morph.value.coerceIn(0f, 1f)
    val primary = MaterialTheme.colorScheme.primary
    BoxWithConstraints(modifier, contentAlignment = Alignment.CenterEnd) {
        val expandedWidth = minOf(maxWidth, SEARCH_BAR_MAX_W).coerceAtLeast(TOP_CIRCLE_SIZE)
        val currentWidth = TOP_CIRCLE_SIZE + (expandedWidth - TOP_CIRCLE_SIZE) * progress
        Box(contentAlignment = Alignment.CenterEnd) {
            PaperSearchSurface(
                search = search,
                progress = progress,
                width = currentWidth,
                primary = primary,
                onSubmit = onSubmit,
                onStep = onStep,
            )
            if (!reducedMotion && progress in SEARCH_PARTICLE_MIN..SEARCH_PARTICLE_MAX) {
                PaperSearchParticleRibbon(
                    width = currentWidth,
                    progress = progress,
                    color = primary,
                )
            }
        }
    }
}

@Composable
private fun PaperSearchSurface(
    search: PaperSearchState,
    progress: Float,
    width: Dp,
    primary: Color,
    onSubmit: () -> Unit,
    onStep: (Boolean) -> Unit,
) {
    val contentAlpha =
        ((progress - SEARCH_FIELD_REVEAL_START) / SEARCH_FIELD_REVEAL_SPAN).coerceIn(0f, 1f)
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = TOP_SURFACE_ALPHA),
        border =
            BorderStroke(
                1.2.dp,
                if (progress > SEARCH_FIELD_REVEAL_START) primary
                else MaterialTheme.colorScheme.outlineVariant,
            ),
        shadowElevation = 3.dp,
        modifier =
            Modifier.width(width)
                .height(TOP_CIRCLE_SIZE)
                .then(
                    if (!search.open) {
                        Modifier.semantics { contentDescription = "搜索 PDF" }
                            .clickable(role = Role.Button) { search.open = true }
                    } else Modifier
                ),
    ) {
        if (progress < SEARCH_FIELD_REVEAL_START) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    AppIcons.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier =
                        Modifier.size(TOP_ICON_SIZE).graphicsLayer {
                            alpha = 1f - progress / SEARCH_FIELD_REVEAL_START
                        },
                )
            }
        } else {
            PaperSearchBarContent(
                search = search,
                alpha = contentAlpha,
                primary = primary,
                onSubmit = onSubmit,
                onStep = onStep,
            )
        }
    }
}

@Composable
private fun PaperSearchBarContent(
    search: PaperSearchState,
    alpha: Float,
    primary: Color,
    onSubmit: () -> Unit,
    onStep: (Boolean) -> Unit,
) {
    Row(
        modifier =
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp).graphicsLayer {
                this.alpha = alpha
                val s = SEARCH_CONTENT_MIN_SCALE + SEARCH_CONTENT_SCALE_SPAN * alpha
                scaleX = s
                scaleY = s
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            AppIcons.Search,
            contentDescription = null,
            tint = primary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(6.dp))
        LaunchedEffect(search.query) { search.onQueryEdited() }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (search.input.text.isEmpty()) {
                Text(
                    "搜当前页或全篇",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                state = search.input,
                lineLimits = TextFieldLineLimits.SingleLine,
                textStyle =
                    MaterialTheme.typography.bodySmall.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                cursorBrush = SolidColor(primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                onKeyboardAction = { onSubmit() },
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "PDF 搜索词" },
            )
        }
        val countLabel =
            when {
                search.searching -> "…"
                search.matches.isNotEmpty() -> "${search.focusedIndex + 1}/${search.matches.size}"
                else -> ""
            }
        PaperSearchBarControls(
            countLabel = countLabel,
            canStep = search.query.isNotBlank() && !search.searching,
            onStep = onStep,
            onClose = search::closeAndClear,
        )
    }
}

@Composable
private fun PaperSearchBarControls(
    countLabel: String,
    canStep: Boolean,
    onStep: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    if (countLabel.isNotEmpty()) {
        Text(
            countLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
    IconButton(
        onClick = { onStep(false) },
        enabled = canStep,
        modifier = Modifier.size(SEARCH_ICON_BTN_SIZE),
    ) {
        Icon(AppIcons.ChevronUp, contentDescription = "上一处匹配", modifier = Modifier.size(18.dp))
    }
    IconButton(
        onClick = { onStep(true) },
        enabled = canStep,
        modifier = Modifier.size(SEARCH_ICON_BTN_SIZE),
    ) {
        Icon(AppIcons.ChevronDown, contentDescription = "下一处匹配", modifier = Modifier.size(18.dp))
    }
    IconButton(onClick = onClose, modifier = Modifier.size(SEARCH_ICON_BTN_SIZE)) {
        Icon(AppIcons.Close, contentDescription = "关闭搜索", modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun PaperSearchParticleRibbon(width: Dp, progress: Float, color: Color) {
    Canvas(Modifier.width(width).height(TOP_CIRCLE_SIZE)) {
        val envelope = sin(progress * PI).toFloat().coerceIn(0f, 1f)
        val centerY = size.height / 2f
        val rightX = size.width - TOP_CIRCLE_SIZE.toPx() / 2f
        val leftX = TOP_CIRCLE_SIZE.toPx() / 2f
        for (i in 0 until SEARCH_PARTICLE_COUNT) {
            val frac = i.toFloat() / SEARCH_PARTICLE_COUNT
            val angle = frac * SEARCH_FULL_RAD
            val travel = (progress * 1.15f - frac * 0.15f).coerceIn(0f, 1f)
            val targetX = leftX + (rightX - leftX) * frac
            val cx = rightX + (targetX - rightX) * travel
            val cy = centerY + sin(travel * PI).toFloat() * SEARCH_ARC_Y_PX * cos(angle)
            val r = (SEARCH_DOT_MIN_R + (SEARCH_DOT_MAX_R - SEARCH_DOT_MIN_R) * envelope).dp.toPx()
            drawCircle(color = color.copy(alpha = envelope), radius = r, center = Offset(cx, cy))
        }
    }
}

@Composable
private fun PaperMoreMenuCard(
    state: PaperReaderState,
    actions: PaperTopActions,
    onDismiss: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(TOP_MENU_CORNER),
        color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = TOP_MENU_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 2.dp,
        modifier = Modifier.widthIn(min = TOP_MENU_MIN_W, max = TOP_MENU_MAX_W),
    ) {
        Column(Modifier.padding(vertical = 8.dp)) {
            PaperAttachParentRow(state, actions.selectedParentTitle)
            if (actions.canAddSelection) {
                HorizontalDivider(Modifier.padding(horizontal = 14.dp))
                val label =
                    if (state.attachToSelectedNode && actions.selectedParentTitle != null) {
                        "摘录并挂到「${actions.selectedParentTitle}」"
                    } else "加入当前画布"
                PaperMoreMenuRow(AppIcons.Add, label) {
                    onDismiss()
                    actions.onAddSelection()
                }
            }
            if (actions.totalPages > 0) {
                HorizontalDivider(Modifier.padding(horizontal = 14.dp))
                PaperOcrMenu(state, onDismiss)
                PaperMoreMenuRow(AppIcons.Pin, "跳转页码") {
                    onDismiss()
                    actions.onOpenJumpDialog()
                }
            }
            if (actions.canSplit) {
                HorizontalDivider(Modifier.padding(horizontal = 14.dp))
                PaperMoreMenuRow(
                    AppIcons.Library,
                    if (actions.split) "切换全屏阅读" else "切换并排阅读",
                ) {
                    onDismiss()
                    actions.onToggleSplit()
                }
            }
        }
    }
}

@Composable
private fun PaperAttachParentRow(state: PaperReaderState, selectedParentTitle: String?) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .clickable { state.attachToSelectedNode = !state.attachToSelectedNode }
                .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("挂到选中节点", style = MaterialTheme.typography.bodyMedium)
            val subtitle =
                when {
                    !state.attachToSelectedNode -> "连续摘录自动挂为当前节点子项"
                    selectedParentTitle != null -> "→ $selectedParentTitle"
                    else -> "画布未选父节点，请先在画布点选"
                }
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color =
                    if (state.attachToSelectedNode && selectedParentTitle == null) {
                        MaterialTheme.colorScheme.error
                    } else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = state.attachToSelectedNode,
            onCheckedChange = { state.attachToSelectedNode = it },
        )
    }
}

@Composable
internal fun PaperMoreMenuRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PaperSearchStatusPill(message: String, isError: Boolean) {
    Surface(
        shape = CircleShape,
        color =
            if (isError) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 2.dp,
    ) {
        Text(
            message,
            style = MaterialTheme.typography.labelSmall,
            color =
                if (isError) MaterialTheme.colorScheme.onErrorContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
        )
    }
}
