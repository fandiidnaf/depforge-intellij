package dev.fandiidnaf.depforge.ui

import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import dev.fandiidnaf.depforge.catalog.VersionCatalogEngine
import dev.fandiidnaf.depforge.model.FileChangePreview
import dev.fandiidnaf.depforge.model.SortMode
import dev.fandiidnaf.depforge.service.DepForgeProjectService
import dev.fandiidnaf.depforge.settings.DepForgeSettings
import dev.fandiidnaf.depforge.writer.BuildScriptWriter
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.File
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JPanel

class FormatAndOrganizePanel(
    private val project: Project,
    private val service: DepForgeProjectService,
    private val onAfterOrganized: () -> Unit
) : JPanel(BorderLayout(8, 8)) {

    private val sortModeCombo = JComboBox(SortMode.entries.toTypedArray()).apply {
        selectedItem = DepForgeSettings.getInstance().state.defaultSortMode
    }
    private val includeCatalogCheckbox = JBCheckBox("Organize gradle/libs.versions.toml", true)
    private val includeBuildScriptsCheckbox = JBCheckBox("Organize dependencies { ... } in all build.gradle(.kts) files", true)
    private val previewButton = JButton("Preview Diff & Organize")
    private val refreshButton = JButton("Refresh Files")
    private val filesPanel = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }

    init {
        border = JBUI.Borders.empty(8)

        val top = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4))
        top.add(JBLabel("Sorting Style:"))
        top.add(sortModeCombo)
        top.add(previewButton)
        top.add(refreshButton)
        add(top, BorderLayout.NORTH)

        val center = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        center.add(includeCatalogCheckbox)
        center.add(includeBuildScriptsCheckbox)
        center.add(JBLabel("Detected files to format:").apply { border = JBUI.Borders.empty(8, 0, 4, 0) })
        center.add(JBScrollPane(filesPanel))
        add(center, BorderLayout.CENTER)

        refreshButton.addActionListener { refreshFilesList() }
        previewButton.addActionListener { previewAndApplyOrganize() }
        refreshFilesList()
    }

    fun refreshFilesList() {
        val snapshot = service.getSnapshot(forceRefresh = true)
        filesPanel.removeAll()
        snapshot.versionCatalogPath?.let { filesPanel.add(JBLabel("• $it")) }
        snapshot.modules.forEach { filesPanel.add(JBLabel("• ${it.gradlePath} → ${it.buildFilePath}")) }
        filesPanel.revalidate()
        filesPanel.repaint()
    }

    private fun previewAndApplyOrganize() {
        val snapshot = service.getSnapshot(forceRefresh = true)
        val rootDir = File(snapshot.rootDir)
        val sortMode = sortModeCombo.selectedItem as? SortMode ?: SortMode.GROUPED_ALPHA
        val previews = mutableListOf<FileChangePreview>()

        if (includeCatalogCheckbox.isSelected && snapshot.versionCatalogPath != null) {
            val file = File(snapshot.versionCatalogPath)
            if (file.isFile) {
                val orig = file.readText()
                val organized = VersionCatalogEngine.organize(orig, sortMode)
                if (organized != orig) {
                    previews.add(
                        FileChangePreview(
                            relativePath = file.relativeTo(rootDir).path,
                            absolutePath = file.absolutePath,
                            originalContent = orig,
                            updatedContent = organized
                        )
                    )
                }
            }
        }

        if (includeBuildScriptsCheckbox.isSelected) {
            val allMods = listOfNotNull(snapshot.rootBuildFile) + snapshot.modules
            for (mod in allMods) {
                val file = File(mod.buildFilePath)
                if (!file.isFile) continue
                val orig = file.readText()
                val organized = BuildScriptWriter.organizeDependencies(orig, sortMode)
                if (organized != orig) {
                    previews.add(
                        FileChangePreview(
                            relativePath = file.relativeTo(rootDir).path,
                            absolutePath = file.absolutePath,
                            originalContent = orig,
                            updatedContent = organized
                        )
                    )
                }
            }
        }

        if (previews.isEmpty()) {
            service.notifyMessage("DepForge Organizer", "All selected files are already cleanly organized (${sortMode.displayName}).")
            return
        }

        val dialog = DiffPreviewDialog(project, previews, "DepForge — Organize (${sortMode.displayName})")
        if (dialog.showAndGet()) {
            service.applyChangesAndNotify(previews, "DepForge Organized Build & Catalog Files")
            refreshFilesList()
            onAfterOrganized()
        }
    }
}
