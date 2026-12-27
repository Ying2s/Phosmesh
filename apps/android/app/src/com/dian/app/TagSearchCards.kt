package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dian.model.GroupedSearchLocation
import com.dian.model.GroupedSearchParagraph
import com.dian.model.GroupedTagResult
import com.dian.model.Scene
import com.dian.model.SearchRestoreAnchor
import com.dian.model.SearchTextSpan
import com.dian.model.TagHit

@Composable
internal fun GroupedSearchResultCard(
    scene: Scene,
    group: GroupedTagResult,
    busy: Boolean,
    restoreAnchor: SearchRestoreAnchor? = null,
    onLocate: (TagHit) -> Unit,
    onEdit: (TagHit) -> Unit,
    onRecycle: (String) -> Unit = {},
) {
    var selectedLocationIndex by rememberSaveable(group.module) { mutableIntStateOf(0) }
    var locationsExpanded by rememberSaveable(group.module) { mutableStateOf(false) }
    var paragraphsExpanded by rememberSaveable(group.module) { mutableStateOf(false) }
    SearchRestoreEffect(
        group = group,
        restoreAnchor = restoreAnchor,
        onSelectLocation = { selectedLocationIndex = it },
        onExpandLocations = { locationsExpanded = true },
        onExpandParagraphs = { paragraphsExpanded = true },
    )
    val activeLocation =
        group.locations.getOrNull(selectedLocationIndex.coerceAtLeast(0))
            ?: group.locations.firstOrNull()
    val highlightBg = MaterialTheme.colorScheme.tertiaryContainer
    val highlightFg = MaterialTheme.colorScheme.onTertiaryContainer

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors =
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            Modifier.padding(AppSpace.medium),
            verticalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            SearchResultHeader(scene, group, highlightBg, highlightFg)
            if (group.matchedTags.isNotEmpty()) SearchMatchedTagsRow(scene, group.matchedTags)
            SearchLocationsSection(
                scene = scene,
                locations = group.locations,
                selectedIndex =
                    selectedLocationIndex.coerceIn(0, (group.locations.size - 1).coerceAtLeast(0)),
                expanded = locationsExpanded,
                onSelect = { selectedLocationIndex = it },
                onToggleExpand = { locationsExpanded = !locationsExpanded },
            )
            SearchExcerptBlock(group, highlightBg, highlightFg)
            if (group.paragraphs.size > 1) {
                SearchParagraphsSection(
                    paragraphs = group.paragraphs,
                    activeLocation = activeLocation,
                    expanded = paragraphsExpanded,
                    busy = busy,
                    group = group,
                    highlightBg = highlightBg,
                    highlightFg = highlightFg,
                    onToggleExpand = { paragraphsExpanded = !paragraphsExpanded },
                    onLocate = onLocate,
                    onEdit = onEdit,
                )
            }
            SearchCardActionRow(group, activeLocation, busy, onLocate, onEdit, onRecycle)
        }
    }
}

@Composable
private fun SearchRestoreEffect(
    group: GroupedTagResult,
    restoreAnchor: SearchRestoreAnchor?,
    onSelectLocation: (Int) -> Unit,
    onExpandLocations: () -> Unit,
    onExpandParagraphs: () -> Unit,
) {
    LaunchedEffect(restoreAnchor, group.locations, group.paragraphs) {
        if (restoreAnchor != null && restoreAnchor.module == group.module) {
            val locIdx =
                restoreAnchor.occurrence?.let { occ ->
                    group.locations.indexOfFirst { it.occurrence == occ }
                } ?: -1
            if (locIdx >= 0) {
                onSelectLocation(locIdx)
                if (locIdx > 0 && group.locations.size > 1) onExpandLocations()
            }
            if (restoreAnchor.paragraph != null && group.paragraphs.size > 1) {
                onExpandParagraphs()
            }
        }
    }
}

