package dev.fandiidnaf.depforge.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.fandiidnaf.depforge.bom.BomMember
import dev.fandiidnaf.depforge.bom.BomService
import dev.fandiidnaf.depforge.compat.CompatibilityEngine
import dev.fandiidnaf.depforge.compat.CompatibilityStatus
import dev.fandiidnaf.depforge.model.ArtifactCoordinate
import dev.fandiidnaf.depforge.model.ArtifactKind
import dev.fandiidnaf.depforge.model.ModuleInfo
import dev.fandiidnaf.depforge.model.ModuleType
import dev.fandiidnaf.depforge.model.ProjectSnapshot
import dev.fandiidnaf.depforge.model.SortMode
import dev.fandiidnaf.depforge.repo.ModuleMetadataParser
import dev.fandiidnaf.depforge.service.DepForgeProjectService
import dev.fandiidnaf.depforge.settings.DepForgeSettings
import dev.fandiidnaf.depforge.tree.DependencyTreeNode
import dev.fandiidnaf.depforge.writer.InsertionPlanRequest
import dev.fandiidnaf.depforge.writer.InsertionPlanner
import dev.fandiidnaf.depforge.writer.PlannedDependencyInsert
import dev.fandiidnaf.depforge.writer.PlannedPluginInsert
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JEditorPane
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.event.HyperlinkEvent
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel

private enum class SearchScope(val label: String) {
    ALL("All"),
    LIBRARIES("Libraries"),
    PLUGINS("Plugins"),
    BOMS("BOMs")
}

