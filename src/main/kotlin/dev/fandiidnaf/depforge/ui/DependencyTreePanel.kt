package dev.fandiidnaf.depforge.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBSplitter
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import dev.fandiidnaf.depforge.model.ModuleInfo
import dev.fandiidnaf.depforge.model.ProjectSnapshot
import dev.fandiidnaf.depforge.service.DepForgeProjectService
import dev.fandiidnaf.depforge.tree.DependencyTreeNode
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.File
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel

class DependencyTreePanel(
    private val project: Project,
    private val service: DepForgeProjectService
) : JPanel(BorderLayout(8, 8)) {

    private val refreshInstantButton = JButton("Refresh", AllIcons.Actions.Refresh)
    private val moduleCombo = JComboBox<String>()
    private val configField = JBTextField(14).apply {
        emptyText.text = "configuration (optional)"
    }
    private val resolveGradleButton = JButton("Resolve Full Transitive (Gradle)", AllIcons.Actions.Execute)
    private val treeFilterField = SearchTextField().apply {
        textEditor.emptyText.text = "Filter tree nodes..."
    }
    private val kpiBar = JPanel(FlowLayout(FlowLayout.LEFT, 5, 0)).apply { isOpaque = false }

    private val tree = Tree(DefaultMutableTreeNode("Loading..."))
    private val inspectorPane = JEditorPane(
        "text/html",
        "<html><body style='font-family:sans-serif;padding:10px;color:gray;'>Click any node in the graph to inspect coordinate, version, conflicts, and cross-module usage.</body></html>"
    ).apply {
        isEditable = false
        putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
    }

    private var currentSnapshot: ProjectSnapshot = service.getSnapshot()
    private var currentRootNode: DependencyTreeNode? = null

    init {
        border = JBUI.Borders.empty(8)

        val topPanel = JPanel(BorderLayout(6, 4))
        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        toolbar.add(refreshInstantButton)
        toolbar.add(JBLabel("Module:"))
        toolbar.add(moduleCombo)
        toolbar.add(configField)
        toolbar.add(resolveGradleButton)
        toolbar.add(kpiBar)

        topPanel.add(toolbar, BorderLayout.NORTH)
        topPanel.add(treeFilterField, BorderLayout.SOUTH)
        add(topPanel, BorderLayout.NORTH)

        tree.cellRenderer = object : ColoredTreeCellRenderer() {
            override fun customizeCellRenderer(
                tree: JTree,
                value: Any?,
                selected: Boolean,
                expanded: Boolean,
                leaf: Boolean,
                row: Int,
                hasFocus: Boolean
            ) {
                val userObj = (value as? DefaultMutableTreeNode)?.userObject
                when (userObj) {
                    is DependencyTreeNode -> {
                        val attrs = when {
                            userObj.hasConflict -> SimpleTextAttributes.ERROR_ATTRIBUTES
                            userObj.isRepeated -> SimpleTextAttributes.GRAYED_ATTRIBUTES
                            userObj.children.isNotEmpty() -> SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES
                            else -> SimpleTextAttributes.REGULAR_ATTRIBUTES
                        }
                        append(userObj.label, attrs)
                        if (!userObj.scopeOrConfig.isNullOrBlank() && userObj.children.isNotEmpty()) {
                            append("  (${userObj.scopeOrConfig})", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                        }
                    }
                    else -> append(userObj?.toString().orEmpty(), SimpleTextAttributes.REGULAR_ATTRIBUTES)
                }
            }
        }

        val splitter = JBSplitter(false, 0.64f).apply {
            firstComponent = JBScrollPane(tree)
            secondComponent = JBScrollPane(inspectorPane)
        }
        add(splitter, BorderLayout.CENTER)

        refreshInstantButton.addActionListener { refreshInstantTree() }
        resolveGradleButton.addActionListener { resolveFullTransitive() }
        treeFilterField.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = applyTreeFilter()
        })
        tree.addTreeSelectionListener {
            val node = (tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject as? DependencyTreeNode
            renderNodeInspector(node)
        }

        refreshInstantTree()
    }

    fun refreshInstantTree() {
        currentSnapshot = service.getSnapshot(forceRefresh = true)
        val modNames = (listOf(":") + currentSnapshot.modules.map(ModuleInfo::gradlePath)).distinct()
        moduleCombo.model = DefaultComboBoxModel(modNames.toTypedArray())

        currentRootNode = service.treeService.buildInstantProjectTree(currentSnapshot)
        applyTreeFilter()
        updateKpiPills(currentRootNode)
    }

    private fun resolveFullTransitive() {
        val basePath = project.basePath ?: return
        val mod = moduleCombo.selectedItem as? String ?: ":"
        val cfg = configField.text.trim().ifBlank { null }

        resolveGradleButton.isEnabled = false
        resolveGradleButton.text = "Resolving..."

        ApplicationManager.getApplication().executeOnPooledThread {
            val result = service.treeService.resolveFullGradleTree(File(basePath), mod, cfg)
            SwingUtilities.invokeLater {
                resolveGradleButton.isEnabled = true
                resolveGradleButton.text = "Resolve Full Transitive (Gradle)"
                result.onSuccess { rootNode ->
                    currentRootNode = rootNode
                    applyTreeFilter()
                    updateKpiPills(rootNode)
                }.onFailure { err ->
                    inspectorPane.text = "<html><body style='font-family:sans-serif;padding:10px;color:#DC2626;'><b>Gradle Resolution Error:</b><br/><pre>${err.message}</pre></body></html>"
                }
            }
        }
    }

    private fun applyTreeFilter() {
        val rootNode = currentRootNode ?: return
        val q = treeFilterField.text.trim().lowercase()
        val filtered = if (q.isBlank()) rootNode else filterNode(rootNode, q) ?: DependencyTreeNode(label = "No nodes matching \"$q\"")
        tree.model = DefaultTreeModel(toSwingNode(filtered))
        expandTopLevels()
    }

    private fun filterNode(node: DependencyTreeNode, query: String): DependencyTreeNode? {
        val selfMatches = node.label.lowercase().contains(query) ||
            (node.coordinate?.lowercase()?.contains(query) == true)
        if (selfMatches) return node
        val matchedChildren = node.children.mapNotNull { filterNode(it, query) }
        if (matchedChildren.isEmpty()) return null
        return node.copy(children = matchedChildren.toMutableList())
    }

    private fun updateKpiPills(rootNode: DependencyTreeNode?) {
        kpiBar.removeAll()
        val stats = collectStats(rootNode)
        kpiBar.add(PillBadge("Modules ${currentSnapshot.modules.size}", DepForgeColors.recipeBg, DepForgeColors.recipeFg))
        kpiBar.add(PillBadge("Nodes ${stats.first}", DepForgeColors.neutralBg, DepForgeColors.neutralFg))
        if (stats.second > 0) {
            kpiBar.add(PillBadge("Conflicts ${stats.second}", DepForgeColors.warningBg, DepForgeColors.warningFg))
        } else {
            kpiBar.add(PillBadge("0 Conflicts", DepForgeColors.googleBg, DepForgeColors.googleFg))
        }
        kpiBar.revalidate()
        kpiBar.repaint()
    }

    private fun collectStats(node: DependencyTreeNode?): Pair<Int, Int> {
        if (node == null) return 0 to 0
        var count = 1
        var conflicts = if (node.hasConflict) 1 else 0
        for (child in node.children) {
            val (c, f) = collectStats(child)
            count += c
            conflicts += f
        }
        return count to conflicts
    }

    private fun renderNodeInspector(node: DependencyTreeNode?) {
        if (node == null) return
        val coord = node.coordinate
        val crossModules = if (coord != null) {
            currentSnapshot.modules.filter { mod ->
                mod.declaredDependencies.any { "${it.groupId}:${it.artifactId}" == coord }
            }.map { it.gradlePath }
        } else emptyList()

        inspectorPane.text = buildString {
            append("<html><body style='font-family:sans-serif;padding:10px;'>")
            append("<h3>${node.label}</h3>")
            coord?.let { append("<p><b>Coordinate:</b> <code>$it</code></p>") }
            node.requestedVersion?.let { append("<p><b>Requested Version:</b> $it</p>") }
            node.resolvedVersion?.let { append("<p><b>Resolved Version:</b> $it</p>") }
            node.scopeOrConfig?.let { append("<p><b>Scope / Config:</b> $it</p>") }
            if (node.hasConflict) {
                append("<p style='color:#DC2626;'><b>Conflict Detected:</b> Version mismatch resolved or differs across modules.</p>")
            }
            if (node.isRepeated) {
                append("<p style='color:gray;'><i>Repeated subtree (*) already expanded elsewhere in the graph.</i></p>")
            }
            if (crossModules.isNotEmpty()) {
                append("<p><b>Used in Project Modules:</b><br/>${crossModules.joinToString("<br/>") { "• <code>$it</code>" }}</p>")
            }
            append("</body></html>")
        }
        inspectorPane.caretPosition = 0
    }

    private fun expandTopLevels() {
        for (i in 0 until minOf(tree.rowCount, 18)) {
            tree.expandRow(i)
        }
    }

    private fun toSwingNode(node: DependencyTreeNode): DefaultMutableTreeNode {
        val swing = DefaultMutableTreeNode(node)
        node.children.forEach { swing.add(toSwingNode(it)) }
        return swing
    }
}