@Composable
private fun SearchResultHeader(
    scene: Scene,
    group: GroupedTagResult,
    highlightBg: Color,
    highlightFg: Color,
) {
    val module = scene.modules[group.module]
    val rawTitle = module?.title?.trim()
    val title = if (!rawTitle.isNullOrEmpty()) rawTitle else "未命名模块"
    val spans = if (!rawTitle.isNullOrEmpty()) group.titleSpans else emptyList()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        ColorSwatchDot(module?.color ?: "#8BB8A8", size = 14.dp)
        Text(
            text = buildHighlightedText(title, spans, highlightBg, highlightFg),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SearchMatchedTagsRow(scene: Scene, matchedTags: List<String>) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        matchedTags.forEach { tagId ->
            val tag = scene.tags.find { it.id == tagId }
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Row(
                    Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ColorSwatchDot(tag?.color ?: "#8BB8A8", size = 9.dp)
                    Text(tag?.title ?: tagId, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun SearchLocationsSection(
    scene: Scene,
    locations: List<GroupedSearchLocation>,
    selectedIndex: Int,
    expanded: Boolean,
    onSelect: (Int) -> Unit,
    onToggleExpand: () -> Unit,
) {
    if (locations.isEmpty()) {
        Text(
            "未放置到画布",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        Text(
            pathLabel(scene, locations[selectedIndex].path),
            Modifier.weight(1f),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (locations.size > 1) {
            TextButton(
                onClick = onToggleExpand,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(if (expanded) "收起位置" else "${locations.size} 处画布位置")
            }
        }
    }
    if (expanded && locations.size > 1) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            locations.forEachIndexed { index, location ->
                FilterChip(
                    selected = index == selectedIndex,
                    onClick = { onSelect(index) },
                    label = { Text(pathLabel(scene, location.path), maxLines = 1) },
                )
            }
        }
    }
}

@Composable
private fun SearchExcerptBlock(
    group: GroupedTagResult,
    highlightBg: Color,
    highlightFg: Color,
) {
    val rawText =
        group.primaryExcerpt ?: if (group.hasMissingParagraph) "段落目标已丢失，不按相似文本迁移" else return
    val useFriendlyMediaLabel = group.primaryExcerptSpans.isEmpty()
    val displayText =
        if (useFriendlyMediaLabel) simplifyStandaloneMediaExcerpt(rawText) else rawText
    Text(
        text =
            buildHighlightedText(
                displayText,
                if (displayText == rawText) group.primaryExcerptSpans else emptyList(),
                highlightBg,
                highlightFg,
            ),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 4,
        overflow = TextOverflow.Ellipsis,
    )
}

private fun simplifyStandaloneMediaExcerpt(raw: String): String {
    val trimmed = raw.trim()
    val closeBracket = trimmed.indexOf("](")
    val singleImageLine = trimmed.startsWith("![") && trimmed.endsWith(")") && "\n" !in trimmed
    if (!singleImageLine || closeBracket < 2) {
        return raw
    }
    val alt = trimmed.substring(2, closeBracket).trim().ifEmpty { "媒体附件" }
    val path = trimmed.substring(closeBracket + 2, trimmed.length - 1)
    return if (path.startsWith("assets/")) "附件 · $alt" else raw
}

@Composable
private fun SearchParagraphsSection(
    paragraphs: List<GroupedSearchParagraph>,
    activeLocation: GroupedSearchLocation?,
    expanded: Boolean,
    busy: Boolean,
    group: GroupedTagResult,
    highlightBg: Color,
    highlightFg: Color,
    onToggleExpand: () -> Unit,
    onLocate: (TagHit) -> Unit,
    onEdit: (TagHit) -> Unit,
) {
    TextButton(
        onClick = onToggleExpand,
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
    ) {
        Text(if (expanded) "收起命中段落" else "查看全部 ${paragraphs.size} 个命中段落")
    }
    if (!expanded) return
    Column(verticalArrangement = Arrangement.spacedBy(AppSpace.tiny)) {
        paragraphs.forEach { para ->
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(AppSpace.small),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
                ) {
                    Text(
                        text =
                            buildHighlightedText(
                                para.excerpt ?: "段落目标已丢失，不按相似文本迁移",
                                para.excerptSpans,
                                highlightBg,
                                highlightFg,
                            ),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (activeLocation != null) {
                        TextButton(
                            onClick = { onLocate(group.resolveHit(activeLocation, para)) },
                            enabled = !busy,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text("定位")
                        }
                    }
                    TextButton(
                        onClick = { onEdit(group.resolveHit(activeLocation, para)) },
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text("编辑")
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchCardActionRow(
    group: GroupedTagResult,
    activeLocation: GroupedSearchLocation?,
    busy: Boolean,
    onLocate: (TagHit) -> Unit,
    onEdit: (TagHit) -> Unit,
    onRecycle: (String) -> Unit = {},
) {
    Row(horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
        if (activeLocation != null) {
            FilledTonalButton(
                onClick = { onLocate(group.resolveHit(activeLocation)) },
                enabled = !busy,
            ) {
                Text("定位到画布")
            }
            OutlinedButton(
                onClick = { onEdit(group.resolveHit(activeLocation)) },
                enabled = !busy,
            ) {
                Text("编辑正文")
            }
        } else {
            Spacer(Modifier.width(0.dp))
            FilledTonalButton(
                onClick = { onEdit(group.resolveHit(null)) },
                enabled = !busy,
            ) {
                Text(if (group.hasMissingParagraph) "打开模块查看丢失目标" else "打开正文")
            }
            OutlinedButton(onClick = { onRecycle(group.module) }, enabled = !busy) {
                Text("移入回收站")
            }
        }
    }
}

private fun pathLabel(scene: Scene, path: List<String>): String =
    if (path.isEmpty()) "未放置到画布"
    else path.joinToString(" › ") { id -> scene.canvases.singleOrNull { it.id == id }?.title ?: id }

private fun buildHighlightedText(
    text: String,
    spans: List<SearchTextSpan>,
    highlightBg: Color,
    highlightFg: Color,
): AnnotatedString {
    if (spans.isEmpty() || text.isEmpty()) return AnnotatedString(text)
    val totalCodePoints = text.codePointCount(0, text.length)
    return buildAnnotatedString {
        append(text)
        spans.forEach { span ->
            val startCp = span.start.coerceIn(0, totalCodePoints)
            val endCp = span.end.coerceIn(startCp, totalCodePoints)
            if (endCp > startCp) {
                addStyle(
                    SpanStyle(
                        background = highlightBg,
                        color = highlightFg,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    text.offsetByCodePoints(0, startCp),
                    text.offsetByCodePoints(0, endCp),
                )
            }
        }
    }
}
