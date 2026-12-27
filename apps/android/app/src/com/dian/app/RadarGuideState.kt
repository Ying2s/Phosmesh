package com.dian.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.dian.model.CanvasTool
import com.dian.model.LayoutStatus
import com.dian.model.LineMode
import com.dian.model.ScheduleStatus
import com.dian.model.WorkspaceScreen
import kotlinx.coroutines.delay

internal const val GUIDE_GRID_MORPH_MS = 480
private const val GUIDE_SINGLE_HOLD_MS = 2400L
private const val GUIDE_MOOD_HOLD_MS = 1550L
private const val GUIDE_POKE_HOLD_MS = 3200L
private const val GUIDE_IDLE_DELAY_MS = 20_000L
private const val GUIDE_BLINK_OPEN_MS = 560L
private const val GUIDE_BLINK_SHUT_MS = 240L
private const val GUIDE_BLINK_END_MS = 820L
private const val GUIDE_EXIT_MS = 260
private const val GUIDE_BLINK_MORPH_MS = 160
private const val GUIDE_ORIGIN_EMPTY_RATE = 2.2f

internal data class RadarGuideSpec(
    val key: String,
    val toolKey: String,
    val text: String,
    val persistentStep: Boolean,
    val stepIndex: Int = 1,
    val announcesOutcome: Boolean = false,
)

internal data class RadarBubbleFrame(
    val key: String,
    val word: RasterizedLedWord,
    val description: String,
    val playful: Boolean = false,
    val morphDurationMs: Int = GUIDE_GRID_MORPH_MS,
    val announcesOutcome: Boolean = false,
)

internal class RadarGuideState(
    val displayedFrame: RadarBubbleFrame?,
    val progress: Float,
    val onBubbleTap: () -> Unit,
    val onPoke: () -> Unit,
    val onOriginFocused: () -> Unit,
) {
    val originCircleAlpha: Float
        get() = (1f - progress * GUIDE_ORIGIN_EMPTY_RATE).coerceIn(0f, 1f)
}

private data class RadarMoodPayload(
    val id: Int,
    val pattern: RadarMoodPattern,
    val holdMs: Long,
    val cycleOnTap: Boolean,
)

private data class SceneFeedbackMetrics(
    val canvas: String?,
    val nodes: Int,
    val edges: Int,
    val doneSchedules: Int,
    val arranging: Boolean,
) {
    fun completionMoodSince(previous: SceneFeedbackMetrics?): RadarMoodPattern? {
        if (previous == null || previous.canvas != canvas || canvas == null) return null
        return when {
            previous.arranging && !arranging -> RadarMoodPattern.CHECK
            doneSchedules > previous.doneSchedules -> RadarMoodPattern.HEART
            edges > previous.edges -> RadarMoodPattern.CHECK
            nodes > previous.nodes -> RadarMoodPattern.STAR
            else -> null
        }
    }
}

private class RadarGuideController {
    var displayed by mutableStateOf<RadarBubbleFrame?>(null)
    var dismissedToolKey by mutableStateOf<String?>(null)
    var lastStep by mutableStateOf<Pair<String, Int>?>(null)
    var mood by mutableStateOf<RadarMoodPayload?>(null)
    var idleFrame by mutableStateOf<RadarBubbleFrame?>(null)
    var moodCounter by mutableIntStateOf(0)
    private var pokeCursor by mutableIntStateOf(0)

    fun pushMood(pattern: RadarMoodPattern, holdMs: Long, cycleOnTap: Boolean = false) {
        moodCounter += 1
        idleFrame = null
        mood = RadarMoodPayload(moodCounter, pattern, holdMs, cycleOnTap)
    }

    fun poke() {
        val pattern = PLAYFUL_MOOD_CYCLE[pokeCursor % PLAYFUL_MOOD_CYCLE.size]
        pokeCursor = (pokeCursor + 1) % PLAYFUL_MOOD_CYCLE.size
        pushMood(pattern, GUIDE_POKE_HOLD_MS, cycleOnTap = true)
    }

    fun onBubbleTap(activeSpecKey: String?) {
        val currentMood = mood
        when {
            currentMood != null && currentMood.cycleOnTap -> poke()
            currentMood != null -> mood = null
            idleFrame != null -> poke()
            else -> dismissedToolKey = activeSpecKey
        }
    }

