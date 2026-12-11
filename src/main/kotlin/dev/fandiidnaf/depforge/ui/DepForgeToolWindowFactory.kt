package dev.fandiidnaf.depforge.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.service
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.content.ContentFactory
import dev.fandiidnaf.depforge.service.DepForgeProjectService
import dev.fandiidnaf.depforge.settings.DepForgeConfigurable
import dev.fandiidnaf.depforge.settings.DepForgeSettings

class DepForgeToolWindowFactory : ToolWindowFactory, DumbAware {

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val settings = DepForgeSettings.getInstance().state
        if (!settings.migratedToRightSidebar) {
            settings.migratedToRightSidebar = true
            if (toolWindow.anchor != ToolWindowAnchor.RIGHT) {
                toolWindow.setAnchor(ToolWindowAnchor.RIGHT, null)
            }
        }
        val depForgeService = project.service<DepForgeProjectService>()
        val contentFactory = ContentFactory.getInstance()

        lateinit var treePanel: DependencyTreePanel
        lateinit var formatPanel: FormatAndOrganizePanel
        lateinit var searchPanel: SearchAndAddPanel

        val updatesContent = contentFactory.createContent(null, "Updates", false)

        searchPanel = SearchAndAddPanel(project, depForgeService) {
            treePanel.refreshInstantTree()
            formatPanel.refreshFilesList()
        }
        val updatesPanel = UpdatesPanel(
            project = project,
            service = depForgeService,
            onUpdatesCountChanged = { count ->
                updatesContent.displayName = if (count > 0) "Updates ($count)" else "Updates"
            },
            onAfterUpdated = {
                searchPanel.reloadProjectSnapshot(force = true)
                treePanel.refreshInstantTree()
                formatPanel.refreshFilesList()
            }
        )
        updatesContent.component = updatesPanel

        treePanel = DependencyTreePanel(project, depForgeService)
        formatPanel = FormatAndOrganizePanel(project, depForgeService) {
            searchPanel.reloadProjectSnapshot(force = true)
            treePanel.refreshInstantTree()
        }

        val forgeContent = contentFactory.createContent(searchPanel, "Forge", false).apply { isCloseable = false }
        updatesContent.isCloseable = false
        val graphContent = contentFactory.createContent(treePanel, "Tree", false).apply { isCloseable = false }
        val organizerContent = contentFactory.createContent(formatPanel, "Organizer", false).apply { isCloseable = false }

        toolWindow.contentManager.addContent(forgeContent)
        toolWindow.contentManager.addContent(updatesContent)
        toolWindow.contentManager.addContent(graphContent)
        toolWindow.contentManager.addContent(organizerContent)

        toolWindow.setTitleActions(
            listOf(
                object : AnAction("DepForge Settings", "Configure DepForge formatting and defaults", AllIcons.General.Settings), DumbAware {
                    override fun actionPerformed(e: AnActionEvent) {
                        ShowSettingsUtil.getInstance().showSettingsDialog(project, DepForgeConfigurable::class.java)
                    }
                }
            )
        )
    }
}
