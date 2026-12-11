package dev.fandiidnaf.depforge.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import dev.fandiidnaf.depforge.catalog.VersionCatalogEngine
import dev.fandiidnaf.depforge.model.FileChangePreview
import dev.fandiidnaf.depforge.service.DepForgeProjectService
import dev.fandiidnaf.depforge.writer.BuildScriptWriter
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.File
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListSelectionModel

private data class OrganizerFileItem(
    val label: String,
    val preview: FileChangePreview?,
    val needsFormatting: Boolean
)

class FormatAndOrganizePanel(
    private val project: Project,
    private val service: DepForgeProjectService,
    private val onAfterOrganized: () -> Unit
) : JPanel(BorderLayout(6, 6)) {

    private val includeCatalogCheckbox = JBCheckBox("libs.versions.toml", true)
    private val includeBuildScriptsCheckbox = JBCheckBox("build.gradle(.kts)", true)
    private val refreshButton = JButton(AllIcons.Actions.Refresh).apply {
        toolTipText = "Rescan files"
    }
    private val statusLabel = JBLabel("").apply {
        foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
        font = font.deriveFont((font.size2D - 1f).coerceAtLeast(11f))
    }

    private val filesModel = DefaultListModel<OrganizerFileItem>()
    private val filesList = JBList(filesModel)
    private val organizeButton = JButton("Preview & Sort A–Z")

    init {
        border = JBUI.Borders.empty(8)

        val north = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        val row1 = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply { isOpaque = false }
        row1.add(JBLabel("Sort alphabetically (A–Z):"))
        row1.add(includeCatalogCheckbox)
        row1.add(includeBuildScriptsCheckbox)
        row1.add(refreshButton)
        north.add(row1)

        val statusWrap = JPanel(FlowLayout(FlowLayout.LEFT, 0, 4)).apply {
            isOpaque = false
            add(statusLabel)
        }
        north.add(statusWrap)
        add(north, BorderLayout.NORTH)

        filesList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        filesList.cellRenderer = object : ColoredListCellRenderer<OrganizerFileItem>() {
            override fun customizeCellRenderer(
                list: JList<out OrganizerFileItem>,
                value: OrganizerFileItem?,
                index: Int,
                selected: Boolean,
                hasFocus: Boolean
            ) {
                if (value == null) return
                border = JBUI.Borders.empty(4, 6)
                append(value.label, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                val state = if (value.needsFormatting) "Needs sort" else "Clean"
                append("  · $state", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            }
        }
        add(JBScrollPane(filesList), BorderLayout.CENTER)

        val footer = JPanel(FlowLayout(FlowLayout.RIGHT, 0, 2)).apply { isOpaque = false }
        footer.add(organizeButton)
        add(footer, BorderLayout.SOUTH)

        includeCatalogCheckbox.addActionListener { refreshFilesList() }
        includeBuildScriptsCheckbox.addActionListener { refreshFilesList() }
        refreshButton.addActionListener { refreshFilesList() }
        organizeButton.addActionListener { applyOrganization() }

        refreshFilesList()
    }

    fun refreshFilesList() {
        val snapshot = service.getSnapshot(forceRefresh = true)
        val rootDir = File(snapshot.rootDir)

        filesModel.clear()
        var dirtyCount = 0

        if (includeCatalogCheckbox.isSelected && snapshot.versionCatalogPath != null) {
            val file = File(snapshot.versionCatalogPath)
            if (file.isFile) {
                val orig = file.readText()
                val organized = VersionCatalogEngine.organize(orig)
                val rel = runCatching { file.relativeTo(rootDir).path }.getOrElse { file.name }
                val dirty = organized != orig
                if (dirty) dirtyCount++
                filesModel.addElement(
                    OrganizerFileItem(
                        label = rel,
                        preview = if (dirty) FileChangePreview(rel, file.absolutePath, orig, organized) else null,
                        needsFormatting = dirty
                    )
                )
            }
        }

        if (includeBuildScriptsCheckbox.isSelected) {
            val allMods = listOfNotNull(snapshot.rootBuildFile) + snapshot.modules
            for (mod in allMods) {
                val file = File(mod.buildFilePath)
                if (!file.isFile) continue
                val orig = file.readText()
                val organized = BuildScriptWriter.organizeDependencies(orig)
                val rel = runCatching { file.relativeTo(rootDir).path }.getOrElse { file.name }
                val dirty = organized != orig
                if (dirty) dirtyCount++
                filesModel.addElement(
                    OrganizerFileItem(
                        label = rel,
                        preview = if (dirty) FileChangePreview(rel, file.absolutePath, orig, organized) else null,
                        needsFormatting = dirty
                    )
                )
            }
        }

        statusLabel.text = if (dirtyCount > 0) {
            "$dirtyCount file(s) can be sorted A–Z"
        } else {
            "All selected files are already sorted A–Z"
        }
        organizeButton.isEnabled = dirtyCount > 0
    }

    private fun applyOrganization() {
        val previews = (0 until filesModel.size()).mapNotNull { filesModel[it].preview }
        if (previews.isEmpty()) return

        val dialog = DiffPreviewDialog(project, previews, "DepForge — Sort Alphabetically (A–Z)")
        if (dialog.showAndGet()) {
            service.applyChangesAndNotify(previews, "DepForge Sorted Build & Catalog Files")
            refreshFilesList()
            onAfterOrganized()
        }
    }
}