    fun resolveTarget(suppressed: Boolean, activeToolFrame: RadarBubbleFrame?): RadarBubbleFrame? =
        when {
            suppressed -> null
            activeToolFrame != null -> activeToolFrame
            mood != null ->
                mood?.let {
                    RadarBubbleFrame(
                        key = "mood_${it.id}_${it.pattern.name}",
                        word = it.pattern.toLedWord(),
                        description = it.pattern.label,
                        playful = true,
                    )
                }
            else -> idleFrame
        }
}

internal fun resolveRadarGuideSpec(screen: WorkspaceScreen): RadarGuideSpec? {
    val lines = screen.interaction.lines
    val box = screen.interaction.boxSelection
    return when {
        screen.interaction.branch != null ->
            RadarGuideSpec("branch_confirm", "COLLAPSE", "再点展开", true)
        screen.interaction.branchBlocked ->
            RadarGuideSpec("branch_blocked", "COLLAPSE", "换个位置", false)
        screen.layoutStatus == LayoutStatus.RUNNING ->
            RadarGuideSpec("arrange", "ARRANGE", "整理布局中", persistentStep = true, stepIndex = 1)
        screen.activeTool == CanvasTool.LINK ->
            resolveLinkGuideSpec(
                lines.mode,
                screen.interaction.linkStart != null,
                lines.control != null,
                lines.freeStart != null,
                screen.interaction.feedback,
            )
        box != null && screen.activeTool == null ->
            RadarGuideSpec(
                "multi_${box.size}",
                "DELETE_BOX",
                if (box.isEmpty()) "拖框选中" else "已选${box.size}点",
                true,
                stepIndex = 1,
            )
        screen.activeTool == CanvasTool.DELETE -> resolveDeleteGuideSpec(box)
        screen.activeTool == CanvasTool.RESIZE ->
            if (screen.selectedNode == null) {
                RadarGuideSpec("resize_1", "RESIZE", "点选节点", true, stepIndex = 1)
            } else {
                RadarGuideSpec("resize_2", "RESIZE", "拖柄调大小", true, stepIndex = 2)
            }
        else -> screen.activeTool?.let(::resolveSingleStepGuideSpec)
    }
}

private fun resolveSingleStepGuideSpec(tool: CanvasTool): RadarGuideSpec? =
    when (tool) {
        CanvasTool.NEW -> RadarGuideSpec("new", "NEW", "点空白新建", persistentStep = false)
        CanvasTool.CHILD -> RadarGuideSpec("child", "CHILD", "点父点生子", persistentStep = false)
        CanvasTool.BROWSE -> RadarGuideSpec("browse", "BROWSE", "拖移缩放", persistentStep = false)
        CanvasTool.COLLAPSE ->
            RadarGuideSpec("collapse", "COLLAPSE", "点选折展", persistentStep = false)
        CanvasTool.REFERENCE -> RadarGuideSpec("ref", "REFERENCE", "点选引用", persistentStep = false)
        CanvasTool.SUBCANVAS -> RadarGuideSpec("sub", "SUBCANVAS", "点进子画布", persistentStep = false)
        CanvasTool.ARRANGE -> RadarGuideSpec("arrange", "ARRANGE", "整理布局中", persistentStep = false)
        CanvasTool.LINK,
        CanvasTool.DELETE,
        CanvasTool.RESIZE -> null
    }

private fun resolveLinkGuideSpec(
    mode: LineMode,
    hasSource: Boolean,
    hasControl: Boolean,
    hasFreeStart: Boolean,
    feedback: String?,
): RadarGuideSpec =
    when (mode) {
        LineMode.CONNECT ->
            when {
                hasSource -> RadarGuideSpec("link_2", "LINK_CONNECT", "点终点", true, stepIndex = 2)
                feedback == null -> RadarGuideSpec("link_1", "LINK_CONNECT", "点起点", true)
                else ->
                    RadarGuideSpec(
                        "link_result_$feedback",
                        "LINK_RESULT",
                        feedback,
                        persistentStep = false,
                        announcesOutcome = true,
                    )
            }
        LineMode.CURVE ->
            if (!hasControl) RadarGuideSpec("curve_1", "LINK_CURVE", "点线加点", true, stepIndex = 1)
            else RadarGuideSpec("curve_2", "LINK_CURVE", "拖柄调弯", true, stepIndex = 2)
        LineMode.FREE ->
            if (!hasFreeStart) RadarGuideSpec("free_1", "LINK_FREE", "点起点", true, stepIndex = 1)
            else RadarGuideSpec("free_2", "LINK_FREE", "点终点", true, stepIndex = 2)
    }

