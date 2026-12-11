package dev.fandiidnaf.depforge.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import dev.fandiidnaf.depforge.bom.BomMember
import dev.fandiidnaf.depforge.bom.BomService
import dev.fandiidnaf.depforge.compat.CompatibilityEngine
import dev.fandiidnaf.depforge.compat.CompatibilityStatus
import dev.fandiidnaf.depforge.model.ArtifactCoordinate
import dev.fandiidnaf.depforge.model.ArtifactKind
import dev.fandiidnaf.depforge.model.ModuleInfo
import dev.fandiidnaf.depforge.model.ModuleType
import dev.fandiidnaf.depforge.model.ProjectSnapshot
import dev.fandiidnaf.depforge.repo.ResolvedRecipeMatch
import dev.fandiidnaf.depforge.service.DepForgeProjectService
import dev.fandiidnaf.depforge.settings.DepForgeSettings
import dev.fandiidnaf.depforge.tree.DependencyTreeNode
import dev.fandiidnaf.depforge.writer.InsertionPlanRequest
import dev.fandiidnaf.depforge.writer.InsertionPlanner
import dev.fandiidnaf.depforge.writer.PlannedDependencyInsert
import dev.fandiidnaf.depforge.writer.PlannedPluginInsert
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import javax.swing.BoxLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JEditorPane
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JSplitPane
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel

private sealed class SearchListItem {
    data class RecipeItem(val match: ResolvedRecipeMatch) : SearchListItem()
    data class ArtifactItem(val artifact: ArtifactCoordinate) : SearchListItem()
}

