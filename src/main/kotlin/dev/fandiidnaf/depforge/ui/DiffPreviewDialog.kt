package dev.fandiidnaf.depforge.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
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
        root.preferredSize = Dimension(920, 540)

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
            dividerLocation = 260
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
        diffPane.text = DiffHtmlRenderer.renderSingleFile(change)
        diffPane.caretPosition = 0
    }
}
