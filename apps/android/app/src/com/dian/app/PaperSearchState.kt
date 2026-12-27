package com.dian.app

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal class PaperSearchState {
    var index by mutableStateOf<PaperOcrIndex?>(null)
    var indexing by mutableStateOf(false)
    var indexedPages by mutableIntStateOf(0)
    var open by mutableStateOf(false)
    val input = TextFieldState()
    val query: String
        get() = input.text.toString()

    var searching by mutableStateOf(false)
    var matchedPage by mutableStateOf<Int?>(null)
    var matches by mutableStateOf<List<PaperSearchMatch>>(emptyList())
    var focusedIndex by mutableIntStateOf(0)
    var noMatch by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    private var activeFile: File? = null
    private var requestedQuery: String? = null
    private var requestToken = 0
    private var searchJob: Job? = null

    fun bindFile(file: File?) {
        if (activeFile != file) {
            activeFile = file
            index = null
            closeAndClear()
        }
    }

    fun closeAndClear() {
        open = false
        input.clearText()
        resetResults()
    }

    fun onQueryEdited() {
        if (query.trim() != requestedQuery) resetResults()
    }

    private fun resetResults() {
        searchJob?.cancel()
        searchJob = null
        requestedQuery = null
        requestToken += 1
        searching = false
        matchedPage = null
        matches = emptyList()
        focusedIndex = 0
        noMatch = false
        error = null
    }

    fun runSearch(
        file: File,
        currentPage: Int,
        totalPages: Int,
        scope: CoroutineScope,
        onJumpPage: (Int) -> Unit,
    ) {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || totalPages <= 0) {
            onQueryEdited()
            return
        }
        launchScan(file, trimmed, currentPage, currentPage, totalPages, true, scope, onJumpPage)
    }

    fun step(
        file: File,
        currentPage: Int,
        totalPages: Int,
        forward: Boolean,
        scope: CoroutineScope,
        onJumpPage: (Int) -> Unit,
    ) {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || totalPages <= 0) return
        val sameQuery = trimmed == requestedQuery
        if (sameQuery && stepWithinPage(currentPage, forward)) return
        val startPage =
            if (sameQuery) adjacentPage(currentPage, totalPages, forward) else currentPage
        launchScan(file, trimmed, startPage, currentPage, totalPages, forward, scope, onJumpPage)
    }

    private fun stepWithinPage(currentPage: Int, forward: Boolean): Boolean {
        val nextIdx = focusedIndex + if (forward) 1 else -1
        val canStep = matchedPage == currentPage && nextIdx in matches.indices
        if (canStep) focusedIndex = nextIdx
        return canStep
    }

    private fun adjacentPage(currentPage: Int, totalPages: Int, forward: Boolean): Int =
        when {
            totalPages <= 1 -> 1
            forward -> (currentPage % totalPages) + 1
            currentPage <= 1 -> totalPages
            else -> currentPage - 1
        }

    private fun launchScan(
        file: File,
        trimmed: String,
        startPage: Int,
        currentPage: Int,
        totalPages: Int,
        forward: Boolean,
        scope: CoroutineScope,
        onJumpPage: (Int) -> Unit,
    ) {
        searchJob?.cancel()
        requestedQuery = trimmed
        requestToken += 1
        val token = requestToken
        searching = true
        noMatch = false
        error = null
        searchJob = scope.launch {
            try {
                paperOperation({ msg ->
                    if (token == requestToken && activeFile == file && query.trim() == trimmed) {
                        error = msg
                        matches = emptyList()
                        matchedPage = null
                    }
                }) {
                    val found = findMatchingPage(file, trimmed, startPage, totalPages, forward)
                    if (token == requestToken && activeFile == file && query.trim() == trimmed) {
                        applyResult(found, currentPage, pickLast = !forward, onJumpPage)
                    }
                }
            } finally {
                if (token == requestToken) searching = false
            }
        }
    }

    private suspend fun findMatchingPage(
        file: File,
        query: String,
        startPage: Int,
        totalPages: Int,
        forward: Boolean,
    ): Pair<Int, List<PaperSearchMatch>>? {
        for (offset in 0 until totalPages) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val candidate =
                if (forward) ((startPage - 1 + offset) % totalPages) + 1
                else ((startPage - 1 - offset + totalPages * 2) % totalPages) + 1
            val layer =
                if (supportsPaperTextSelection()) searchPaperPage(file, candidate, query)
                else emptyList()
            val pageHits = layer.ifEmpty { index?.matches(candidate, query).orEmpty() }
            if (pageHits.isNotEmpty()) return candidate to pageHits
        }
        return null
    }

    private fun applyResult(
        found: Pair<Int, List<PaperSearchMatch>>?,
        currentPage: Int,
        pickLast: Boolean,
        onJumpPage: (Int) -> Unit,
    ) {
        if (found == null) {
            matchedPage = null
            matches = emptyList()
            focusedIndex = 0
            noMatch = true
        } else {
            val (page, hits) = found
            matchedPage = page
            matches = hits
            focusedIndex = if (pickLast) hits.lastIndex else 0
            noMatch = false
            if (page != currentPage) onJumpPage(page)
        }
    }
}