class SearchAndAddPanel(
    private val project: Project,
    private val service: DepForgeProjectService,
    private val onAfterApplied: () -> Unit
) : JPanel(BorderLayout(8, 8)) {

    private val searchField = SearchTextField()
    private val searchButton = JButton("Search")
    private val preReleaseCheckbox = JBCheckBox("Include pre-releases", DepForgeSettings.getInstance().state.includePreReleasesByDefault)
    private val refreshProjectButton = JButton("Refresh Project")

    private val moduleCombo = JComboBox<ModuleInfo>()
    private val sourceSetCombo = JComboBox<String>()
    private val configCombo = JComboBox(arrayOf("implementation", "api", "ksp", "kapt", "compileOnly", "runtimeOnly", "testImplementation", "androidTestImplementation", "debugImplementation"))
    private val constraintsLabel = JBLabel("")

    private val resultsModel = DefaultListModel<SearchListItem>()
    private val resultsList = JBList(resultsModel)

    private val detailTitleLabel = JBLabel("Select a library, plugin, or recipe")
    private val versionCombo = JComboBox<String>()
    private val compatLabel = JBLabel("")
    private val declareInRootCheckbox = JBCheckBox("Declare plugin in root build.gradle(.kts) (apply false)", DepForgeSettings.getInstance().state.declarePluginsInRootByDefault)
    private val applyInModuleCheckbox = JBCheckBox("Apply plugin in target module", DepForgeSettings.getInstance().state.applyPluginsInModuleByDefault)
    private val useCatalogCheckbox = JBCheckBox("Use libs.versions.toml", true)

    private val optionsCheckboxesPanel = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
    private val docsPane = JEditorPane("text/html", "").apply {
        isEditable = false
        putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
    }
    private val preInstallTree = Tree(DefaultMutableTreeNode("Select an artifact to inspect transitive dependencies"))
    private val addButton = JButton("Preview Diff & Add to Project").apply { isEnabled = false }

    private var snapshot: ProjectSnapshot = service.getSnapshot()
    private var selectedItem: SearchListItem? = null
    private val recipePluginCheckboxes = mutableListOf<Pair<dev.fandiidnaf.depforge.recipes.RecipePlugin, JBCheckBox>>()
    private val recipeArtifactCheckboxes = mutableListOf<Pair<dev.fandiidnaf.depforge.recipes.RecipeArtifact, JBCheckBox>>()
    private val bomMemberCheckboxes = mutableListOf<Pair<BomMember, JBCheckBox>>()

    init {
        border = JBUI.Borders.empty(8)
        buildLayout()
        reloadProjectSnapshot(force = false)
        wireEvents()
    }

    private fun buildLayout() {
        val northPanel = JPanel(GridBagLayout())
        val gbc = GridBagConstraints().apply {
            insets = Insets(2, 4, 2, 4)
            fill = GridBagConstraints.HORIZONTAL
        }

        gbc.gridx = 0; gbc.gridy = 0; gbc.weightx = 1.0
        northPanel.add(searchField, gbc)
        gbc.gridx = 1; gbc.weightx = 0.0
        northPanel.add(searchButton, gbc)
        gbc.gridx = 2
        northPanel.add(preReleaseCheckbox, gbc)
        gbc.gridx = 3
        northPanel.add(refreshProjectButton, gbc)

        val targetBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        targetBar.add(JBLabel("Target Module:"))
        moduleCombo.renderer = object : ColoredListCellRenderer<ModuleInfo>() {
            override fun customizeCellRenderer(list: JList<out ModuleInfo>, value: ModuleInfo?, index: Int, selected: Boolean, hasFocus: Boolean) {
                if (value == null) return
                append(value.gradlePath, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                append("  [${value.type.badge}]", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            }
        }
        targetBar.add(moduleCombo)
        targetBar.add(JBLabel("Source Set:"))
        targetBar.add(sourceSetCombo)
        targetBar.add(JBLabel("Config:"))
        targetBar.add(configCombo)
        targetBar.add(useCatalogCheckbox)

        gbc.gridx = 0; gbc.gridy = 1; gbc.gridwidth = 4; gbc.weightx = 1.0
        northPanel.add(targetBar, gbc)

        gbc.gridy = 2
        constraintsLabel.foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
        northPanel.add(constraintsLabel, gbc)

        add(northPanel, BorderLayout.NORTH)

        // Left: search results list
        resultsList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        resultsList.cellRenderer = object : ColoredListCellRenderer<SearchListItem>() {
            override fun customizeCellRenderer(list: JList<out SearchListItem>, value: SearchListItem?, index: Int, selected: Boolean, hasFocus: Boolean) {
                when (value) {
                    is SearchListItem.RecipeItem -> {
                        append("[Recipe] ", SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                        append(value.match.recipe.name, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                        value.match.resolvedPrimaryVersion?.let {
                            append("  $it", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                        }
                    }
                    is SearchListItem.ArtifactItem -> {
                        val a = value.artifact
                        val kindTag = when (a.kind) {
                            ArtifactKind.BOM -> "[BOM]"
                            ArtifactKind.GRADLE_PLUGIN -> "[Plugin]"
                            ArtifactKind.LIBRARY -> "[${a.repoSource.badge}]"
                        }
                        append("$kindTag ", SimpleTextAttributes.GRAYED_BOLD_ATTRIBUTES)
                        append(a.pluginId ?: a.coordinate, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                        append("  ${a.latestVersion}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    }
                    null -> Unit
                }
            }
        }

        // Right: detail + options + docs/tree tabs
        val detailPanel = JPanel(BorderLayout(6, 6))
        val detailHeader = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }

        val titleRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        titleRow.add(detailTitleLabel)
        titleRow.add(JBLabel("Version:"))
        titleRow.add(versionCombo)
        titleRow.add(compatLabel)
        detailHeader.add(titleRow)

        val pluginPolicyRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        pluginPolicyRow.add(declareInRootCheckbox)
        pluginPolicyRow.add(applyInModuleCheckbox)
        detailHeader.add(pluginPolicyRow)

        detailPanel.add(detailHeader, BorderLayout.NORTH)

        val subTabs = JBTabbedPane()
        subTabs.addTab("Selection & Options", JBScrollPane(optionsCheckboxesPanel))
        subTabs.addTab("Documentation", JBScrollPane(docsPane))
        subTabs.addTab("Pre-install Tree", JBScrollPane(preInstallTree))
        detailPanel.add(subTabs, BorderLayout.CENTER)

        val actionFooter = JPanel(FlowLayout(FlowLayout.RIGHT))
        actionFooter.add(addButton)
        detailPanel.add(actionFooter, BorderLayout.SOUTH)

        val split = JSplitPane(
            JSplitPane.HORIZONTAL_SPLIT,
            JBScrollPane(resultsList),
            detailPanel
        ).apply {
            dividerLocation = 380
            resizeWeight = 0.4
        }
        add(split, BorderLayout.CENTER)
    }

    private fun wireEvents() {
        searchField.textEditor.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER) performSearch()
            }
        })
        searchButton.addActionListener { performSearch() }
        refreshProjectButton.addActionListener { reloadProjectSnapshot(force = true) }
        moduleCombo.addActionListener { updateSourceSetCombo() }
        resultsList.addListSelectionListener {
            if (!it.valueIsAdjusting) {
                onResultSelected(resultsList.selectedValue)
            }
        }
        versionCombo.addActionListener {
            val ver = versionCombo.selectedItem as? String ?: return@addActionListener
            refreshCompatibilityAndMetadataForSelectedVersion(ver)
        }
        addButton.addActionListener { previewAndApplySelected() }
    }

    fun reloadProjectSnapshot(force: Boolean) {
        snapshot = service.getSnapshot(forceRefresh = force)
        val targets = snapshot.modules.ifEmpty { listOfNotNull(snapshot.rootBuildFile) }
        moduleCombo.model = DefaultComboBoxModel(targets.toTypedArray())
        updateSourceSetCombo()

        val c = snapshot.constraints
        constraintsLabel.text = "Detected: Kotlin=${c.kotlinVersion ?: "?"} | AGP=${c.agpVersion ?: "?"} | Gradle=${c.gradleVersion ?: "?"} | compileSdk=${c.compileSdk ?: "?"} | Catalog=${if (c.usesVersionCatalog) "Yes" else "No"}"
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
        if (q.isBlank()) return
        searchButton.isEnabled = false
        searchButton.text = "Searching..."

        ApplicationManager.getApplication().executeOnPooledThread {
            val res = service.searchService.search(
                query = q,
                customRepos = snapshot.customRepositories,
                includePreReleases = preReleaseCheckbox.isSelected
            )
            SwingUtilities.invokeLater {
                resultsModel.clear()
                res.recipes.forEach { resultsModel.addElement(SearchListItem.RecipeItem(it)) }
                res.artifacts.forEach { resultsModel.addElement(SearchListItem.ArtifactItem(it)) }
                searchButton.isEnabled = true
                searchButton.text = "Search"
                if (resultsModel.size() > 0) {
                    resultsList.selectedIndex = 0
                }
            }
        }
    }

    private fun onResultSelected(item: SearchListItem?) {
        selectedItem = item
        recipePluginCheckboxes.clear()
        recipeArtifactCheckboxes.clear()
        bomMemberCheckboxes.clear()
        optionsCheckboxesPanel.removeAll()

        if (item == null) {
            addButton.isEnabled = false
            return
        }
        addButton.isEnabled = true

        when (item) {
            is SearchListItem.RecipeItem -> {
                val recipe = item.match.recipe
                detailTitleLabel.text = recipe.name
                val versions = item.match.availableVersions.ifEmpty { listOfNotNull(item.match.resolvedPrimaryVersion) }
                versionCombo.model = DefaultComboBoxModel(versions.toTypedArray())
                item.match.resolvedPrimaryVersion?.let { versionCombo.selectedItem = it }

                val hasPlugins = recipe.plugins.isNotEmpty()
                declareInRootCheckbox.isVisible = hasPlugins
                applyInModuleCheckbox.isVisible = hasPlugins

                if (hasPlugins) {
                    optionsCheckboxesPanel.add(JBLabel("Companion Gradle Plugins:").apply { border = JBUI.Borders.empty(4, 0) })
                    recipe.plugins.forEach { plugin ->
                        val cb = JBCheckBox("${plugin.pluginId} (alias: ${plugin.alias})", plugin.applyByDefault)
                        recipePluginCheckboxes.add(plugin to cb)
                        optionsCheckboxesPanel.add(cb)
                    }
                }

                optionsCheckboxesPanel.add(JBLabel("Artifacts / Source Sets:").apply { border = JBUI.Borders.empty(6, 0, 2, 0) })
                recipe.artifacts.forEach { art ->
                    val label = "${art.groupId}:${art.artifactId}  [${art.kmpSourceSet} | ${art.defaultConfiguration}] — ${art.description}"
                    val cb = JBCheckBox(label, art.requiredByDefault)
                    recipeArtifactCheckboxes.add(art to cb)
                    optionsCheckboxesPanel.add(cb)
                }

                val firstArt = recipe.artifacts.firstOrNull()
                if (firstArt != null && item.match.resolvedPrimaryVersion != null) {
                    loadDocsAndTreeAsync(
                        ArtifactCoordinate(firstArt.groupId, firstArt.artifactId, item.match.resolvedPrimaryVersion),
                        item.match.resolvedPrimaryVersion
                    )
                }
            }
            is SearchListItem.ArtifactItem -> {
                val art = item.artifact
                detailTitleLabel.text = art.pluginId ?: art.coordinate
                val isPlugin = art.kind == ArtifactKind.GRADLE_PLUGIN
                declareInRootCheckbox.isVisible = isPlugin
                applyInModuleCheckbox.isVisible = isPlugin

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
                    val best = CompatibilityEngine.selectBestVersion(allVers, snapshot.constraints, preReleaseCheckbox.isSelected)
                        ?: art.latestVersion
                    SwingUtilities.invokeLater {
                        if (selectedItem == item && allVers.isNotEmpty()) {
                            versionCombo.model = DefaultComboBoxModel(allVers.toTypedArray())
                            versionCombo.selectedItem = best
                        }
                    }
                }
                loadDocsAndTreeAsync(art, art.latestVersion)
            }
        }
        optionsCheckboxesPanel.revalidate()
        optionsCheckboxesPanel.repaint()
    }

    private fun refreshCompatibilityAndMetadataForSelectedVersion(version: String) {
        when (val item = selectedItem) {
            is SearchListItem.ArtifactItem -> loadDocsAndTreeAsync(item.artifact, version)
            is SearchListItem.RecipeItem -> {
                val first = item.match.recipe.artifacts.firstOrNull() ?: return
                loadDocsAndTreeAsync(ArtifactCoordinate(first.groupId, first.artifactId, version), version)
            }
            null -> Unit
        }
    }

    private fun loadDocsAndTreeAsync(artifact: ArtifactCoordinate, version: String) {
        docsPane.text = "<html><body>Loading metadata, BOM members, and documentation...</body></html>"
        preInstallTree.model = DefaultTreeModel(DefaultMutableTreeNode("Loading transitive dependencies for ${artifact.coordinate}:$version..."))

        ApplicationManager.getApplication().executeOnPooledThread {
            val pom = service.searchService.fetchPom(artifact.groupId, artifact.artifactId, version, artifact.repoSource, artifact.pluginId)
            val moduleMeta = service.searchService.fetchModuleMetadata(artifact.groupId, artifact.artifactId, version, artifact.repoSource)
            val eval = CompatibilityEngine.evaluate(artifact.groupId, artifact.artifactId, version, snapshot.constraints, pom, moduleMeta)
            val docs = service.docsService.buildDocumentation(artifact, version, pom, moduleMeta)
            val isBom = BomService.isBomArtifact(artifact.groupId, artifact.artifactId, pom)
            val bomMembers = if (isBom) BomService.extractMembers(pom) else emptyList()
            val treeRoot = service.treeService.buildRemoteTransitiveTree(artifact.groupId, artifact.artifactId, version, artifact.repoSource)

            SwingUtilities.invokeLater {
                compatLabel.text = when (eval.status) {
                    CompatibilityStatus.COMPATIBLE -> "● Compatible"
                    CompatibilityStatus.PRE_RELEASE -> "◐ Pre-release"
                    CompatibilityStatus.WARNING -> "▲ ${eval.reasons.firstOrNull().orEmpty()}"
                }

                if (selectedItem is SearchListItem.ArtifactItem) {
                    bomMemberCheckboxes.clear()
                    optionsCheckboxesPanel.removeAll()
                    if (isBom && bomMembers.isNotEmpty()) {
                        optionsCheckboxesPanel.add(JBLabel("BOM Detected — select managed libraries to add (versionless in TOML):"))
                        bomMembers.take(40).forEach { member ->
                            val cb = JBCheckBox("${member.coordinate} (${member.managedVersion ?: "managed"})", false)
                            bomMemberCheckboxes.add(member to cb)
                            optionsCheckboxesPanel.add(cb)
                        }
                    } else {
                        optionsCheckboxesPanel.add(JBLabel("Target: ${artifact.pluginId ?: artifact.coordinate}:$version"))
                    }
                    optionsCheckboxesPanel.revalidate()
                    optionsCheckboxesPanel.repaint()
                }

                docsPane.text = buildString {
                    append("<html><body style='font-family: sans-serif; padding: 6px;'>")
                    append("<h3>${docs.title} <small>(${docs.version})</small></h3>")
                    append("<p><b>Coordinate:</b> <code>${docs.coordinate}</code> &nbsp;|&nbsp; <b>Repo:</b> ${docs.repoSourceName}</p>")
                    if (docs.kmpTargets.isNotEmpty()) {
                        append("<p><b>KMP Targets (.module):</b> ${docs.kmpTargets.joinToString(", ")}</p>")
                    }
                    if (docs.licenses.isNotEmpty()) {
                        append("<p><b>License:</b> ${docs.licenses.joinToString(", ")}</p>")
                    }
                    append("<p>${docs.description}</p>")
                    docs.homepageUrl?.let { append("<p><b>Homepage:</b> $it</p>") }
                    docs.scmUrl?.let { append("<p><b>SCM:</b> $it</p>") }
                    if (!docs.readmeSummary.isNullOrBlank()) {
                        append("<hr/><h4>README Excerpt</h4><pre style='white-space: pre-wrap;'>${docs.readmeSummary.replace("<", "&lt;")}</pre>")
                    }
                    append("</body></html>")
                }
                docsPane.caretPosition = 0
                preInstallTree.model = DefaultTreeModel(toSwingTreeNode(treeRoot))
            }
        }
    }

    private fun previewAndApplySelected() {
        val targetMod = moduleCombo.selectedItem as? ModuleInfo ?: return
        val selectedVersion = (versionCombo.selectedItem as? String).orEmpty()
        val selectedSs = (sourceSetCombo.selectedItem as? String)?.takeIf { targetMod.type == ModuleType.KMP && it != "default" }
        val selectedCfg = configCombo.selectedItem as? String ?: "implementation"
        val sortMode = DepForgeSettings.getInstance().state.defaultSortMode

        val plugins = mutableListOf<PlannedPluginInsert>()
        val deps = mutableListOf<PlannedDependencyInsert>()

        when (val item = selectedItem) {
            is SearchListItem.RecipeItem -> {
                val recipe = item.match.recipe
                val selectedPlugins = recipePluginCheckboxes.filter { it.second.isSelected }.map { it.first }
                val selectedArtifacts = recipeArtifactCheckboxes.filter { it.second.isSelected }.map { it.first }

                addButton.isEnabled = false
                addButton.text = "Preparing preview..."
                ApplicationManager.getApplication().executeOnPooledThread {
                    selectedPlugins.forEach { p ->
                        val pVer = if (p.pluginId == "com.google.devtools.ksp") {
                            val kspVers = service.searchService.pluginPortal.fetchPluginVersions(p.pluginId)
                            CompatibilityEngine.suggestKspVersion(snapshot.constraints.kotlinVersion, kspVers, preReleaseCheckbox.isSelected) ?: selectedVersion
                        } else {
                            item.match.resolvedPluginVersions[p.pluginId] ?: selectedVersion
                        }
                        plugins.add(
                            PlannedPluginInsert(
                                pluginId = p.pluginId,
                                version = pVer,
                                preferredAlias = p.alias,
                                declareInRootApplyFalse = declareInRootCheckbox.isSelected,
                                applyInTargetModule = applyInModuleCheckbox.isSelected
                            )
                        )
                    }
                    selectedArtifacts.forEach { art ->
                        val targetSs = if (targetMod.type == ModuleType.KMP) art.kmpSourceSet else null
                        deps.add(
                            PlannedDependencyInsert(
                                groupId = art.groupId,
                                artifactId = art.artifactId,
                                version = if (art.isBomMember) null else selectedVersion,
                                configuration = art.defaultConfiguration,
                                targetSourceSet = targetSs,
                                isBomPlatform = art.isBom,
                                isBomManagedMember = art.isBomMember,
                                preferredAlias = art.alias,
                                sharedVersionKey = recipe.versionGroupKey
                            )
                        )
                    }
                    SwingUtilities.invokeLater {
                        addButton.isEnabled = true
                        addButton.text = "Preview Diff & Add to Project"
                        showPlanAndApply(targetMod, plugins, deps, sortMode)
                    }
                }
                return
            }
            is SearchListItem.ArtifactItem -> {
                val art = item.artifact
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
            }
            null -> return
        }

        showPlanAndApply(targetMod, plugins, deps, sortMode)
    }

    private fun showPlanAndApply(
        targetMod: ModuleInfo,
        plugins: List<PlannedPluginInsert>,
        deps: List<PlannedDependencyInsert>,
        sortMode: dev.fandiidnaf.depforge.model.SortMode
    ) {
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

        val dialog = DiffPreviewDialog(project, previews, "DepForge — Confirm Changes to ${targetMod.gradlePath}")
        if (dialog.showAndGet()) {
            service.applyChangesAndNotify(previews, "DepForge Applied Changes")
            reloadProjectSnapshot(force = true)
            onAfterApplied()
        }
    }

    private fun toSwingTreeNode(node: DependencyTreeNode): DefaultMutableTreeNode {
        val swingNode = DefaultMutableTreeNode(node.label)
        node.children.forEach { swingNode.add(toSwingTreeNode(it)) }
        return swingNode
    }
}
