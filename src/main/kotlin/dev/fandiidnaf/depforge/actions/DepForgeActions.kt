package dev.fandiidnaf.depforge.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.wm.ToolWindowManager
import dev.fandiidnaf.depforge.catalog.VersionCatalogEngine
import dev.fandiidnaf.depforge.model.FileChangePreview
import dev.fandiidnaf.depforge.service.DepForgeProjectService
import dev.fandiidnaf.depforge.settings.DepForgeSettings
import dev.fandiidnaf.depforge.ui.DiffPreviewDialog
import dev.fandiidnaf.depforge.writer.BuildScriptWriter
import java.io.File

class OpenDepForgeAction : AnAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        ToolWindowManager.getInstance(project).getToolWindow("DepForge")?.show()
    }
}

class OrganizeWithDepForgeAction : AnAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val name = file?.name
        e.presentation.isEnabledAndVisible = name != null &&
            (name.endsWith(".versions.toml") || name == "build.gradle.kts" || name == "build.gradle")
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val vf = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val service = project.service<DepForgeProjectService>()
        val ioFile = File(vf.path)
        if (!ioFile.isFile) return

        val sortMode = DepForgeSettings.getInstance().state.defaultSortMode
        val original = ioFile.readText()
        val updated = if (ioFile.name.endsWith(".toml")) {
            VersionCatalogEngine.organize(original, sortMode)
        } else {
            BuildScriptWriter.organizeDependencies(original, sortMode)
        }

        if (updated == original) {
            service.notifyMessage("DepForge", "${ioFile.name} is already organized (${sortMode.displayName}).")
            return
        }

        val rootDir = project.basePath?.let(::File) ?: ioFile.parentFile
        val preview = listOf(
            FileChangePreview(
                relativePath = runCatching { ioFile.relativeTo(rootDir).path }.getOrElse { ioFile.name },
                absolutePath = ioFile.absolutePath,
                originalContent = original,
                updatedContent = updated
            )
        )
        val dialog = DiffPreviewDialog(project, preview, "DepForge — Organize ${ioFile.name}")
        if (dialog.showAndGet()) {
            service.applyChangesAndNotify(preview, "DepForge Organized ${ioFile.name}")
        }
    }
}
