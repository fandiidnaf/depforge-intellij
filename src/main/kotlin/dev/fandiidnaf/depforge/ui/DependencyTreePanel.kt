package dev.fandiidnaf.depforge.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import dev.fandiidnaf.depforge.model.ModuleInfo
import dev.fandiidnaf.depforge.service.DepForgeProjectService
import dev.fandiidnaf.depforge.tree.DependencyTreeNode
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.File
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.SwingUtilities
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel

class DependencyTreePanel(
    private val project: Project,
    private val service: DepForgeProjectService
) : JPanel(BorderLayout(8, 8)) {

    private val refreshInstantButton = JButton("Refresh Project Tree")
    private val moduleCombo = JComboBox<String>()
    private val configField = JBTextField(16).apply {
        emptyText.text = "configuration (optional)"
    }
    private val resolveGradleButton = JButton("Resolve Full Transitive (Gradle)")
    private val statusLabel = JBLabel("Instant view from build files & catalog.")

    private val tree = Tree(DefaultMutableTreeNode("Loading..."))

    init {
        border = JBUI.Borders.empty(8)

        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        toolbar.add(refreshInstantButton)
        toolbar.add(JBLabel("Module:"))
        toolbar.add(moduleCombo)
        toolbar.add(configField)
        toolbar.add(resolveGradleButton)

        val north = JPanel(BorderLayout(4, 4))
        north.add(toolbar, BorderLayout.NORTH)
        north.add(statusLabel, BorderLayout.SOUTH)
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
                            append("  (${userObj.scopeOrConfig})", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                        }
                    }
                    else -> append(userObj?.toString().orEmpty(), SimpleTextAttributes.REGULAR_ATTRIBUTES)
                }
            }
        }
        add(JBScrollPane(tree), BorderLayout.CENTER)

        refreshInstantButton.addActionListener { refreshInstantTree() }
        resolveGradleButton.addActionListener { resolveFullTransitive() }

        refreshInstantTree()
    }

    fun refreshInstantTree() {
        val snapshot = service.getSnapshot(forceRefresh = true)
        val modNames = (listOf(":") + snapshot.modules.map(ModuleInfo::gradlePath)).distinct()
        moduleCombo.model = DefaultComboBoxModel(modNames.toTypedArray())

        val rootNode = service.treeService.buildInstantProjectTree(snapshot)
        tree.model = DefaultTreeModel(toSwingNode(rootNode))
        expandTopLevels()
        statusLabel.text = "Instant project tree (${snapshot.modules.size} modules). Use 'Resolve Full Transitive' for complete Gradle graph & conflicts."
    }

    private fun resolveFullTransitive() {
        val basePath = project.basePath ?: return
        val mod = moduleCombo.selectedItem as? String ?: ":"
        val cfg = configField.text.trim().ifBlank { null }

        resolveGradleButton.isEnabled = false
        resolveGradleButton.text = "Resolving..."
        statusLabel.text = "Running Gradle dependencies task for $mod (this may take a few seconds)..."

        ApplicationManager.getApplication().executeOnPooledThread {
            val result = service.treeService.resolveFullGradleTree(File(basePath), mod, cfg)
            SwingUtilities.invokeLater {
                resolveGradleButton.isEnabled = true
                resolveGradleButton.text = "Resolve Full Transitive (Gradle)"
                result.onSuccess { rootNode ->
                    tree.model = DefaultTreeModel(toSwingNode(rootNode))
                    expandTopLevels()
                    statusLabel.text = "Resolved full Gradle transitive tree for $mod (red = version conflict, gray (*) = repeated subtree)."
                }.onFailure { err ->
                    statusLabel.text = "Gradle resolution error: ${err.message}"
                }
            }
        }
    }

    private fun expandTopLevels() {
        for (i in 0 until minOf(tree.rowCount, 12)) {
            tree.expandRow(i)
        }
    }

    private fun toSwingNode(node: DependencyTreeNode): DefaultMutableTreeNode {
        val swing = DefaultMutableTreeNode(node)
        node.children.forEach { swing.add(toSwingNode(it)) }
        return swing
    }
}