class SearchAndAddPanel(
    private val project: Project,
    private val service: DepForgeProjectService,
    private val onAfterApplied: () -> Unit
) : JPanel(BorderLayout(6, 6)) {

    private val searchField = SearchTextField().apply {
        textEditor.emptyText.text = "Search dependency, plugin, or group:artifact"
    }
    private val searchButton = JButton("Search")
    private val scopeCombo = JComboBox(SearchScope.entries.toTypedArray()).apply {
        renderer = object : ColoredListCellRenderer<SearchScope>() {
            override fun customizeCellRenderer(list: JList<out SearchScope>, value: SearchScope?, index: Int, selected: Boolean, hasFocus: Boolean) {
                if (value != null) append(value.label)
            }
        }
    }
    private val preReleaseCheckbox = JBCheckBox("Pre-releases", DepForgeSettings.getInstance().state.includePreReleasesByDefault)
    private val refreshProjectButton = JButton(AllIcons.Actions.Refresh).apply {
        toolTipText = "Refresh project modules and version catalog"
    }

    private val constraintsLabel = JBLabel("").apply {
        foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
        font = font.deriveFont((font.size2D - 1f).coerceAtLeast(11f))
    }

    private val moduleCombo = JComboBox<ModuleInfo>()
    private val sourceSetCombo = JComboBox<String>()
    private val configCombo = JComboBox(
        arrayOf("implementation", "api", "ksp", "kapt", "compileOnly", "runtimeOnly", "testImplementation", "androidTestImplementation", "debugImplementation")
    )
    private val useCatalogCheckbox = JBCheckBox("Use libs.versions.toml", true)

    private val listCardLayout = CardLayout()
    private val listCardPanel = JPanel(listCardLayout)
    private var allSearchItems: List<ArtifactCoordinate> = emptyList()
    private val resultsModel = DefaultListModel<ArtifactCoordinate>()
    private val resultsList = JBList(resultsModel)

    private val detailTitleLabel = JBLabel("No selection").apply {
        font = font.deriveFont(Font.BOLD)
    }
    private val versionCombo = JComboBox<String>()
    private val compatLabel = JBLabel("").apply {
        font = font.deriveFont((font.size2D - 1f).coerceAtLeast(11f))
    }
    private val declareInRootCheckbox = JBCheckBox("Declare in root (apply false)", DepForgeSettings.getInstance().state.declarePluginsInRootByDefault)
    private val applyInModuleCheckbox = JBCheckBox("Apply in target module", DepForgeSettings.getInstance().state.applyPluginsInModuleByDefault)
    private val pluginPolicyRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply { isOpaque = false }

    private val optionsPanel = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = JBUI.Borders.empty(6)
    }
    private val docsPane = JEditorPane("text/html", "").apply {
        isEditable = false
        putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
        addHyperlinkListener { e ->
            if (e.eventType == HyperlinkEvent.EventType.ACTIVATED && e.url != null) {
                BrowserUtil.browse(e.url)
            }
        }
    }
    private val preInstallTree = Tree(DefaultMutableTreeNode("Select an artifact to inspect transitive dependencies"))
    private val addButton = JButton("Preview & Add").apply { isEnabled = false }

    private var snapshot: ProjectSnapshot = service.getSnapshot()
    private var selectedArtifact: ArtifactCoordinate? = null
    private val bomMemberCheckboxes = mutableListOf<Pair<BomMember, JBCheckBox>>()

    init {
        border = JBUI.Borders.empty(8)
        buildLayout()
        reloadProjectSnapshot(force = false)
        wireEvents()
    }

    private fun buildLayout() {
        val north = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
        }

        // Row 1: Search input + Search + Refresh
        val searchRow = JPanel(BorderLayout(4, 0)).apply { isOpaque = false }
        searchRow.add(searchField, BorderLayout.CENTER)
        val searchActions = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply { isOpaque = false }
        searchActions.add(searchButton)
        searchActions.add(refreshProjectButton)
        searchRow.add(searchActions, BorderLayout.EAST)
        north.add(searchRow)

        // Row 2: Scope, pre-releases, TOML, & muted project constraints
        val controlsRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 3)).apply { isOpaque = false }
        controlsRow.add(scopeCombo)
        controlsRow.add(preReleaseCheckbox)
        controlsRow.add(useCatalogCheckbox)
        controlsRow.add(constraintsLabel)
        north.add(controlsRow)

        // Row 3: Compact target selectors (clean module name only)
        val targetPanel = JPanel(GridBagLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(0, 0, 4, 0)
        }
        val gbc = GridBagConstraints().apply {
            insets = Insets(1, 2, 1, 4)
            fill = GridBagConstraints.HORIZONTAL
            anchor = GridBagConstraints.WEST
        }
        moduleCombo.renderer = object : ColoredListCellRenderer<ModuleInfo>() {
            override fun customizeCellRenderer(list: JList<out ModuleInfo>, value: ModuleInfo?, index: Int, selected: Boolean, hasFocus: Boolean) {
                if (value == null) return
                append(value.gradlePath, SimpleTextAttributes.REGULAR_ATTRIBUTES)
            }
        }
        gbc.gridx = 0; gbc.gridy = 0; gbc.weightx = 0.0
        targetPanel.add(JBLabel("Module:"), gbc)
        gbc.gridx = 1; gbc.weightx = 1.0
        targetPanel.add(moduleCombo, gbc)
        gbc.gridx = 2; gbc.weightx = 0.0
        targetPanel.add(JBLabel("Source:"), gbc)
        gbc.gridx = 3; gbc.weightx = 0.6
        targetPanel.add(sourceSetCombo, gbc)
        gbc.gridx = 4; gbc.weightx = 0.0
        targetPanel.add(JBLabel("Config:"), gbc)
        gbc.gridx = 5; gbc.weightx = 0.6
        targetPanel.add(configCombo, gbc)
        north.add(targetPanel)
        add(north, BorderLayout.NORTH)

        // Vertical splitter: Top = results/empty state, Bottom = selected options & docs/tree
        val emptyState = buildEmptyState()
        resultsList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        resultsList.cellRenderer = CleanResultCellRenderer()

        listCardPanel.add(emptyState, "EMPTY")
        listCardPanel.add(JBScrollPane(resultsList), "RESULTS")
        listCardLayout.show(listCardPanel, "EMPTY")

        val detailPanel = JPanel(BorderLayout(4, 4)).apply {
            border = JBUI.Borders.emptyTop(4)
        }
        val titleRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply { isOpaque = false }
        titleRow.add(detailTitleLabel)
        titleRow.add(versionCombo)
        titleRow.add(compatLabel)
        detailPanel.add(titleRow, BorderLayout.NORTH)

        pluginPolicyRow.alignmentX = LEFT_ALIGNMENT
        pluginPolicyRow.add(declareInRootCheckbox)
        pluginPolicyRow.add(applyInModuleCheckbox)

        val optionsScroll = JBScrollPane(optionsPanel).apply {
            verticalScrollBar.unitIncrement = 16
        }
        val detailTabs = JBTabbedPane()
        detailTabs.addTab("Options", optionsScroll)
        detailTabs.addTab("Docs", JBScrollPane(docsPane).apply { verticalScrollBar.unitIncrement = 16 })
        detailTabs.addTab("Tree", JBScrollPane(preInstallTree).apply { verticalScrollBar.unitIncrement = 16 })
        detailPanel.add(detailTabs, BorderLayout.CENTER)

        val splitter = JBSplitter(true, 0.44f).apply {
            firstComponent = listCardPanel
            secondComponent = detailPanel
        }
        add(splitter, BorderLayout.CENTER)

        val footer = JPanel(FlowLayout(FlowLayout.RIGHT, 0, 2)).apply { isOpaque = false }
        footer.add(addButton)
        add(footer, BorderLayout.SOUTH)
    }

    private fun buildEmptyState(): JPanel {
        val panel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(16, 10)
        }
        val title = JBLabel("Search across public & project repositories").apply {
            font = font.deriveFont(Font.BOLD)
            alignmentX = LEFT_ALIGNMENT
        }
        val desc = JBLabel("<html>Maven Central, Google Maven, Gradle Plugin Portal, JitPack, and repositories in settings.gradle(.kts).</html>").apply {
            foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
            border = JBUI.Borders.empty(4, 0, 10, 0)
            alignmentX = LEFT_ALIGNMENT
        }
        val examplesRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            isOpaque = false
            alignmentX = LEFT_ALIGNMENT
            add(JBLabel("Try:").apply { foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND })
            listOf("sqldelight", "ktor", "koin", "room", "compose-bom").forEach { keyword ->
                add(ActionLink(keyword) {
                    searchField.text = keyword
                    performSearch()
                })
            }
        }
        panel.add(title)
        panel.add(desc)
        panel.add(examplesRow)
        panel.add(Box.createVerticalGlue())
        return panel
    }

    private fun wireEvents() {
        searchField.textEditor.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER) performSearch()
            }
        })
        searchButton.addActionListener { performSearch() }
        scopeCombo.addActionListener { applyScopeFilter() }
        refreshProjectButton.addActionListener { reloadProjectSnapshot(force = true) }
        moduleCombo.addActionListener { updateSourceSetCombo() }
        resultsList.addListSelectionListener {
            if (!it.valueIsAdjusting) onArtifactSelected(resultsList.selectedValue)
        }
        versionCombo.addActionListener {
            val art = selectedArtifact ?: return@addActionListener
            val ver = versionCombo.selectedItem as? String ?: return@addActionListener
            loadDocsAndTreeAsync(art, ver)
        }
        addButton.addActionListener { previewAndApplyCurrentItem() }
    }

    fun reloadProjectSnapshot(force: Boolean) {
        snapshot = service.getSnapshot(forceRefresh = force)
        val targets = snapshot.modules.ifEmpty { listOfNotNull(snapshot.rootBuildFile) }
        moduleCombo.model = DefaultComboBoxModel(targets.toTypedArray())
        updateSourceSetCombo()

        val c = snapshot.constraints
        val parts = listOfNotNull(
            c.kotlinVersion?.let { "Kotlin $it" },
            c.agpVersion?.let { "AGP $it" },
            c.gradleVersion?.let { "Gradle $it" },
            c.compileSdk?.let { "SDK $it" }
        )
        constraintsLabel.text = if (parts.isEmpty()) "No constraints detected" else parts.joinToString(" · ")
    }

    private fun updateSourceSetCombo() {
        val mod = moduleCombo.selectedItem as? ModuleInfo
        if (mod != null && mod.type == ModuleType.KMP && mod.sourceSets.isNotEmpty()) {
            sourceSetCombo.isEnabled = true
            sourceSetCombo.model = DefaultComboBoxModel(mod.sourceSets.toTypedArray())
        } else {
            sourceSetCombo.isEnabled = false
            sourceSetCombo.model = DefaultComboBoxModel(arrayOf("default"))
        }
    }

    private fun performSearch() {
        val q = searchField.text.trim()
        if (q.isBlank()) {
            listCardLayout.show(listCardPanel, "EMPTY")
            return
        }
        searchButton.isEnabled = false
        searchButton.text = "Searching..."

        ApplicationManager.getApplication().executeOnPooledThread {
            val results = service.searchService.search(
                query = q,
                customRepos = snapshot.customRepositories,
                includePreReleases = preReleaseCheckbox.isSelected
            )
            SwingUtilities.invokeLater {
                allSearchItems = results
                applyScopeFilter()
                listCardLayout.show(listCardPanel, "RESULTS")
                searchButton.isEnabled = true
                searchButton.text = "Search"
            }
        }
    }

    private fun applyScopeFilter() {
        val scope = scopeCombo.selectedItem as? SearchScope ?: SearchScope.ALL
        resultsModel.clear()
        allSearchItems.filter { art ->
            when (scope) {
                SearchScope.ALL -> true
                SearchScope.LIBRARIES -> art.kind == ArtifactKind.LIBRARY
                SearchScope.PLUGINS -> art.kind == ArtifactKind.GRADLE_PLUGIN
                SearchScope.BOMS -> art.kind == ArtifactKind.BOM
            }
        }.forEach(resultsModel::addElement)

        if (resultsModel.size() > 0) {
            resultsList.selectedIndex = 0
        }
    }

    private fun onArtifactSelected(art: ArtifactCoordinate?) {
        selectedArtifact = art
        bomMemberCheckboxes.clear()
        optionsPanel.removeAll()

        if (art == null) {
            addButton.isEnabled = false
            detailTitleLabel.text = "No selection"
            compatLabel.text = ""
            return
        }
        addButton.isEnabled = true
        detailTitleLabel.text = art.pluginId ?: art.artifactId

        versionCombo.model = DefaultComboBoxModel(art.versions.ifEmpty { listOf(art.latestVersion) }.toTypedArray())
        versionCombo.selectedItem = art.latestVersion

        ApplicationManager.getApplication().executeOnPooledThread {
            val allVers = service.searchService.fetchAllVersions(
                groupId = art.groupId,
                artifactId = art.artifactId,
                preferredSource = art.repoSource,
                pluginId = art.pluginId,
                customRepos = snapshot.customRepositories
            )
            val best = if (art.pluginId == "com.google.devtools.ksp") {
                CompatibilityEngine.suggestKspVersion(snapshot.constraints.kotlinVersion, allVers, preReleaseCheckbox.isSelected)
                    ?: art.latestVersion
            } else {
                CompatibilityEngine.selectBestVersion(allVers, snapshot.constraints, preReleaseCheckbox.isSelected)
                    ?: art.latestVersion
            }
            SwingUtilities.invokeLater {
                if (selectedArtifact == art && allVers.isNotEmpty()) {
                    versionCombo.model = DefaultComboBoxModel(allVers.toTypedArray())
                    versionCombo.selectedItem = best
                }
            }
        }
        loadDocsAndTreeAsync(art, art.latestVersion)
    }

    private fun loadDocsAndTreeAsync(artifact: ArtifactCoordinate, version: String) {
        docsPane.text = "<html><body style='font-family:sans-serif;padding:8px;color:gray;'>Loading metadata...</body></html>"
        preInstallTree.model = DefaultTreeModel(DefaultMutableTreeNode("Loading transitive dependencies..."))

        ApplicationManager.getApplication().executeOnPooledThread {
            val pom = service.searchService.fetchPom(artifact.groupId, artifact.artifactId, version, artifact.repoSource, artifact.pluginId)
            val moduleMeta = service.searchService.fetchModuleMetadata(artifact.groupId, artifact.artifactId, version, artifact.repoSource)
            val eval = CompatibilityEngine.evaluate(artifact.groupId, artifact.artifactId, version, snapshot.constraints, pom, moduleMeta)
            val docs = service.docsService.buildDocumentation(artifact, version, pom, moduleMeta)
            val isBom = BomService.isBomArtifact(artifact.groupId, artifact.artifactId, pom)
            val bomMembers = if (isBom) BomService.extractMembers(pom) else emptyList()
            val treeRoot = service.treeService.buildRemoteTransitiveTree(artifact.groupId, artifact.artifactId, version, artifact.repoSource)

            SwingUtilities.invokeLater {
                if (selectedArtifact != artifact) return@invokeLater

                // Auto-suggest KMP source set from real .module metadata & module .kts sourceSets
                val targetMod = moduleCombo.selectedItem as? ModuleInfo
                if (targetMod != null && targetMod.type == ModuleType.KMP && artifact.kind != ArtifactKind.GRADLE_PLUGIN) {
                    ModuleMetadataParser.suggestSourceSet(targetMod.sourceSets, moduleMeta, artifact.artifactId)?.let { suggested ->
                        sourceSetCombo.selectedItem = suggested
                    }
                }

                when (eval.status) {
                    CompatibilityStatus.COMPATIBLE -> {
                        compatLabel.text = "Compatible"
                        compatLabel.foreground = JBColor(0x15803D, 0x86EFAC)
                    }
                    CompatibilityStatus.PRE_RELEASE -> {
                        compatLabel.text = "Pre-release"
                        compatLabel.foreground = JBColor(0xB45309, 0xFCD34D)
                    }
                    CompatibilityStatus.WARNING -> {
                        compatLabel.text = eval.reasons.firstOrNull() ?: "Check compatibility"
                        compatLabel.foreground = UIUtil.getErrorForeground()
                    }
                }

                bomMemberCheckboxes.clear()
                optionsPanel.removeAll()
                if (artifact.kind == ArtifactKind.GRADLE_PLUGIN) {
                    optionsPanel.add(sectionHeader("Gradle Plugin Scope"))
                    optionsPanel.add(pluginPolicyRow)
                } else if (isBom && bomMembers.isNotEmpty()) {
                    optionsPanel.add(sectionHeader("BOM Managed Libraries (versionless in TOML)"))
                    bomMembers.take(40).forEach { member ->
                        val cb = JBCheckBox("${member.coordinate} (${member.managedVersion ?: "managed"})", false).apply {
                            alignmentX = LEFT_ALIGNMENT
                        }
                        bomMemberCheckboxes.add(member to cb)
                        optionsPanel.add(cb)
                    }
                } else {
                    optionsPanel.add(JBLabel("${artifact.coordinate}:$version").apply {
                        alignmentX = LEFT_ALIGNMENT
                    })
                    if (docs.kmpTargets.isNotEmpty()) {
                        optionsPanel.add(Box.createVerticalStrut(4))
                        optionsPanel.add(JBLabel("KMP targets (.module): ${docs.kmpTargets.joinToString(", ")}").apply {
                            foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
                            alignmentX = LEFT_ALIGNMENT
                        })
                    }
                }
                optionsPanel.revalidate()
                optionsPanel.repaint()

                docsPane.text = buildString {
                    append("<html><body style='font-family:sans-serif;padding:6px;'>")
                    append("<b>${docs.title}</b> (${docs.version})<br/>")
                    append("<small>${docs.coordinate} · ${docs.repoSourceName}</small><br/><br/>")
                    if (docs.kmpTargets.isNotEmpty()) {
                        append("<b>KMP Targets:</b> ${docs.kmpTargets.joinToString(", ")}<br/>")
                    }
                    if (docs.licenses.isNotEmpty()) {
                        append("<b>License:</b> ${docs.licenses.joinToString(", ")}<br/>")
                    }
                    append("<p>${docs.description}</p>")
                    docs.homepageUrl?.let { append("<p>Homepage: <a href='$it'>$it</a></p>") }
                    docs.scmUrl?.let { append("<p>Repository: <a href='$it'>$it</a></p>") }
                    if (!docs.readmeSummary.isNullOrBlank()) {
                        append("<hr/><pre style='white-space:pre-wrap;'>${docs.readmeSummary.replace("<", "&lt;")}</pre>")
                    }
                    append("</body></html>")
                }
                docsPane.caretPosition = 0
                preInstallTree.model = DefaultTreeModel(toSwingTreeNode(treeRoot))
            }
        }
    }

    private fun previewAndApplyCurrentItem() {
        val targetMod = moduleCombo.selectedItem as? ModuleInfo ?: return
        val art = selectedArtifact ?: return
        val selectedVersion = (versionCombo.selectedItem as? String).orEmpty()
        if (selectedVersion.isBlank()) return
        val selectedSs = (sourceSetCombo.selectedItem as? String)?.takeIf { targetMod.type == ModuleType.KMP && it != "default" }
        val selectedCfg = configCombo.selectedItem as? String ?: "implementation"
        val sortMode = DepForgeSettings.getInstance().state.defaultSortMode

        val plugins = mutableListOf<PlannedPluginInsert>()
        val deps = mutableListOf<PlannedDependencyInsert>()

        if (art.kind == ArtifactKind.GRADLE_PLUGIN && art.pluginId != null) {
            plugins.add(
                PlannedPluginInsert(
                    pluginId = art.pluginId,
                    version = selectedVersion,
                    declareInRootApplyFalse = declareInRootCheckbox.isSelected,
                    applyInTargetModule = applyInModuleCheckbox.isSelected
                )
            )
        } else {
            val isBom = art.kind == ArtifactKind.BOM || bomMemberCheckboxes.isNotEmpty()
            deps.add(
                PlannedDependencyInsert(
                    groupId = art.groupId,
                    artifactId = art.artifactId,
                    version = selectedVersion,
                    configuration = selectedCfg,
                    targetSourceSet = selectedSs,
                    isBomPlatform = isBom
                )
            )
            bomMemberCheckboxes.filter { it.second.isSelected }.forEach { (member, _) ->
                deps.add(
                    PlannedDependencyInsert(
                        groupId = member.groupId,
                        artifactId = member.artifactId,
                        version = null,
                        configuration = member.defaultConfiguration,
                        targetSourceSet = selectedSs,
                        isBomManagedMember = true,
                        preferredAlias = member.suggestedAlias
                    )
                )
            }
        }

        val previews = InsertionPlanner.plan(
            InsertionPlanRequest(
                snapshot = snapshot,
                targetModule = targetMod,
                plugins = plugins,
                dependencies = deps,
                useVersionCatalog = useCatalogCheckbox.isSelected,
                createCatalogIfMissing = DepForgeSettings.getInstance().state.createCatalogIfMissing,
                sortMode = sortMode
            )
        )
        if (previews.isEmpty()) {
            service.notifyMessage("DepForge", "Selected dependencies/plugins are already present in ${targetMod.gradlePath}.")
            return
        }
        val dialog = DiffPreviewDialog(project, previews, "DepForge — Preview Changes for ${targetMod.gradlePath}")
        if (dialog.showAndGet()) {
            service.applyChangesAndNotify(previews, "DepForge Applied Changes")
            reloadProjectSnapshot(force = true)
            onAfterApplied()
        }
    }

    private fun sectionHeader(text: String): JBLabel = JBLabel(text).apply {
        font = font.deriveFont(Font.BOLD)
        border = JBUI.Borders.empty(4, 0, 2, 0)
        alignmentX = LEFT_ALIGNMENT
    }

    private fun toSwingTreeNode(node: DependencyTreeNode): DefaultMutableTreeNode {
        val swingNode = DefaultMutableTreeNode(node.label)
        node.children.forEach { swingNode.add(toSwingTreeNode(it)) }
        return swingNode
    }

    private class CleanResultCellRenderer : ColoredListCellRenderer<ArtifactCoordinate>() {
        override fun customizeCellRenderer(
            list: JList<out ArtifactCoordinate>,
            value: ArtifactCoordinate?,
            index: Int,
            selected: Boolean,
            hasFocus: Boolean
        ) {
            if (value == null) return
            border = JBUI.Borders.empty(4, 6)
            val primary = value.pluginId ?: value.artifactId
            append(primary, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
            append("  ${value.latestVersion}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            val tag = when (value.kind) {
                ArtifactKind.BOM -> "BOM"
                ArtifactKind.GRADLE_PLUGIN -> "Plugin"
                ArtifactKind.LIBRARY -> value.repoSource.displayName
            }
            append("  · ${value.groupId} ($tag)", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
        }
    }
}
