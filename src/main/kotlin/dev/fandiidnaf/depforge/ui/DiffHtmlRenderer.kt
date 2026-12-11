package dev.fandiidnaf.depforge.ui

import com.intellij.ui.JBColor
import dev.fandiidnaf.depforge.model.FileChangePreview

object DiffHtmlRenderer {

    fun renderSingleFile(change: FileChangePreview): String {
        return renderSingleFile(change.originalContent, change.updatedContent, change.isNewFile)
    }

    fun renderSingleFile(oldText: String, newText: String, isNew: Boolean): String {
        val oldLines = if (isNew) emptyList() else oldText.lines()
        val newLines = newText.lines()
        val ops = computeLineDiff(oldLines, newLines)
        val palette = currentPalette()

        return buildString {
            append("<html><body style='font-family: monospace; font-size: 11px; margin: 6px;'>")
            appendDiffOps(this, ops, palette)
            append("</body></html>")
        }
    }

    fun renderMultiFilePreview(changes: List<FileChangePreview>, emptyMessage: String = "Select options to preview generated TOML & Gradle changes."): String {
        if (changes.isEmpty()) {
            return "<html><body style='font-family: sans-serif; font-size: 12px; padding: 12px; color: gray;'>$emptyMessage</body></html>"
        }
        val palette = currentPalette()
        return buildString {
            append("<html><body style='font-family: monospace; font-size: 11px; margin: 6px;'>")
            for (change in changes) {
                val badge = if (change.isNewFile) " [NEW]" else ""
                append("<div style='background:${palette.headerBg};color:${palette.headerFg};padding:4px 8px;margin-top:8px;margin-bottom:4px;font-weight:bold;border-radius:4px;'>${escapeHtml(change.relativePath)}$badge</div>")
                val oldLines = if (change.isNewFile) emptyList() else change.originalContent.lines()
                val newLines = change.updatedContent.lines()
                val ops = computeCompactHunk(computeLineDiff(oldLines, newLines))
                appendDiffOps(this, ops, palette)
            }
            append("</body></html>")
        }
    }

    private fun appendDiffOps(sb: StringBuilder, ops: List<Pair<Char, String>>, palette: DiffPalette) {
        for ((kind, text) in ops) {
            val esc = escapeHtml(text).ifEmpty { "&nbsp;" }
            when (kind) {
                '+' -> sb.append("<div style='background:${palette.addBg};color:${palette.addFg};padding:1px 6px;'>+ $esc</div>")
                '-' -> sb.append("<div style='background:${palette.delBg};color:${palette.delFg};padding:1px 6px;'>- $esc</div>")
                '…' -> sb.append("<div style='color:${palette.ctxFg};padding:2px 6px;font-style:italic;'>  $esc</div>")
                else -> sb.append("<div style='color:${palette.ctxFg};padding:1px 6px;'>&nbsp; $esc</div>")
            }
        }
    }

    private fun computeCompactHunk(ops: List<Pair<Char, String>>, context: Int = 2): List<Pair<Char, String>> {
        val changedIndices = ops.indices.filter { ops[it].first != ' ' }
        if (changedIndices.isEmpty()) return ops.take(25)
        val keep = BooleanArray(ops.size)
        for (idx in changedIndices) {
            val from = maxOf(0, idx - context)
            val to = minOf(ops.lastIndex, idx + context)
            for (k in from..to) keep[k] = true
        }
        val compact = mutableListOf<Pair<Char, String>>()
        var skipping = false
        for (i in ops.indices) {
            if (keep[i]) {
                skipping = false
                compact.add(ops[i])
            } else if (!skipping) {
                skipping = true
                compact.add('…' to "···")
            }
        }
        return compact
    }

    private fun computeLineDiff(oldLines: List<String>, newLines: List<String>): List<Pair<Char, String>> {
        val n = oldLines.size
        val m = newLines.size
        if (n * m > 250_000) {
            return newLines.map { '+' to it }
        }
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (oldLines[i] == newLines[j]) {
                    1 + dp[i + 1][j + 1]
                } else {
                    maxOf(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }
        val out = mutableListOf<Pair<Char, String>>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            if (oldLines[i] == newLines[j]) {
                out.add(' ' to oldLines[i])
                i++
                j++
            } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                out.add('-' to oldLines[i])
                i++
            } else {
                out.add('+' to newLines[j])
                j++
            }
        }
        while (i < n) out.add('-' to oldLines[i++])
        while (j < m) out.add('+' to newLines[j++])
        return out
    }

    private data class DiffPalette(
        val addBg: String,
        val addFg: String,
        val delBg: String,
        val delFg: String,
        val ctxFg: String,
        val headerBg: String,
        val headerFg: String
    )

    private fun currentPalette(): DiffPalette {
        val isDark = !JBColor.isBright()
        return if (isDark) {
            DiffPalette("#1B3B2B", "#86EFAC", "#451D22", "#FCA5A5", "#CBD5E1", "#2B3240", "#E2E8F0")
        } else {
            DiffPalette("#E6FFEC", "#116329", "#FFEBE9", "#82071E", "#334155", "#E2E8F0", "#0F172A")
        }
    }

    private fun escapeHtml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace(" ", "&nbsp;")
}
