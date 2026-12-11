package dev.fandiidnaf.depforge.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.ui.JBSplitter
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import dev.fandiidnaf.depforge.catalog.VersionCatalogEngine
import dev.fandiidnaf.depforge.model.FileChangePreview
import dev.fandiidnaf.depforge.model.SortMode
import dev.fandiidnaf.depforge.service.DepForgeProjectService
import dev.fandiidnaf.depforge.settings.DepForgeSettings
import dev.fandiidnaf.depforge.writer.BuildScriptWriter
import java.awt.BorderLayout
import java.awt.Component
import java.awt.FlowLayout
import java.awt.Font
import java.io.File
import javax.swing.BorderFactory
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JEditorPane
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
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
) : JPanel(BorderLayout(8, 8)) {

    private val sortModeCombo = JComboBox(SortMode.entries.toTypedArray()).apply {
        selectedItem = DepForgeSettings.getInstance().state.defaultSortMode
    }
    private val includeCatalogCheckbox = JBCheckBox("Include libs.versions.toml", true)
    private val includeBuildScriptsCheckbox = JBCheckBox("Include build.gradle(.kts)", true)
    private val applyAllButton = JButton("Apply Organization", AllIcons.Actions.Commit)
    private val refreshButton = JButton(AllIcons.Actions.Refresh)
    private val statusBadge = PillBadge("0 files need formatting")

    private val filesModel = DefaultListModel<OrganizerFileItem>()
    private val filesList = JBList(filesModel)
    private val liveDiffPane = JEditorPane("text/html", "").apply {
        isEditable = false
        putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
    }

    init {
        border = JBUI.Borders.empty(8)

        val top = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4))
        top.add(JBLabel("Sorting Style:"))
        top.add(sortModeCombo)
        top.add(includeCatalogCheckbox)
        top.add(includeBuildScriptsCheckbox)
        top.add(statusBadge)
        top.add(applyAllButton)
        top.add(refreshButton)
        add(top, BorderLayout.NORTH)

        filesList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        filesList.cellRenderer = OrganizerFileRenderer()

        val splitter = JBSplitter(false, 0.34f).apply {
            firstComponent = JBScrollPane(filesList)
            secondComponent = JBScrollPane(liveDiffPane)
        }
        add(splitter, BorderLayout.CENTER)

        sortModeCombo.addActionListener { refreshFilesList() }
        includeCatalogCheckbox.addActionListener { refreshFilesList() }
        includeBuildScriptsCheckbox.addActionListener { refreshFilesList() }
        refreshButton.addActionListener { refreshFilesList() }
        filesList.addListSelectionListener {
            if (!it.valueIsAdjusting) renderSelectedFileDiff()
        }
        applyAllButton.addActionListener { applyOrganization() }

        refreshFilesList()
    }

    fun refreshFilesList() {
        val snapshot = service.getSnapshot(forceRefresh = true)
        val rootDir = File(snapshot.rootDir)
        val sortMode = sortModeCombo.selectedItem as? SortMode ?: SortMode.GROUPED_ALPHA

        filesModel.clear()
        var dirtyCount = 0

        if (includeCatalogCheckbox.isSelected && snapshot.versionCatalogPath != null) {
            val file = File(snapshot.versionCatalogPath)
            if (file.isFile) {
                val orig = file.readText()
                val organized = VersionCatalogEngine.organize(orig, sortMode)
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
                val organized = BuildScriptWriter.organizeDependencies(orig, sortMode)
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

        if (dirtyCount > 0) {
            statusBadge.updateStyle("$dirtyCount file(s) need formatting", DepForgeColors.bomBg, DepForgeColors.bomFg)
        } else {
            statusBadge.updateStyle("All files organized", DepForgeColors.googleBg, DepForgeColors.googleFg)
        }
        applyAllButton.isEnabled = dirtyCount > 0

        if (filesModel.size() > 0) {
            val firstDirty = (0 until filesModel.size()).firstOrNull { filesModel[it].needsFormatting } ?: 0
            filesList.selectedIndex = firstDirty
            renderSelectedFileDiff()
        } else {
            liveDiffPane.text = DiffHtmlRenderer.renderMultiFilePreview(emptyList(), "No catalog or build files detected.")
        }
    }

    private fun renderSelectedFileDiff() {
        val item = filesList.selectedValue ?: return
        val preview = item.preview
        if (preview == null) {
            liveDiffPane.text = "<html><body style='font-family:sans-serif;padding:12px;color:#15803D;'><b>${item.label}</b> is already cleanly organized (${(sortModeCombo.selectedItem as? SortMode)?.displayName}).</body></html>"
        } else {
            liveDiffPane.text = DiffHtmlRenderer.renderSingleFile(preview)
            liveDiffPane.caretPosition = 0
        }
    }

    private fun applyOrganization() {
        val previews = (0 until filesModel.size()).mapNotNull { filesModel[it].preview }
        if (previews.isEmpty()) return
        val sortMode = sortModeCombo.selectedItem as? SortMode ?: SortMode.GROUPED_ALPHA

        val dialog = DiffPreviewDialog(project, previews, "DepForge — Organize (${sortMode.displayName})")
        if (dialog.showAndGet()) {
            service.applyChangesAndNotify(previews, "DepForge Organized Build & Catalog Files")
            refreshFilesList()
            onAfterOrganized()
        }
    }

    private class OrganizerFileRenderer : ListCellRenderer<OrganizerFileItem> {
        private val row = JPanel(BorderLayout(6, 0))
        private val nameLabel = JBLabel().apply { font = font.deriveFont(Font.BOLD) }
        private val stateBadge = PillBadge("")

        init {
            row.add(nameLabel, BorderLayout.CENTER)
            row.add(stateBadge, BorderLayout.EAST)
        }

        override fun getListCellRendererComponent(
            list: JList<out OrganizerFileItem>,
            value: OrganizerFileItem?,
            index: Int,
            isSelected: Boolean,
            cellHasFocus: Boolean
        ): Component {
            row.border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, DepForgeColors.cardBorder),
                JBUI.Borders.empty(6, 8)
            )
            row.background = if (isSelected) DepForgeColors.cardSelectedBg else list.background
            nameLabel.foreground = list.foreground
            if (value != null) {
                nameLabel.text = value.label
                if (value.needsFormatting) {
                    stateBadge.updateStyle("Needs Sort", DepForgeColors.bomBg, DepForgeColors.bomFg)
                } else {
                    stateBadge.updateStyle("Clean", DepForgeColors.googleBg, DepForgeColors.googleFg)
                }
            }
            return row
        }
    }
}
