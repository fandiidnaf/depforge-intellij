package dev.fandiidnaf.depforge.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBSplitter
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import dev.fandiidnaf.depforge.compat.CompatibilityStatus
import dev.fandiidnaf.depforge.repo.VersionBump
import dev.fandiidnaf.depforge.service.DepForgeProjectService
import dev.fandiidnaf.depforge.settings.DepForgeSettings
import dev.fandiidnaf.depforge.updater.DependencyUpdateItem
import dev.fandiidnaf.depforge.updater.UpdateTargetKind
import java.awt.BorderLayout
import java.awt.Component
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.JTable
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.table.AbstractTableModel
import javax.swing.table.DefaultTableCellRenderer

private enum class UpdateFilter(val label: String) {
    ALL("All"),
    PATCH_MINOR("Patch & Minor"),
    MAJOR("Major"),
    PLUGINS("Plugins"),
    WARNINGS("Warnings")
}

class UpdatesPanel(
    private val project: Project,
    private val service: DepForgeProjectService,
    private val onUpdatesCountChanged: (Int) -> Unit = {},
    private val onAfterUpdated: () -> Unit
) : JPanel(BorderLayout(8, 8)) {

    private val scanButton = JButton("Scan Central Updates", AllIcons.Actions.Refresh)
    private val preReleaseCheckbox = JBCheckBox("Pre-releases", DepForgeSettings.getInstance().state.includePreReleasesByDefault)
    private val selectSafeButton = JButton("Select Patch & Minor")
    private val applyButton = JButton("Preview & Update Selected").apply { isEnabled = false }

    private val kpiBar = JPanel(FlowLayout(FlowLayout.LEFT, 5, 0)).apply { isOpaque = false }
    private val filterField = SearchTextField().apply {
        textEditor.emptyText.text = "Filter updates..."
    }
    private var activeFilter = UpdateFilter.ALL
    private val filterChips = FilterChipBar(
        UpdateFilter.entries.map { it to it.label },
        UpdateFilter.ALL
    ) {
        activeFilter = it
        applyFilter()
    }

    private var allUpdates: List<DependencyUpdateItem> = emptyList()
    private val tableModel = UpdatesTableModel()
    private val table = JBTable(tableModel)
    private val diffPreviewPane = JEditorPane(
        "text/html",
        DiffHtmlRenderer.renderMultiFilePreview(emptyList(), "Scan for updates and select a row to inspect its exact diff.")
    ).apply {
        isEditable = false
        putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
    }

    init {
        border = JBUI.Borders.empty(8)

        val topPanel = JPanel(BorderLayout(6, 4))
        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        toolbar.add(scanButton)
        toolbar.add(preReleaseCheckbox)
        toolbar.add(selectSafeButton)
        toolbar.add(applyButton)
        toolbar.add(kpiBar)

        val filterRow = JPanel(BorderLayout(6, 0))
        filterRow.add(filterChips, BorderLayout.CENTER)
        filterRow.add(filterField, BorderLayout.EAST)

        topPanel.add(toolbar, BorderLayout.NORTH)
        topPanel.add(filterRow, BorderLayout.SOUTH)
        add(topPanel, BorderLayout.NORTH)

        table.setShowGrid(false)
        table.rowHeight = 26
        table.selectionModel.selectionMode = ListSelectionModel.SINGLE_SELECTION
        table.columnModel.getColumn(0).maxWidth = 42
        table.columnModel.getColumn(5).cellRenderer = BumpPillRenderer()
        table.columnModel.getColumn(6).cellRenderer = CompatPillRenderer()

        val splitter = JBSplitter(false, 0.62f).apply {
            firstComponent = JBScrollPane(table)
            secondComponent = JBScrollPane(diffPreviewPane)
        }
        add(splitter, BorderLayout.CENTER)

        scanButton.addActionListener { scanUpdates() }
        selectSafeButton.addActionListener {
            tableModel.selectPatchAndMinor()
            applyButton.isEnabled = tableModel.selectedItems().isNotEmpty()
        }
        tableModel.addTableModelListener {
            applyButton.isEnabled = tableModel.selectedItems().isNotEmpty()
        }
        table.selectionModel.addListSelectionListener {
            if (!it.valueIsAdjusting) {
                previewRowDiff()
            }
        }
        filterField.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = applyFilter()
        })
        applyButton.addActionListener { applySelectedUpdates() }

        refreshKpiBar()
    }

    private fun scanUpdates() {
        scanButton.isEnabled = false
        scanButton.text = "Scanning..."

        ApplicationManager.getApplication().executeOnPooledThread {
            val snapshot = service.getSnapshot(forceRefresh = true)
            val updates = service.updateScanner.scan(snapshot, preReleaseCheckbox.isSelected)
            SwingUtilities.invokeLater {
                allUpdates = updates
                onUpdatesCountChanged(updates.size)
                applyFilter()
                refreshKpiBar()
                scanButton.isEnabled = true
                scanButton.text = "Scan Central Updates"
                applyButton.isEnabled = tableModel.selectedItems().isNotEmpty()
            }
        }
    }

    private fun applyFilter() {
        val q = filterField.text.trim().lowercase()
        val filtered = allUpdates.filter { item ->
            val matchesChip = when (activeFilter) {
                UpdateFilter.ALL -> true
                UpdateFilter.PATCH_MINOR -> item.bump == VersionBump.PATCH || item.bump == VersionBump.MINOR
                UpdateFilter.MAJOR -> item.bump == VersionBump.MAJOR
                UpdateFilter.PLUGINS -> item.targetKind == UpdateTargetKind.CATALOG_INLINE_PLUGIN ||
                    (item.targetKind == UpdateTargetKind.CATALOG_VERSION_KEY && !item.coordinateOrPluginId.contains(':'))
                UpdateFilter.WARNINGS -> item.compatibilityStatus != CompatibilityStatus.COMPATIBLE
            }
            val matchesQuery = q.isBlank() ||
                item.displayName.lowercase().contains(q) ||
                item.coordinateOrPluginId.lowercase().contains(q)
            matchesChip && matchesQuery
        }
        tableModel.setItems(filtered)
        if (filtered.isNotEmpty()) {
            table.setRowSelectionInterval(0, 0)
            previewRowDiff()
        } else {
            diffPreviewPane.text = DiffHtmlRenderer.renderMultiFilePreview(
                emptyList(),
                if (allUpdates.isEmpty()) "No updates scanned yet or everything is up to date." else "No updates match the current filter."
            )
        }
    }

    private fun refreshKpiBar() {
        kpiBar.removeAll()
        val patchCount = allUpdates.count { it.bump == VersionBump.PATCH }
        val minorCount = allUpdates.count { it.bump == VersionBump.MINOR }
        val majorCount = allUpdates.count { it.bump == VersionBump.MAJOR }
        val warnCount = allUpdates.count { it.compatibilityStatus != CompatibilityStatus.COMPATIBLE }

        kpiBar.add(PillBadge("Total ${allUpdates.size}", DepForgeColors.neutralBg, DepForgeColors.neutralFg))
        kpiBar.add(PillBadge("Patch $patchCount", DepForgeColors.googleBg, DepForgeColors.googleFg))
        kpiBar.add(PillBadge("Minor $minorCount", DepForgeColors.recipeBg, DepForgeColors.recipeFg))
        kpiBar.add(PillBadge("Major $majorCount", DepForgeColors.bomBg, DepForgeColors.bomFg))
        if (warnCount > 0) {
            kpiBar.add(PillBadge("Warn $warnCount", DepForgeColors.warningBg, DepForgeColors.warningFg))
        }
        kpiBar.revalidate()
        kpiBar.repaint()
    }

    private fun previewRowDiff() {
        val row = table.selectedRow
        val item = tableModel.itemAt(row) ?: return
        val snapshot = service.getSnapshot(forceRefresh = false)
        val previews = service.updateScanner.planUpdates(snapshot, listOf(item))
        diffPreviewPane.text = DiffHtmlRenderer.renderMultiFilePreview(previews)
        diffPreviewPane.caretPosition = 0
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

    private class BumpPillRenderer : DefaultTableCellRenderer() {
        private val badge = PillBadge("")
        private val wrapper = JPanel(FlowLayout(FlowLayout.CENTER, 2, 2)).apply { add(badge) }
        override fun getTableCellRendererComponent(table: JTable, value: Any?, isSelected: Boolean, hasFocus: Boolean, row: Int, column: Int): Component {
            wrapper.background = if (isSelected) table.selectionBackground else table.background
            val label = value?.toString().orEmpty()
            val (bg, fg) = when (label) {
                "Patch" -> DepForgeColors.googleBg to DepForgeColors.googleFg
                "Minor" -> DepForgeColors.recipeBg to DepForgeColors.recipeFg
                "Major" -> DepForgeColors.bomBg to DepForgeColors.bomFg
                else -> DepForgeColors.neutralBg to DepForgeColors.neutralFg
            }
            badge.updateStyle(label, bg, fg)
            return wrapper
        }
    }

    private class CompatPillRenderer : DefaultTableCellRenderer() {
        private val badge = PillBadge("")
        private val wrapper = JPanel(FlowLayout(FlowLayout.LEFT, 2, 2)).apply { add(badge) }
        override fun getTableCellRendererComponent(table: JTable, value: Any?, isSelected: Boolean, hasFocus: Boolean, row: Int, column: Int): Component {
            wrapper.background = if (isSelected) table.selectionBackground else table.background
            val label = value?.toString().orEmpty()
            val (bg, fg) = when {
                label.startsWith("Compatible") -> DepForgeColors.googleBg to DepForgeColors.googleFg
                label.startsWith("Pre-release") -> DepForgeColors.bomBg to DepForgeColors.bomFg
                else -> DepForgeColors.warningBg to DepForgeColors.warningFg
            }
            badge.updateStyle(label, bg, fg)
            return wrapper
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

    fun itemAt(row: Int): DependencyUpdateItem? = rows.getOrNull(row)?.second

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
