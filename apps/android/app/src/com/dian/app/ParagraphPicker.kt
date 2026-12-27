package com.dian.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.dian.model.Editor

private const val PARAGRAPH_PAGE = 10
private const val PARAGRAPH_PREVIEW_CHARS = 100

@Composable
internal fun ParagraphPicker(
    editor: Editor,
    located: String?,
    selected: String?,
    enabled: Boolean,
    select: (String) -> Unit,
) {
    var page by rememberSaveable(editor.module) { mutableIntStateOf(0) }
    LaunchedEffect(located, editor.token) {
        val index = editor.paragraphs.indexOfFirst { it.id == located }
        if (index >= 0) page = index / PARAGRAPH_PAGE
    }
    editor.paragraphs.drop(page * PARAGRAPH_PAGE).take(PARAGRAPH_PAGE).forEachIndexed {
        index,
        paragraph ->
        val isSelected = selected == paragraph.id
        Surface(
            onClick = { select(paragraph.id) },
            enabled = enabled,
            shape = MaterialTheme.shapes.small,
            color =
                if (isSelected) MaterialTheme.colorScheme.secondaryContainer
                else MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Text(
                (if (isSelected) "✓ " else "") +
                    "段落 ${page * PARAGRAPH_PAGE + index + 1} · " +
                    (paragraph.text?.take(PARAGRAPH_PREVIEW_CHARS) ?: "目标已丢失"),
                Modifier.fillMaxWidth().padding(AppSpace.small),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    if (editor.paragraphs.isNotEmpty()) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { page-- }, enabled = page > 0) { Text("上一页段落") }
            Text("${editor.paragraphs.size} 个段落目标", style = MaterialTheme.typography.labelMedium)
            TextButton(
                onClick = { page++ },
                enabled = (page + 1) * PARAGRAPH_PAGE < editor.paragraphs.size,
            ) {
                Text("下一页段落")
            }
        }
    }
}
