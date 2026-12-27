package com.dian.devicecheck

import android.content.Context
import android.graphics.PointF
import android.graphics.Rect
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONObject

private const val PULL_UP_DISTANCE_DP = 96f
private const val PLAY_CHECK_TIMEOUT_MS = 10000L
private const val COVER_TAP_Y_FRACTION = 0.12f
private const val BYTES_PER_MB_DOUBLE = 1_048_576.0
private const val MIN_VISIBLE_MB_BYTES = 10_486L

internal class MediaChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val context: Context,
    private val gestures: Gestures,
    private val log: ProbeLog,
) {
    private val manifest =
        JSONObject(File(facts.root, "fixture-media.json").readText(Charsets.UTF_8))
    private val graphSource = facts.graphSource()

    fun run(folder: String) {
        log.check("system picker opens media fixture workspace") {
            openFixture(ui, folder, "DeviceMindmap")
            ui.click("DeviceMindmap")
            awaitCondition("canvas and previews ready") {
                ui.find("RootShared")?.isEnabled == true &&
                    ui.find(WORKSPACE_MENU) == null &&
                    ui.nodes().any { it.isVisibleToUser && it.text?.toString() == "音 1" }
            }
        }
        log.check(
            "first tap on unselected full-bleed cover opens fullscreen viewer",
            ::checkCoverDirectTapOpensViewer,
        )
        log.check(
            "quick edit sheet exposes camera gallery voice and video chips",
            ::checkQuickChips,
        )
        log.check(
            "card voice tap plays first clip via single audio player",
            ::checkCardVoicePlayback,
        )
        log.check(
            "root detail preview shows video rebind prompt and switches audio track cleanly",
            ::checkDetailMediaAndSwitch,
        )
        log.check(
            "guarded orphan audit removes only unreferenced assets and preserves nested shared media",
            ::checkOrphanCleanup,
        )
        log.check("system gallery imports and saves a decodable JPEG with damaged EXIF") {
            ui.awaitText("我的画布")
            ui.click("DeviceMindmap")
            GalleryImportChecks(ui, facts, context).run()
        }
    }

    private fun checkCoverDirectTapOpensViewer() {
        val rootBounds = ui.canvasNodeBounds("RootShared")
        check(ui.find("RootShared")?.isSelected == false)
        // The bottom row can wrap on this short card, with an enlarged touch target for audio.
        gestures.tap(
            PointF(
                rootBounds.exactCenterX(),
                rootBounds.top + rootBounds.height() * COVER_TAP_Y_FRACTION,
            )
        )
        ui.awaitText("系统打开")
        ui.awaitText("关闭")
        ui.click("关闭")
        awaitCondition("fullscreen viewer closed back to canvas") {
            ui.find("系统打开") == null && ui.find("RootShared")?.isEnabled == true
        }
    }

    private fun checkQuickChips() {
        val density = context.resources.displayMetrics.density
        ui.click("RootShared")
        ui.awaitText("上拉展开快捷编辑")
        val handle = ui.bounds("上拉展开快捷编辑")
        gestures.move(
            PointF(handle.exactCenterX(), handle.exactCenterY()),
            PointF(handle.exactCenterX(), handle.exactCenterY() - PULL_UP_DISTANCE_DP * density),
        )
        ui.awaitText("快捷编辑")
        listOf("拍照", "相册", "语音", "视频").forEach { label ->
            ui.scrollTo(label, scrollClass = "android.widget.HorizontalScrollView")
            ui.awaitText(label)
        }
        check(ui.texts().none { it.contains("后续支持") }) {
            "Unexpected legacy disabled media placeholder in QuickEditSheet"
        }
        ui.click("收起")
    }

    private fun checkCardVoicePlayback() {
        val rootBounds = ui.canvasNodeBounds("RootShared")
        var pillCenter: PointF? = null
        awaitCondition("RootShared card displays voice pill", PLAY_CHECK_TIMEOUT_MS) {
            val match =
                ui.nodes().firstOrNull { node ->
                    val label = node.text?.toString() ?: node.contentDescription?.toString() ?: ""
                    val rect = Rect().also(node::getBoundsInScreen)
                    node.isVisibleToUser &&
                        (label.startsWith("音 ") || label.contains("第一段语音")) &&
                        rootBounds.contains(rect.centerX(), rect.centerY())
                }
            if (match != null) {
                val rect = Rect().also(match::getBoundsInScreen)
                pillCenter = PointF(rect.exactCenterX(), rect.exactCenterY())
                true
            } else {
                false
            }
        }
        gestures.tap(checkNotNull(pillCenter))
        awaitCondition("single audio player starts active playback bar", PLAY_CHECK_TIMEOUT_MS) {
            val texts = ui.texts()
            val playing =
                ui.nodes().any {
                    it.isVisibleToUser && it.contentDescription?.toString() == "暂停语音"
                }
            texts.any { it.contains("第一段语音") } && (playing || texts.any { it.contains("/") })
        }
        check(ui.texts().none { it.contains("后续版本上线") }) {
            "Legacy voice Toast message must not exist"
        }
    }

    private fun checkDetailMediaAndSwitch() {
        if (ui.find("编辑") == null) {
            ui.click("RootShared")
        }
        ui.click("编辑")
        ui.awaitText(DETAIL_BACK)
        ui.click("预览")
        ui.scrollTo("missing-clip.mp4", scrollClass = "android.widget.ScrollView")
        ui.awaitText("missing-clip.mp4")
        ui.scrollTo("重新选择视频", scrollClass = "android.widget.ScrollView")
        check(ui.texts().none { it.contains("图片暂不可预览") }) {
            "Shared WebP image failed to decode in preview"
        }
        ui.click("返回画布")

        ui.click("Branch")
        ui.click("编辑")
        ui.awaitText(DETAIL_BACK)
        ui.click("预览")
        ui.scrollTo("播放")
        ui.click("播放")
        awaitCondition("audio player switches to second track", PLAY_CHECK_TIMEOUT_MS) {
            ui.texts().any { it.contains("第二段语音") } &&
                ui.nodes().any {
                    it.isVisibleToUser &&
                        (it.contentDescription?.toString() == "暂停语音" || it.text?.toString() == "暂停")
                }
        }
        ui.nodes()
            .firstOrNull { it.contentDescription?.toString() == "停止播放" }
            ?.let { ui.click("停止播放") }
        ui.click("返回画布")
    }

    private fun checkOrphanCleanup() {
        val protectedPaths =
            listOf(
                manifest.getString("shared_image"),
                manifest.getString("nested_image"),
                manifest.getString("audio1"),
                manifest.getString("audio2"),
                manifest.getString("video_desc"),
                manifest.getString("video_poster"),
            )
        val orphanPaths =
            listOf(manifest.getString("orphan_image"), manifest.getString("orphan_audio"))
        val protectedHashes = protectedPaths.associateWith { sha256(File(facts.root, it)) }

        ui.returnToCanvasList()
        ui.awaitText("我的画布")
        ui.workspaceMenu("媒体清理")
        ui.awaitText("闲置媒体清理")
        ui.awaitText("候选文件 · 2 项（共 ${formatSizeMb(totalOrphanBytes(orphanPaths))}）")
        orphanPaths.forEach { ui.awaitText(it) }
        val visible = ui.texts().joinToString("\n")
        protectedPaths.forEach { path ->
            check(!visible.contains(path)) { "Referenced media leaked as orphan candidate: $path" }
        }
        ui.click("清理所选媒体")
        ui.awaitText("确认清理所选媒体")
        ui.click("确认清理所选媒体")
        awaitCondition("orphan cleanup completion notice") {
            ui.texts().any { it.contains("已安全删除 2 个闲置媒体") }
        }
        orphanPaths.forEach { path ->
            check(!File(facts.root, path).exists()) { "Orphan asset remained after cleanup: $path" }
        }
        protectedPaths.forEach { path ->
            val file = File(facts.root, path)
            check(file.isFile && sha256(file) == protectedHashes[path]) {
                "Protected asset modified or missing after cleanup: $path"
            }
        }
        check(facts.quiet() && facts.graphSource() == graphSource)
    }

    private fun totalOrphanBytes(paths: List<String>): Long = paths.sumOf {
        File(facts.root, it).length()
    }

    private fun formatSizeMb(bytes: Long): String =
        when {
            bytes <= 0L -> "0.00 MB"
            bytes < MIN_VISIBLE_MB_BYTES -> "< 0.01 MB"
            else -> String.format(Locale.US, "%.2f MB", bytes.toDouble() / BYTES_PER_MB_DOUBLE)
        }

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {
            "%02x".format(it)
        }
}
