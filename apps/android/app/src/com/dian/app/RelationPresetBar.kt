package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dian.model.CanvasTool
import com.dian.model.LineMode
import com.dian.model.MULTITRACK_GRAPH_SCHEMA
import com.dian.model.PresetKind
import com.dian.model.RelationPreset
import com.dian.model.SEMANTIC_GRAPH_SCHEMA
import com.dian.model.Scene
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.selectRelationPreset

private data class PendingPresetUpgrade(val token: String, val preset: RelationPreset)

@Composable
internal fun RelationPresetStrip(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
) {
    val scene = screen.scene ?: return
    val connecting =
        screen.activeTool == CanvasTool.LINK &&
            screen.interaction.lines.mode == LineMode.CONNECT &&
            !screen.viewing
    if (!connecting) return
    val current = screen.interaction.relationPreset
    val enabled = !screen.busy && !screen.dirty && !screen.reconciliationBlocked
    var customOpen by remember(scene.canvas) { mutableStateOf(false) }
    var upgradeTarget by remember(scene.token) { mutableStateOf<PendingPresetUpgrade?>(null) }

    val choose: (RelationPreset?) -> Unit = { preset ->
        if (preset == null || scene.graphSchema == SEMANTIC_GRAPH_SCHEMA) {
            controller.selectRelationPreset(scene.token, preset)
        } else {
            upgradeTarget = PendingPresetUpgrade(scene.token, preset)
        }
    }

    PresetChipsSurface(
        current = current,
        enabled = enabled,
        onChoose = choose,
        onOpenCustom = { customOpen = true },
    )

    if (customOpen) {
        CustomPresetDialog(
            initial = current?.takeIf { it.kind == PresetKind.CUSTOM }?.custom.orEmpty(),
            dismiss = { customOpen = false },
            confirm = { trimmed ->
                customOpen = false
                choose(RelationPreset(PresetKind.CUSTOM, trimmed))
            },
        )
    }

    upgradeTarget?.let { pending ->
        PresetUpgradeDialog(scene, pending, controller) { upgradeTarget = null }
    }
}

@Composable
private fun PresetChipsSurface(
    current: RelationPreset?,
    enabled: Boolean,
    onChoose: (RelationPreset?) -> Unit,
    onOpenCustom: () -> Unit,
) {
    Surface(
        modifier = Modifier.blockBoardTouch(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = ACTION_BAR_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 2.dp,
    ) {
        Row(
            modifier =
                Modifier.horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PresetChip("普通关联", current == null, enabled) { onChoose(null) }
            for (kind in
                listOf(
                    PresetKind.DIRECTED,
                    PresetKind.BIDIRECTIONAL,
                    PresetKind.SUBORDINATE,
                    PresetKind.OPPOSED,
                    PresetKind.WEAK,
                )) {
                PresetChip(kind.label, current?.kind == kind, enabled) {
                    onChoose(RelationPreset(kind))
                }
            }
            val customLabel =
                if (current?.kind == PresetKind.CUSTOM) "自定义 · ${current.label}" else "自定义"
            PresetChip(customLabel, current?.kind == PresetKind.CUSTOM, enabled, onOpenCustom)
        }
    }
}

@Composable
private fun PresetChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        colors = animatedToolChipColors(selected),
        border = null,
        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
    )
}

@Composable
private fun CustomPresetDialog(
    initial: String,
    dismiss: () -> Unit,
    confirm: (String) -> Unit,
) {
    var value by remember(initial) { mutableStateOf(initial) }
    val trimmed = value.trim()
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("自定义关系类型") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    singleLine = true,
                    label = { Text("类型名称（不可为空）") },
                )
                Text(
                    "设置后将用于后续新建连线，不修改已有关系；类型与自由名称互相独立。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = trimmed.isNotEmpty(), onClick = { confirm(trimmed) }) {
                Text("选用类型")
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
private fun PresetUpgradeDialog(
    scene: Scene,
    pending: PendingPresetUpgrade,
    controller: WorkspaceController,
    dismiss: () -> Unit,
) {
    when (val schema = scene.graphSchema ?: 1) {
        1 -> GeometryUpgrade(scene, controller, dismiss)
        2 -> MultitrackUpgradeDialog(controller, dismiss)
        else ->
            if (schema >= MULTITRACK_GRAPH_SCHEMA) {
                AlertDialog(
                    onDismissRequest = dismiss,
                    title = { Text("升级到关系语义格式 7") },
                    text = {
                        Text(
                            "使用「${pending.preset.label}」等语义类型前，需要将整个工作区升级到图谱格式 7。" +
                                "升级后旧版应用将无法打开此工作区，格式升级本身不可撤销；现有连线、名称与路径均会完整保留。"
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                dismiss()
                                controller.selectRelationPreset(
                                    pending.token,
                                    pending.preset,
                                    confirmUpgrade = true,
                                )
                            }
                        ) {
                            Text("确认升级并选用")
                        }
                    },
                    dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
                )
            }
    }
}
