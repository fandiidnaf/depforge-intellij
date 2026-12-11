package dev.fandiidnaf.depforge.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.DocumentAdapter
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
import javax.swing.BoxLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel

class DependencyTreePanel(
    private val project: Project,
    private val service: DepForgeProjectService
) : JPanel(BorderLayout(6, 6)) {

    private val refreshInstantButton = JButton(AllIcons.Actions.Refresh).apply {
        toolTipText = "Refresh instant project tree"
    }
    private val moduleCombo = JComboBox<String>()
    private val configField = JBTextField(12).apply {
        emptyText.text = "config (optional)"
    }
    private val resolveGradleButton = JButton("Resolve Transitive")
    private val treeFilterField = SearchTextField().apply {
        textEditor.emptyText.text = "Filter tree..."
    }
    private val statusLabel = JBLabel("").apply {
        foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
        font = font.deriveFont((font.size2D - 1f).coerceAtLeast(11f))
    }

    private val tree = Tree(DefaultMutableTreeNode("Loading..."))
    private var currentSnapshot: ProjectSnapshot = service.getSnapshot()
    private var currentRootNode: DependencyTreeNode? = null

    init {
        border = JBUI.Borders.empty(8)

        val north = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        val row1 = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply { isOpaque = false }
        row1.add(refreshInstantButton)
        row1.add(moduleCombo)
        row1.add(configField)
        row1.add(resolveGradleButton)
        north.add(row1)
        north.add(treeFilterField)

        val statusWrap = JPanel(FlowLayout(FlowLayout.LEFT, 0, 4)).apply {
            isOpaque = false
            add(statusLabel)
        }
        north.add(statusWrap)
        add(north, BorderLayout.NORTH)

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
                            append(" (${userObj.scopeOrConfig})", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                        }
                    }
                    else -> append(userObj?.toString().orEmpty(), SimpleTextAttributes.REGULAR_ATTRIBUTES)
                }
            }
        }
        add(JBScrollPane(tree), BorderLayout.CENTER)

        refreshInstantButton.addActionListener { refreshInstantTree() }
        resolveGradleButton.addActionListener { resolveFullTransitive() }
        treeFilterField.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = applyTreeFilter()
        })

        refreshInstantTree()
    }

    fun refreshInstantTree() {
        currentSnapshot = service.getSnapshot(forceRefresh = true)
        val modNames = (listOf(":") + currentSnapshot.modules.map(ModuleInfo::gradlePath)).distinct()
        moduleCombo.model = DefaultComboBoxModel(modNames.toTypedArray())

        currentRootNode = service.treeService.buildInstantProjectTree(currentSnapshot)
        applyTreeFilter()
        val conflicts = countConflicts(currentRootNode)
        statusLabel.text = "${currentSnapshot.modules.size} modules · $conflicts conflict(s)"
    }

    private fun resolveFullTransitive() {
        val basePath = project.basePath ?: return
        val mod = moduleCombo.selectedItem as? String ?: ":"
        val cfg = configField.text.trim().ifBlank { null }

        resolveGradleButton.isEnabled = false
        resolveGradleButton.text = "Resolving..."
        statusLabel.text = "Running Gradle dependencies for $mod..."

        ApplicationManager.getApplication().executeOnPooledThread {
            val result = service.treeService.resolveFullGradleTree(File(basePath), mod, cfg)
            SwingUtilities.invokeLater {
                resolveGradleButton.isEnabled = true
                resolveGradleButton.text = "Resolve Transitive"
                result.onSuccess { rootNode ->
                    currentRootNode = rootNode
                    applyTreeFilter()
                    val conflicts = countConflicts(rootNode)
                    statusLabel.text = "Full Gradle graph for $mod · $conflicts conflict(s)"
                }.onFailure { err ->
                    statusLabel.text = "Gradle error: ${err.message}"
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

    private fun countConflicts(node: DependencyTreeNode?): Int {
        if (node == null) return 0
        return (if (node.hasConflict) 1 else 0) + node.children.sumOf { countConflicts(it) }
    }

    private fun expandTopLevels() {
        for (i in 0 until minOf(tree.rowCount, 14)) {
            tree.expandRow(i)
        }
    }

    private fun toSwingNode(node: DependencyTreeNode): DefaultMutableTreeNode {
        val swing = DefaultMutableTreeNode(node)
        node.children.forEach { swing.add(toSwingNode(it)) }
        return swing
    }
}
