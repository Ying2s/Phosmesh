package com.dian.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.dian.model.FailureKind
import com.dian.model.WorkspaceFailure

internal data class HumanErrorPresentation(
    val code: String,
    val title: String,
    val explanation: String,
    val clipboardReport: String,
)

internal fun buildHumanErrorPresentation(
    notice: String?,
    error: WorkspaceFailure?,
): HumanErrorPresentation {
    val raw = error?.message ?: notice.orEmpty()
    val kind = error?.kind
    val rule = matchKnownErrorRule(raw, kind)
    val code = rule?.first ?: fallbackErrorCode(kind, raw)
    val title = kindTitle(kind)
    val explanation =
        rule?.second
            ?: when {
                raw.isNotBlank() && !looksLikeRawTechnicalMessage(raw) -> raw
                else -> defaultKindExplanation(kind)
            }
    val report = buildString {
        appendLine("[Phosmesh Error Report]")
        appendLine("Code: $code")
        if (kind != null) appendLine("Category: ${kind.name} ($title)")
        appendLine("Summary: $explanation")
        if (raw.isNotBlank()) append("Diagnostic: $raw")
    }
    return HumanErrorPresentation(
        code = code,
        title = title,
        explanation = explanation,
        clipboardReport = report,
    )
}

internal fun copyErrorReportToClipboard(context: Context, presentation: HumanErrorPresentation) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(
        ClipData.newPlainText("Phosmesh Error ${presentation.code}", presentation.clipboardReport)
    )
}

private fun matchKnownErrorRule(raw: String, kind: FailureKind?): Pair<String, String>? {
    val lower = raw.lowercase()
    return KNOWN_ERROR_RULES.firstOrNull { rule -> rule.matches(lower) }?.let { it.code to it.text }
        ?: matchKindSpecificRule(lower, kind)
}

internal data class ErrorTranslationRule(
    val code: String,
    val keywords: List<String>,
    val text: String,
) {
    fun matches(lower: String): Boolean = keywords.all { it in lower }
}

private val KNOWN_ERROR_RULES =
    listOf(
        ErrorTranslationRule(
            code = "PHOS-TREE-001",
            keywords = listOf("theme tree cycle"),
            text = "不能把节点移到自己的下级，这会形成循环。请选择分支外的父节点。",
        ),
        ErrorTranslationRule(
            code = "PHOS-BAK-001",
            keywords = listOf("restore is incomplete"),
            text = "存储异常 · 恢复尚未完成，已阻止写入。请恢复到新文件夹。（restore is incomplete）",
        ),
        ErrorTranslationRule(
            code = "PHOS-SCAN-001",
            keywords = listOf("scan was rejected"),
            text = "数据校验 · 工作区扫描未通过，请检查文档编码和格式后刷新。（scan was rejected）",
        ),
        ErrorTranslationRule(
            code = "PHOS-SAF-001",
            keywords = listOf("授权已失效"),
            text = "存储异常 · 工作区目录授权已失效，请通过系统选择器重新授权。",
        ),
        ErrorTranslationRule(
            code = "PHOS-REL-001",
            keywords = listOf("shared relation", "referenced"),
            text = "部分空白模块仍关联着共享关系（含已从画布隐藏的隐性关系），为保护关系完整性无法直接移入回收站。请先在关系图谱中删除对应关系后再清理。",
        ),
        ErrorTranslationRule(
            code = "PHOS-REC-002",
            keywords = listOf("invalid recycle"),
            text = "回收站操作未通过数据完整性校验，原文件未受影响。建议刷新工作区后重试。",
        ),
        ErrorTranslationRule(
            code = "PHOS-TXN-001",
            keywords = listOf("pending"),
            text = "工作区存在尚未完成的上一次写入记录。请打开菜单执行「恢复检查」后再继续编辑。",
        ),
        ErrorTranslationRule(
            code = "PHOS-SAF-001",
            keywords = listOf("permission"),
            text = "存储异常 · 文件夹读写授权已失效或被系统回收，请重新授权工作区目录。",
        ),
        ErrorTranslationRule(
            code = "PHOS-SAF-002",
            keywords = listOf("provider"),
            text = "当前存储提供方不支持安全独占写入，请选择本机受支持的目录打开工作区。",
        ),
        ErrorTranslationRule(
            code = "PHOS-VER-001",
            keywords = listOf("schema"),
            text = "工作区数据格式版本与当前操作不兼容，请确认是否已完成升级或使用最新版应用打开。",
        ),
        ErrorTranslationRule(
            code = "PHOS-LIM-001",
            keywords = listOf("limit"),
            text = "内容体积或节点数量已超出安全预算上限，请拆分内容或清理后再试。",
        ),
        ErrorTranslationRule(
            code = "PHOS-MRG-001",
            keywords = listOf("conflict"),
            text = "检测到外部修改冲突，为避免覆盖内容已暂停保存，请先完成冲突审阅。",
        ),
        ErrorTranslationRule(
            code = "PHOS-AST-001",
            keywords = listOf("orphan"),
            text = "媒体引用检查发现未决草稿或异常链接，为防误删已停止清理。",
        ),
    )

