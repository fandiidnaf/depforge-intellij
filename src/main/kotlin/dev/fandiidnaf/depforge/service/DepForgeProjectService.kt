package dev.fandiidnaf.depforge.service

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtil
import dev.fandiidnaf.depforge.DepForgeIdentity
import dev.fandiidnaf.depforge.docs.DocsPreviewService
import dev.fandiidnaf.depforge.model.FileChangePreview
import dev.fandiidnaf.depforge.model.ProjectSnapshot
import dev.fandiidnaf.depforge.project.ProjectAnalyzer
import dev.fandiidnaf.depforge.repo.DefaultHttpTransport
import dev.fandiidnaf.depforge.repo.DiskCache
import dev.fandiidnaf.depforge.repo.FederatedSearchService
import dev.fandiidnaf.depforge.tree.HybridDependencyTreeService
import dev.fandiidnaf.depforge.updater.CentralUpdateScanner
import dev.fandiidnaf.depforge.writer.InsertionPlanner
import java.io.File

@Service(Service.Level.PROJECT)
class DepForgeProjectService(private val project: Project) {

    private val httpTransport = DefaultHttpTransport()
    private val diskCache = DiskCache()

    val searchService = FederatedSearchService(httpTransport, diskCache)
    val docsService = DocsPreviewService(httpTransport, diskCache)
    val updateScanner = CentralUpdateScanner(searchService)
    val treeService = HybridDependencyTreeService(searchService)

    @Volatile
    private var cachedSnapshot: ProjectSnapshot? = null

    fun getSnapshot(forceRefresh: Boolean = false): ProjectSnapshot {
        val current = cachedSnapshot
        if (!forceRefresh && current != null) return current
        val basePath = project.basePath ?: return ProjectSnapshot(
            rootDir = ".",
            rootBuildFile = null,
            settingsFilePath = null,
            versionCatalogPath = null,
            customRepositories = emptyList(),
            modules = emptyList(),
            constraints = dev.fandiidnaf.depforge.model.ProjectConstraints()
        )
        return ProjectAnalyzer.analyze(File(basePath)).also { cachedSnapshot = it }
    }

    fun applyChangesAndNotify(changes: List<FileChangePreview>, actionTitle: String) {
        if (changes.isEmpty()) return
        InsertionPlanner.applyChanges(changes)
        val ioFiles = changes.map { File(it.absolutePath) }.toTypedArray()
        VfsUtil.markDirtyAndRefresh(true, false, false, *ioFiles)
        cachedSnapshot = null

        val filesSummary = changes.joinToString(", ") { it.relativePath }
        NotificationGroupManager.getInstance()
            .getNotificationGroup(DepForgeIdentity.NOTIFICATION_GROUP)
            .createNotification(
                "$actionTitle",
                "Updated: $filesSummary. Run Gradle Sync to apply build changes.",
                NotificationType.INFORMATION
            )
            .notify(project)
    }

    fun notifyMessage(title: String, message: String, type: NotificationType = NotificationType.INFORMATION) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup(DepForgeIdentity.NOTIFICATION_GROUP)
            .createNotification(title, message, type)
            .notify(project)
    }
}
