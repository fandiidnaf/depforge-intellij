package dev.fandiidnaf.depforge.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import dev.fandiidnaf.depforge.repo.VersionBump
import dev.fandiidnaf.depforge.service.DepForgeProjectService
import dev.fandiidnaf.depforge.settings.DepForgeSettings
import dev.fandiidnaf.depforge.updater.DependencyUpdateItem
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.table.AbstractTableModel

class UpdatesPanel(
    private val project: Project,
    private val service: DepForgeProjectService,
    private val onAfterUpdated: () -> Unit
) : JPanel(BorderLayout(8, 8)) {

    private val scanButton = JButton("Scan Central Updates")
    private val preReleaseCheckbox = JBCheckBox("Include pre-releases", DepForgeSettings.getInstance().state.includePreReleasesByDefault)
    private val selectSafeButton = JButton("Select Patch & Minor")
    private val applyButton = JButton("Preview Diff & Update Selected").apply { isEnabled = false }
    private val statusLabel = JBLabel("Click 'Scan Central Updates' to check Maven Central, Google Maven, Gradle Plugin Portal, and JitPack.")

    private val tableModel = UpdatesTableModel()
    private val table = JBTable(tableModel)

    init {
        border = JBUI.Borders.empty(8)

        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        toolbar.add(scanButton)
        toolbar.add(preReleaseCheckbox)
        toolbar.add(selectSafeButton)
        toolbar.add(applyButton)

        val north = JPanel(BorderLayout(4, 4))
        north.add(toolbar, BorderLayout.NORTH)
        north.add(statusLabel, BorderLayout.SOUTH)
        add(north, BorderLayout.NORTH)

        table.setShowGrid(false)
        table.columnModel.getColumn(0).maxWidth = 42
        add(JBScrollPane(table), BorderLayout.CENTER)

        scanButton.addActionListener { scanUpdates() }
        selectSafeButton.addActionListener {
            tableModel.selectPatchAndMinor()
            applyButton.isEnabled = tableModel.selectedItems().isNotEmpty()
        }
        tableModel.addTableModelListener {
            applyButton.isEnabled = tableModel.selectedItems().isNotEmpty()
        }
        applyButton.addActionListener { applySelectedUpdates() }
    }

    private fun scanUpdates() {
        scanButton.isEnabled = false
        scanButton.text = "Scanning..."
        statusLabel.text = "Scanning libs.versions.toml and build scripts across repositories..."

        ApplicationManager.getApplication().executeOnPooledThread {
            val snapshot = service.getSnapshot(forceRefresh = true)
            val updates = service.updateScanner.scan(snapshot, preReleaseCheckbox.isSelected)
            SwingUtilities.invokeLater {
                tableModel.setItems(updates)
                scanButton.isEnabled = true
                scanButton.text = "Scan Central Updates"
                statusLabel.text = if (updates.isEmpty()) {
                    "Everything is up to date!"
                } else {
                    "Found ${updates.size} available updates."
                }
                applyButton.isEnabled = tableModel.selectedItems().isNotEmpty()
            }
        }
    }

    private fun applySelectedUpdates() {
        val selected = tableModel.selectedItems()
        if (selected.isEmpty()) return
        val snapshot = service.getSnapshot(forceRefresh = false)
        val previews = service.updateScanner.planUpdates(snapshot, selected)
        if (previews.isEmpty()) return

        val dialog = DiffPreviewDialog(project, previews, "DepForge — Preview Dependency Updates")
        if (dialog.showAndGet()) {
            service.applyChangesAndNotify(previews, "DepForge Updates Applied")
            onAfterUpdated()
            scanUpdates()
        }
    }
}

private class UpdatesTableModel : AbstractTableModel() {
    private val columns = arrayOf("Use", "Alias / Target", "Coordinate", "Current", "Latest", "Bump", "Compatibility", "File")
    private var rows: MutableList<Pair<Boolean, DependencyUpdateItem>> = mutableListOf()

    fun setItems(items: List<DependencyUpdateItem>) {
        rows = items.map { (it.bump == VersionBump.PATCH || it.bump == VersionBump.MINOR) to it }.toMutableList()
        fireTableDataChanged()
    }

    fun selectPatchAndMinor() {
        rows = rows.map { (_, item) ->
            (item.bump == VersionBump.PATCH || item.bump == VersionBump.MINOR) to item
        }.toMutableList()
        fireTableDataChanged()
    }

    fun selectedItems(): List<DependencyUpdateItem> = rows.filter { it.first }.map { it.second }

    override fun getRowCount(): Int = rows.size
    override fun getColumnCount(): Int = columns.size
    override fun getColumnName(column: Int): String = columns[column]
    override fun getColumnClass(columnIndex: Int): Class<*> =
        if (columnIndex == 0) Boolean::class.javaObjectType else String::class.java

    override fun isCellEditable(rowIndex: Int, columnIndex: Int): Boolean = columnIndex == 0

    override fun setValueAt(aValue: Any?, rowIndex: Int, columnIndex: Int) {
        if (columnIndex == 0 && aValue is Boolean) {
            rows[rowIndex] = aValue to rows[rowIndex].second
            fireTableCellUpdated(rowIndex, columnIndex)
        }
    }

    override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
        val (checked, item) = rows[rowIndex]
        return when (columnIndex) {
            0 -> checked
            1 -> item.displayName
            2 -> item.coordinateOrPluginId
            3 -> item.currentVersion
            4 -> item.latestVersion
            5 -> item.bump.label
            6 -> if (item.compatibilityReasons.isEmpty()) item.compatibilityStatus.label else "${item.compatibilityStatus.label}: ${item.compatibilityReasons.first()}"
            7 -> item.affectedFilePath.substringAfterLast('/')
            else -> ""
        }
    }
}