private fun matchKindSpecificRule(lower: String, kind: FailureKind?): Pair<String, String>? =
    when {
        "stale" in lower || kind == FailureKind.STALE_SESSION ->
            "PHOS-SES-001" to "画布或编辑状态已更新，刚才的操作未写入。请重新选中对象后再试。"
        "restore-incomplete" in lower -> "PHOS-BAK-001" to "此目录存在未完成的备份恢复标记，已阻止写入以保护数据，请重新恢复到新文件夹。"
        "utf-8" in lower || "front matter" in lower -> "PHOS-DOC-001" to "文档编码或头部元数据格式异常，已停止修改原文件。"
        else -> null
    }

private const val RAW_ASCII_RATIO_DIVISOR = 3
private const val MIN_COLON_ASCII_COUNT = 8

private fun looksLikeRawTechnicalMessage(raw: String): Boolean {
    if (raw.isBlank()) return false
    val asciiLetters = raw.count { it in 'a'..'z' || it in 'A'..'Z' }
    return asciiLetters > raw.length / RAW_ASCII_RATIO_DIVISOR ||
        (":" in raw && asciiLetters >= MIN_COLON_ASCII_COUNT)
}

private fun kindTitle(kind: FailureKind?): String =
    when (kind) {
        FailureKind.STORAGE -> "存储异常"
        FailureKind.PROTOCOL -> "数据校验"
        FailureKind.INPUT -> "操作未能执行"
        FailureKind.PENDING -> "存在待恢复事务"
        FailureKind.STALE_SESSION -> "界面状态已过期"
        FailureKind.CLOSED -> "工作区尚未打开"
        null -> "操作提示"
    }

private fun defaultKindExplanation(kind: FailureKind?): String =
    when (kind) {
        FailureKind.STORAGE -> "无法读写工作区文件，请检查存储空间与目录授权后刷新重试。"
        FailureKind.PROTOCOL -> "数据校验未通过。请保留当前文件，刷新画布并核对内容后再试。"
        FailureKind.INPUT -> "输入内容或目标状态不符合当前操作条件，请检查后重试。"
        FailureKind.PENDING -> "检测到未完成的事务记录，请先在菜单中执行「恢复检查」。"
        FailureKind.STALE_SESSION -> "当前视图已落后于最新文件状态，请刷新后重试。"
        FailureKind.CLOSED -> "当前未连接有效工作区，请先返回首页打开工作区。"
        null -> "操作未能完成，请核对当前内容。可复制错误码用于排查。"
    }

private fun fallbackErrorCode(kind: FailureKind?, raw: String): String {
    val prefix =
        when (kind) {
            FailureKind.STORAGE -> "STORE"
            FailureKind.PROTOCOL -> "PROTO"
            FailureKind.INPUT -> "INPUT"
            FailureKind.PENDING -> "PEND"
            FailureKind.STALE_SESSION -> "STALE"
            FailureKind.CLOSED -> "CLOSE"
            null -> "NOTICE"
        }
    val hash = (raw.hashCode().toUInt() % 900u + 100u).toString()
    return "PHOS-$prefix-$hash"
}