private fun resolveDeleteGuideSpec(boxSelection: Set<String>?): RadarGuideSpec =
    when {
        boxSelection == null -> RadarGuideSpec("del_tap", "DELETE_TAP", "点选即删", false)
        boxSelection.isEmpty() -> RadarGuideSpec("box_1", "DELETE_BOX", "拖框选中", true, stepIndex = 1)
        else ->
            RadarGuideSpec(
                "box_2_${boxSelection.size}",
                "DELETE_BOX",
                "已选${boxSelection.size}点",
                true,
                stepIndex = 2,
            )
    }

@Composable
internal fun rememberRadarGuideState(
    screen: WorkspaceScreen,
    viewport: BoardViewport,
    suppressed: Boolean,
): RadarGuideState {
    val context = LocalContext.current
    val spec = resolveRadarGuideSpec(screen)
    val reducedMotion = remember(context, spec?.key) { isReducedMotionEnabled(context) }
    val morph = remember { Animatable(0f) }
    val holder = remember { RadarGuideController() }
    RadarSceneCompletionWatcher(screen) { pattern ->
        if (!suppressed) holder.pushMood(pattern, GUIDE_MOOD_HOLD_MS)
    }
    val activeToolFrame = syncToolGuideStep(spec, holder)
    RadarMoodDecayEffect(holder, suppressed)
    RadarIdleBlinkEffect(
        enabled = !suppressed && !reducedMotion && activeToolFrame == null && holder.mood == null,
        activityKey =
            listOf(
                screen.scene?.token,
                screen.selectedNode,
                screen.activeTool,
                viewport.panOffset,
                viewport.zoom,
                holder.moodCounter,
            ),
        onFrame = { holder.idleFrame = it },
    )
    val targetFrame = holder.resolveTarget(suppressed, activeToolFrame)
    val singleHoldMs =
        if (activeToolFrame != null && spec?.persistentStep == false) GUIDE_SINGLE_HOLD_MS else null
    RadarBubbleVisibilityEffect(targetFrame, singleHoldMs, morph, holder, spec?.key)
    return RadarGuideState(
        displayedFrame = holder.displayed,
        progress = morph.value,
        onBubbleTap = { holder.onBubbleTap(spec?.key) },
        onPoke = holder::poke,
        onOriginFocused = { holder.pushMood(RadarMoodPattern.SMILE, GUIDE_MOOD_HOLD_MS) },
    )
}

@Composable
private fun syncToolGuideStep(
    spec: RadarGuideSpec?,
    holder: RadarGuideController,
): RadarBubbleFrame? {
    LaunchedEffect(spec?.key) {
        val last = holder.lastStep
        val cycleCompleted =
            spec != null &&
                (spec.persistentStep && spec.toolKey != "LINK_CONNECT") &&
                spec.stepIndex == 1 &&
                last?.first == spec.toolKey &&
                last.second >= 2
        if (spec == null) {
            holder.lastStep = null
            holder.dismissedToolKey = null
        } else if (cycleCompleted) {
            holder.dismissedToolKey = spec.key
            holder.lastStep = null
            holder.pushMood(RadarMoodPattern.CHECK, GUIDE_MOOD_HOLD_MS)
        } else {
            holder.dismissedToolKey = null
            if (spec.persistentStep) holder.lastStep = spec.toolKey to spec.stepIndex
        }
    }
    if (spec == null || holder.dismissedToolKey == spec.key) return null
    return remember(spec.key) {
        val word =
            when {
                !spec.announcesOutcome -> rasterizeDotMatrixText(spec.text)
                spec.text == "连线已保存" -> RadarMoodPattern.CHECK.toLedWord()
                else -> rasterizeDotMatrixText(spec.text.substringBefore('，'))
            }
        RadarBubbleFrame(
            key = "tool_${spec.key}",
            word = word,
            description = spec.text,
            announcesOutcome = spec.announcesOutcome,
        )
    }
}

