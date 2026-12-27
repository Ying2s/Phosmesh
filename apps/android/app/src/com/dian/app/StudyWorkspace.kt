package com.dian.app

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.core.net.toUri
import com.dian.model.CanvasTool
import com.dian.model.LayoutPoint
import com.dian.model.NoteLink
import com.dian.model.NoteLinkTarget
import com.dian.model.StudyCardInput
import com.dian.model.StudyCardParent
import com.dian.model.StudyCardPlacement
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.createStudyCard
import com.dian.model.isFullScreenEditor
import com.dian.model.openCanvasModuleLink

internal class PaperLocation(
    val name: String,
    val target: NoteLinkTarget.Pdf,
    val excerpt: Boolean = false,
    val editorToken: String? = null,
    val allowResume: Boolean = !excerpt && target.region == null && target.page <= 1,
) {
    val viewState = PaperReaderState()
    val viewport = PaperViewportState(target.page)
}

internal class StudyReader {
    private var paper by mutableStateOf<PaperLocation?>(null)
    private var editorPaper by mutableStateOf<PaperLocation?>(null)
    var modulePane by mutableStateOf(false)
    var fullPaper by mutableStateOf(false)
    var pasteAt by mutableStateOf<LayoutPoint?>(null)
    var board: StudyBoard? = null
    var activeDrag by mutableStateOf<PaperDragSession?>(null)

    var lastDropCommitted by mutableStateOf<Boolean?>(null)
        private set

    fun startExcerptDrag(session: PaperDragSession) {
        lastDropCommitted = null
        updateExcerptDrag(session, session.fingerInRoot)
        activeDrag = session
    }

    fun updateExcerptDrag(session: PaperDragSession, rootFinger: Offset) {
        session.fingerInRoot = rootFinger
        session.overCanvas = board?.contains(rootFinger) == true
    }

    fun finishExcerptDrag(session: PaperDragSession, commit: Boolean) {
        if (activeDrag !== session) return
        lastDropCommitted = commit && session.overCanvas
        activeDrag = null
        if (commit) session.onDrop(session.fingerInRoot)
    }

    fun openPaper(
        name: String,
        target: NoteLinkTarget.Pdf,
        excerpt: Boolean = false,
        editorToken: String? = null,
    ) {
        val location = PaperLocation(name, target, excerpt, editorToken)
        if (editorToken != null) editorPaper = location
        else {
            paper = location
            fullPaper = false
            modulePane = false
        }
    }

    fun visiblePaper(editorToken: String?): PaperLocation? =
        if (editorToken == null) paper else editorPaper?.takeIf { it.editorToken == editorToken }

    fun closePaper(location: PaperLocation) {
        if (paper === location || editorPaper === location) activeDrag = null
        if (paper === location) paper = null
        if (editorPaper === location) editorPaper = null
    }

    fun openPaperExcerpt(screen: WorkspaceScreen, occurrence: String): Boolean {
        val scene = screen.scene?.takeIf { screen.canOpenPaperExcerpt() }
        val link =
            scene
                ?.nodes
                ?.find { it.id == occurrence }
                ?.let { scene.previews[it.module] }
                ?.takeIf { it.paperExcerpt != null }
                ?.link ?: return false
        val pdf = link.target as? NoteLinkTarget.Pdf
        if (pdf != null) openPaper(link.label, pdf, excerpt = true)
        return pdf != null
    }
}

internal fun WorkspaceScreen.canOpenPaperExcerpt(): Boolean =
    !busy &&
        !dirty &&
        !reconciliationBlocked &&
        !recycleOverlay &&
        review == null &&
        interaction.boxSelection == null &&
        (activeTool == null || activeTool == CanvasTool.BROWSE)

internal val LocalStudyReader = staticCompositionLocalOf { StudyReader() }

@Composable
internal fun StudyWorkspace(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    wide: Boolean,
    canvasActive: Boolean,
    content: @Composable () -> Unit,
) {
    val scene = screen.scene
    val reader = remember(scene?.workspace, scene?.canvas) { StudyReader() }
    val fullEditorToken = screen.editor?.token?.takeIf { screen.isFullScreenEditor() }
    val paper = reader.visiblePaper(fullEditorToken)
    val split = wide && !reader.fullPaper && canvasActive
    LaunchedEffect(split) { if (!split) reader.activeDrag = null }
    CompositionLocalProvider(LocalStudyReader provides reader) {
        BackHandler(paper != null) { paper?.let(reader::closePaper) }
        reader.pasteAt?.let { point ->
            LinkCardDialog({ reader.pasteAt = null }) { input ->
                reader.pasteAt = null
                val canvas = scene?.canvas ?: return@LinkCardDialog
                val placement = buildQuickNodePlacement(controller, screen, scene)
                controller.createStudyCard(
                    StudyCardInput.Link(input),
                    StudyCardPlacement(
                        scene.workspace,
                        canvas,
                        placement.event,
                        placement.track,
                        placement.schedule,
                        point,
                    ),
                )
            }
        }
        if (paper == null) content()
        else
            Box(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) {
                        PaperReaderPanel(paper, screen, controller, split, wide && canvasActive)
                    }
                    if (split)
                        Box(Modifier.weight(1f)) {
                            content()
                        }
                }
                PaperDragParticleOverlay(reader.activeDrag, screen.interaction.style.color)
                PaperDragHapticEffect(reader)
            }
    }
}

