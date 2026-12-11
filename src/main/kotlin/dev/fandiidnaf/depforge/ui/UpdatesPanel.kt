package dev.fandiidnaf.depforge.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.SearchTextField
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
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.table.AbstractTableModel

class UpdatesPanel(
    private val project: Project,
    private val service: DepForgeProjectService,
    private val onUpdatesCountChanged: (Int) -> Unit = {},
    private val onAfterUpdated: () -> Unit
) : JPanel(BorderLayout(6, 6)) {

    private val scanButton = JButton("Scan Updates", AllIcons.Actions.Refresh)
    private val preReleaseCheckbox = JBCheckBox("Pre-releases", DepForgeSettings.getInstance().state.includePreReleasesByDefault)
    private val selectSafeButton = JButton("Select Patch/Minor")
    private val filterField = SearchTextField().apply {
        textEditor.emptyText.text = "Filter updates..."
    }
    private val statusLabel = JBLabel("Scan to check updates from Maven Central, Google Maven, Plugin Portal, and JitPack.").apply {
        foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
        font = font.deriveFont((font.size2D - 1f).coerceAtLeast(11f))
    }

    private var allUpdates: List<DependencyUpdateItem> = emptyList()
    private val tableModel = UpdatesTableModel()
    private val table = JBTable(tableModel)
    private val applyButton = JButton("Update Selected").apply { isEnabled = false }

    init {
        border = JBUI.Borders.empty(8)

        val north = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply { isOpaque = false }
        toolbar.add(scanButton)
        toolbar.add(preReleaseCheckbox)
        toolbar.add(selectSafeButton)
        north.add(toolbar)
        north.add(filterField)

        val statusWrap = JPanel(FlowLayout(FlowLayout.LEFT, 0, 4)).apply {
            isOpaque = false
            add(statusLabel)
        }
        north.add(statusWrap)
        add(north, BorderLayout.NORTH)

        table.setShowGrid(false)
        table.rowHeight = 24
        table.selectionModel.selectionMode = ListSelectionModel.SINGLE_SELECTION
        table.columnModel.getColumn(0).maxWidth = 36
        add(JBScrollPane(table), BorderLayout.CENTER)

        val footer = JPanel(FlowLayout(FlowLayout.RIGHT, 0, 2)).apply { isOpaque = false }
        footer.add(applyButton)
        add(footer, BorderLayout.SOUTH)

        scanButton.addActionListener { scanUpdates() }
        selectSafeButton.addActionListener {
            tableModel.selectPatchAndMinor()
            applyButton.isEnabled = tableModel.selectedItems().isNotEmpty()
        }
        tableModel.addTableModelListener {
            applyButton.isEnabled = tableModel.selectedItems().isNotEmpty()
        }
        filterField.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = applyFilter()
        })
        applyButton.addActionListener { applySelectedUpdates() }
    }

    private fun scanUpdates() {
        scanButton.isEnabled = false
        scanButton.text = "Scanning..."
        statusLabel.text = "Checking repositories..."

        ApplicationManager.getApplication().executeOnPooledThread {
            val snapshot = service.getSnapshot(forceRefresh = true)
            val updates = service.updateScanner.scan(snapshot, preReleaseCheckbox.isSelected)
            SwingUtilities.invokeLater {
                allUpdates = updates
                onUpdatesCountChanged(updates.size)
                applyFilter()
                updateStatusSummary(updates)
                scanButton.isEnabled = true
                scanButton.text = "Scan Updates"
                applyButton.isEnabled = tableModel.selectedItems().isNotEmpty()
            }
        }
    }

    private fun applyFilter() {
        val q = filterField.text.trim().lowercase()
        val filtered = allUpdates.filter { item ->
            q.isBlank() ||
                item.displayName.lowercase().contains(q) ||
                item.coordinateOrPluginId.lowercase().contains(q)
        }
        tableModel.setItems(filtered)
    }

    private fun updateStatusSummary(updates: List<DependencyUpdateItem>) {
        if (updates.isEmpty()) {
            statusLabel.text = "Everything is up to date."
            return
        }
        val patch = updates.count { it.bump == VersionBump.PATCH }
        val minor = updates.count { it.bump == VersionBump.MINOR }
        val major = updates.count { it.bump == VersionBump.MAJOR }
        statusLabel.text = "${updates.size} updates ($patch patch, $minor minor, $major major)"
    }

    private fun applySelectedUpdates() {
        val selected = tableModel.selectedItems()
        if (selected.isEmpty()) return
        val snapshot = service.getSnapshot(forceRefresh = false)
        val previews = service.updateScanner.planUpdates(snapshot, selected)
        if (previews.isEmpty()) return

        val dialog = DiffPreviewDialog(project, previews, "DepForge — Preview Updates")
        if (dialog.showAndGet()) {
            service.applyChangesAndNotify(previews, "DepForge Updates Applied")
            onAfterUpdated()
            scanUpdates()
        }
    }
}

private class UpdatesTableModel : AbstractTableModel() {
    private val columns = arrayOf("Use", "Target", "Version", "Type", "Status")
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
            2 -> "${item.currentVersion} -> ${item.latestVersion}"
            3 -> item.bump.label
            4 -> if (item.compatibilityReasons.isEmpty()) item.compatibilityStatus.label else item.compatibilityReasons.first()
            else -> ""
        }
    }
}