@Composable
private fun RadarMoodDecayEffect(holder: RadarGuideController, suppressed: Boolean) {
    LaunchedEffect(holder.mood?.id, suppressed) {
        val current = holder.mood ?: return@LaunchedEffect
        if (suppressed) {
            holder.mood = null
            return@LaunchedEffect
        }
        delay(current.holdMs)
        if (holder.mood?.id == current.id) holder.mood = null
    }
}

@Composable
private fun RadarSceneCompletionWatcher(
    screen: WorkspaceScreen,
    onCompleted: (RadarMoodPattern) -> Unit,
) {
    var previous by remember { mutableStateOf<SceneFeedbackMetrics?>(null) }
    val scene = screen.scene
    val current =
        if (scene == null) {
            SceneFeedbackMetrics(null, 0, 0, 0, arranging = false)
        } else {
            val done =
                scene.nodes.count {
                    it.schedule == ScheduleStatus.TODO_COMPLETE ||
                        it.schedule == ScheduleStatus.APPOINTMENT_COMPLETE
                }
            val totalEdges = scene.relations.size + scene.parents.size + scene.timechain.size
            SceneFeedbackMetrics(
                canvas = scene.canvas,
                nodes = scene.nodes.size,
                edges = totalEdges,
                doneSchedules = done,
                arranging = screen.layoutStatus == LayoutStatus.RUNNING,
            )
        }
    LaunchedEffect(current) {
        val prev = previous
        previous = current
        current.completionMoodSince(prev)?.let(onCompleted)
    }
}

@Composable
private fun RadarIdleBlinkEffect(
    enabled: Boolean,
    activityKey: List<Any?>,
    onFrame: (RadarBubbleFrame?) -> Unit,
) {
    LaunchedEffect(enabled, activityKey) {
        onFrame(null)
        if (!enabled) return@LaunchedEffect
        delay(GUIDE_IDLE_DELAY_MS)
        onFrame(
            RadarBubbleFrame(
                key = "idle_open_1",
                word = RadarMoodPattern.BLINK_OPEN.toLedWord(),
                description = RadarMoodPattern.BLINK_OPEN.label,
                playful = true,
            )
        )
        delay(GUIDE_BLINK_OPEN_MS)
        onFrame(
            RadarBubbleFrame(
                key = "idle_shut",
                word = RadarMoodPattern.BLINK_CLOSED.toLedWord(),
                description = RadarMoodPattern.BLINK_CLOSED.label,
                playful = true,
                morphDurationMs = GUIDE_BLINK_MORPH_MS,
            )
        )
        delay(GUIDE_BLINK_SHUT_MS)
        onFrame(
            RadarBubbleFrame(
                key = "idle_open_2",
                word = RadarMoodPattern.BLINK_OPEN.toLedWord(),
                description = RadarMoodPattern.BLINK_OPEN.label,
                playful = true,
                morphDurationMs = GUIDE_BLINK_MORPH_MS,
            )
        )
        delay(GUIDE_BLINK_END_MS)
        onFrame(null)
    }
}

@Composable
private fun RadarBubbleVisibilityEffect(
    targetFrame: RadarBubbleFrame?,
    holdToolSingleMs: Long?,
    morph: Animatable<Float, *>,
    holder: RadarGuideController,
    specKey: String?,
) {
    LaunchedEffect(targetFrame?.key, holdToolSingleMs) {
        if (targetFrame == null) {
            morph.animateTo(0f, tween(GUIDE_EXIT_MS))
            holder.displayed = null
            return@LaunchedEffect
        }
        holder.displayed = targetFrame
        morph.animateTo(
            1f,
            spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMedium,
            ),
        )
        if (holdToolSingleMs != null) {
            delay(holdToolSingleMs)
            morph.animateTo(0f, tween(GUIDE_EXIT_MS))
            holder.dismissedToolKey = specKey
            holder.displayed = null
        }
    }
}
