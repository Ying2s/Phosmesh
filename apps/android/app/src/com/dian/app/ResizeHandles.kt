package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val TOUCH_TARGET_SIZE = 48.dp
private val VISUAL_KNOB_SIZE = 20.dp

@Composable
internal fun BoxScope.ResizeHandles() {
    listOf(Alignment.CenterEnd to true, Alignment.BottomCenter to false).forEach {
        (alignment, horizontal) ->
        Box(
            modifier =
                Modifier.align(alignment).size(TOUCH_TARGET_SIZE).semantics {
                    contentDescription = if (horizontal) "调整宽度" else "调整高度"
                },
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                border = BorderStroke(2.dp, MaterialTheme.colorScheme.onPrimary),
                shadowElevation = 4.dp,
                modifier = Modifier.size(VISUAL_KNOB_SIZE),
            ) {}
        }
    }
}
