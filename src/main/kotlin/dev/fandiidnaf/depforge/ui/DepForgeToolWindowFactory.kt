package dev.fandiidnaf.depforge.ui

import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.content.ContentFactory
import dev.fandiidnaf.depforge.service.DepForgeProjectService

class DepForgeToolWindowFactory : ToolWindowFactory, DumbAware {

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val depForgeService = project.service<DepForgeProjectService>()
        val tabs = JBTabbedPane()

        lateinit var treePanel: DependencyTreePanel
        lateinit var formatPanel: FormatAndOrganizePanel

        val searchPanel = SearchAndAddPanel(project, depForgeService) {
            treePanel.refreshInstantTree()
            formatPanel.refreshFilesList()
        }
        val updatesPanel = UpdatesPanel(project, depForgeService) {
            searchPanel.reloadProjectSnapshot(force = true)
            treePanel.refreshInstantTree()
        }
        treePanel = DependencyTreePanel(project, depForgeService)
        formatPanel = FormatAndOrganizePanel(project, depForgeService) {
            searchPanel.reloadProjectSnapshot(force = true)
            treePanel.refreshInstantTree()
        }

        tabs.addTab("Search & Add", searchPanel)
        tabs.addTab("Updates", updatesPanel)
        tabs.addTab("Dependency Tree", treePanel)
        tabs.addTab("Format & Organize", formatPanel)

        val content = ContentFactory.getInstance().createContent(tabs, "", false)
        toolWindow.contentManager.addContent(content)
    }
}
