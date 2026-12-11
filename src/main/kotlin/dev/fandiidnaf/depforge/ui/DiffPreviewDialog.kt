package dev.fandiidnaf.depforge.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import dev.fandiidnaf.depforge.model.FileChangePreview
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Font
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.JSplitPane
import javax.swing.ListSelectionModel

class DiffPreviewDialog(
    project: Project,
    private val changes: List<FileChangePreview>,
    dialogTitle: String = "DepForge — Preview File Changes"
) : DialogWrapper(project) {

    private val fileList = JBList(changes.map {
        if (it.isNewFile) "[NEW] ${it.relativePath}" else it.relativePath
    })
    private val diffPane = JEditorPane("text/html", "")

    init {
        title = dialogTitle
        setOKButtonText("Apply Changes")
        setCancelButtonText("Cancel")
        init()
    }

    override fun createCenterPanel(): JComponent {
        val root = JPanel(BorderLayout(8, 8))
        root.preferredSize = Dimension(880, 520)

        val header = JBLabel("Review exact changes before DepForge writes to your Gradle / Catalog files:")
        header.border = JBUI.Borders.emptyBottom(4)
        root.add(header, BorderLayout.NORTH)

        fileList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        fileList.addListSelectionListener {
            val idx = fileList.selectedIndex
            if (idx in changes.indices) {
                renderDiff(changes[idx])
            }
        }

        diffPane.isEditable = false
        diffPane.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
        diffPane.font = Font(Font.MONOSPACED, Font.PLAIN, 12)

        val split = JSplitPane(
            JSplitPane.HORIZONTAL_SPLIT,
            JBScrollPane(fileList),
            JBScrollPane(diffPane)
        ).apply {
            dividerLocation = 250
            resizeWeight = 0.25
        }
        root.add(split, BorderLayout.CENTER)

        if (changes.isNotEmpty()) {
            fileList.selectedIndex = 0
            renderDiff(changes[0])
        }
        return root
    }

    private fun renderDiff(change: FileChangePreview) {
        val diffHtml = buildUnifiedDiffHtml(change.originalContent, change.updatedContent, change.isNewFile)
        diffPane.text = diffHtml
        diffPane.caretPosition = 0
    }

    private fun buildUnifiedDiffHtml(oldText: String, newText: String, isNew: Boolean): String {
        val oldLines = if (isNew) emptyList() else oldText.lines()
        val newLines = newText.lines()
        val ops = computeLineDiff(oldLines, newLines)

        val isDark = !JBColor.isBright()
        val bgAdd = if (isDark) "#1B3B2B" else "#E6FFEC"
        val fgAdd = if (isDark) "#86EFAC" else "#116329"
        val bgDel = if (isDark) "#451D22" else "#FFEBE9"
        val fgDel = if (isDark) "#FCA5A5" else "#82071E"
        val fgCtx = if (isDark) "#CBD5E1" else "#334155"

        val body = buildString {
            append("<html><body style='font-family: monospace; font-size: 11px; margin: 6px;'>")
            for ((kind, text) in ops) {
                val esc = escapeHtml(text).ifEmpty { "&nbsp;" }
                when (kind) {
                    '+' -> append("<div style='background:$bgAdd;color:$fgAdd;padding:1px 4px;'>+ $esc</div>")
                    '-' -> append("<div style='background:$bgDel;color:$fgDel;padding:1px 4px;'>- $esc</div>")
                    else -> append("<div style='color:$fgCtx;padding:1px 4px;'>&nbsp; $esc</div>")
                }
            }
            append("</body></html>")
        }
        return body
    }

    private fun computeLineDiff(oldLines: List<String>, newLines: List<String>): List<Pair<Char, String>> {
        val n = oldLines.size
        val m = newLines.size
        // Guard for very large files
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

    private fun escapeHtml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace(" ", "&nbsp;")
}
