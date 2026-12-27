package com.dian.app

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.dian.model.FocusHint
import com.dian.model.FocusSide
import com.dian.model.FocusTarget
import com.dian.model.RelationFocus

private const val COMPACT_WIDTH = 340f
private const val COMPACT_HEIGHT = 220f
private const val HINT_LAYER = 2f
private const val SHORT_ID = 6

@Composable
internal fun BoxScope.RelationFocusHints(viewport: BoardViewport, focus: RelationFocus) {
    val scope = rememberCoroutineScope()
    var chooser by remember(focus, viewport) { mutableStateOf<FocusHint?>(null) }
    val hints by
        remember(focus, viewport) {
            derivedStateOf {
                val size = viewport.size
                val compact =
                    size.width < viewport.density * COMPACT_WIDTH ||
                        size.height < viewport.density * COMPACT_HEIGHT
                focus.hints(
                    viewport.unproject(Offset.Zero),
                    viewport.unproject(Offset(size.width.toFloat(), size.height.toFloat())),
                    compact,
                )
            }
        }
    val locate: (FocusTarget) -> Unit = { target ->
        chooser = null
        viewport.animateFocusTo(target.shape.center, scope)
    }
    val halfWidth = (viewport.size.width / viewport.density / 2).dp
    for (hint in hints) {
        val alignment =
            when (hint.side) {
                FocusSide.TOP -> Alignment.TopCenter
                FocusSide.BOTTOM -> Alignment.BottomCenter
                FocusSide.LEFT -> Alignment.CenterStart
                FocusSide.RIGHT -> Alignment.CenterEnd
            }
        FocusChip(hint, Modifier.align(alignment).zIndex(HINT_LAYER).widthIn(max = halfWidth)) {
            if (hint.targets.size == 1) locate(hint.targets.first()) else chooser = hint
        }
    }
    chooser?.let { TargetChooser(it, locate) { chooser = null } }
}

@Composable
private fun FocusChip(hint: FocusHint, modifier: Modifier, click: () -> Unit) {
    val title = hint.targets.first().title
    val count = hint.targets.size
    val label = if (count == 1) title else "$count 个模块"
    Surface(
        onClick = click,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        shadowElevation = 3.dp,
        modifier =
            modifier.padding(AppSpace.small).widthIn(max = 148.dp).semantics {
                contentDescription = "${hint.side.label}关联 · $label"
            },
    ) {
        Row(
            Modifier.padding(horizontal = AppSpace.medium, vertical = AppSpace.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(hint.side.arrow, style = MaterialTheme.typography.titleMedium)
            Text(
                title,
                Modifier.weight(1f, fill = false).padding(start = AppSpace.tiny),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLarge,
            )
            if (count > 1) Text(" +${count-1}", style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun TargetChooser(hint: FocusHint, locate: (FocusTarget) -> Unit, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("${hint.side.label}关联") },
        text = {
            LazyColumn {
                items(hint.targets, key = { it.id }) { target ->
                    TextButton(onClick = { locate(target) }) {
                        Text("${target.title} · ${target.id.takeLast(SHORT_ID)}")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("取消") } },
    )
}