@Composable
private fun PaperDragHapticEffect(reader: StudyReader) {
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    val session = reader.activeDrag
    var hadSession by remember { mutableStateOf(false) }
    var lastHoveredParent by remember(session) { mutableStateOf<StudyCardParent?>(null) }
    LaunchedEffect(session) {
        if (session != null) {
            hadSession = true
            feedback.pulseFeedback(view, HapticStyle.LIGHT_TICK)
        } else if (hadSession) {
            hadSession = false
            val style =
                if (reader.lastDropCommitted == true) HapticStyle.DOUBLE_CONFIRM
                else HapticStyle.SOFT_THUD
            feedback.pulseFeedback(view, style)
        }
    }
    val finger = session?.fingerInRoot
    val overCanvas = session?.overCanvas == true
    val hoveredParent =
        if (session != null && overCanvas && finger != null) {
            reader.board?.excerptDrop(finger)?.parent
        } else {
            null
        }
    LaunchedEffect(session, hoveredParent) {
        if (session != null && hoveredParent != lastHoveredParent) {
            lastHoveredParent = hoveredParent
            feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
        }
    }
}

internal data class StudyCardDropTarget(
    val point: LayoutPoint? = null,
    val parent: StudyCardParent? = null,
)

@Composable
internal fun studyCardSubmit(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
): (StudyCardInput, StudyCardDropTarget?) -> Unit {
    val reader = LocalStudyReader.current
    return submit@{ input, target ->
        val scene = screen.scene ?: return@submit
        val canvas = scene.canvas ?: return@submit
        val placement = buildQuickNodePlacement(controller, screen, scene)
        controller.createStudyCard(
            input,
            StudyCardPlacement(
                scene.workspace,
                canvas,
                placement.event,
                placement.track,
                placement.schedule,
                target?.point,
                target?.parent,
            ),
        ) { pdfTarget ->
            if (input is StudyCardInput.Import) reader.openPaper(input.name, pdfTarget)
        }
    }
}

internal enum class LinkOpening {
    AUTO,
    SINGLE,
    SIDE,
}

internal fun linkPreference(context: Context, web: Boolean): LinkOpening {
    val saved =
        context
            .getSharedPreferences("link_opening", Context.MODE_PRIVATE)
            .getString(if (web) "web" else "module", null)
    return LinkOpening.entries.firstOrNull { it.name == saved } ?: LinkOpening.AUTO
}

@Composable
internal fun cardLinkClick(
    link: NoteLink,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    excerpt: Boolean = false,
): () -> Unit {
    val reader = LocalStudyReader.current
    val context = LocalContext.current
    val host = LocalMediaHost.current
    val wide =
        androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width /
            LocalDensity.current.density >= 600
    return {
        if (!screen.dirty && !screen.busy) {
            when (val target = link.target) {
                is NoteLinkTarget.Pdf -> reader.openPaper(link.label, target, excerpt)
                is NoteLinkTarget.Module -> {
                    val mode = linkPreference(context, false)
                    reader.modulePane = wide && mode != LinkOpening.SINGLE
                    controller.openCanvasModuleLink(target)
                }
                is NoteLinkTarget.External ->
                    openWebLink(context, target.url, wide, host.onDialogError)
                else -> host.onDialogError("此卡片的链接无法打开")
            }
        }
    }
}

private fun openWebLink(context: Context, url: String, wide: Boolean, error: (String) -> Unit) {
    val mode = linkPreference(context, true)
    val adjacent = mode == LinkOpening.SIDE || (wide && mode == LinkOpening.AUTO)
    val intent =
        Intent(Intent.ACTION_VIEW, url.toUri().normalizeScheme())
            .addCategory(Intent.CATEGORY_BROWSABLE)
    if (adjacent)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
    try {
        context.startActivity(intent)
    } catch (failure: android.content.ActivityNotFoundException) {
        error("未找到浏览器：${failure.message}")
    } catch (failure: SecurityException) {
        error("无法打开网址：${failure.message}")
    }
}

@Composable
internal fun LinkedCanvasPreview(screen: WorkspaceScreen, controller: WorkspaceController) {
    Box(Modifier.fillMaxSize()) {
        CanvasPanel(screen.copy(editor = null, draft = null, busy = true), controller) {}
        // Keep the source visible while the editor owns the active edit session.
        Box(Modifier.fillMaxSize().blockBoardTouch().clearAndSetSemantics {})
    }
}
