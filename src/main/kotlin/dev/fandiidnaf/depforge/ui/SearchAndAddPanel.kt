package dev.fandiidnaf.depforge.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.JBSplitter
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
import dev.fandiidnaf.depforge.model.RepoSource
import dev.fandiidnaf.depforge.recipes.RecipeArtifact
import dev.fandiidnaf.depforge.recipes.RecipePlugin
import dev.fandiidnaf.depforge.recipes.SmartRecipe
import dev.fandiidnaf.depforge.recipes.SmartRecipeCatalog
import dev.fandiidnaf.depforge.repo.ResolvedRecipeMatch
import dev.fandiidnaf.depforge.service.DepForgeProjectService
import dev.fandiidnaf.depforge.settings.DepForgeSettings
import dev.fandiidnaf.depforge.tree.DependencyTreeNode
import dev.fandiidnaf.depforge.writer.InsertionPlanRequest
import dev.fandiidnaf.depforge.writer.InsertionPlanner
import dev.fandiidnaf.depforge.writer.PlannedDependencyInsert
import dev.fandiidnaf.depforge.writer.PlannedPluginInsert
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridLayout
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JEditorPane
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.event.HyperlinkEvent
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel

private enum class SearchFilter(val label: String) {
    ALL("All"),
    RECIPES("Recipes"),
    MAVEN_CENTRAL("Maven Central"),
    GOOGLE("Google Maven"),
    PLUGINS("Plugins"),
    BOMS("BOMs"),
    JITPACK("JitPack")
}

private sealed class SearchListItem {
    data class RecipeItem(val match: ResolvedRecipeMatch) : SearchListItem()
    data class ArtifactItem(val artifact: ArtifactCoordinate) : SearchListItem()
}

class SearchAndAddPanel(
    private val project: Project,
    private val service: DepForgeProjectService,
    private val onAfterApplied: () -> Unit
) : JPanel(BorderLayout(8, 8)) {

    private val searchField = SearchTextField().apply {
        textEditor.emptyText.text = "Search Maven Central, Google Maven, Gradle Plugins, JitPack, or group:artifact..."
    }
    private val searchButton = JButton("Search", AllIcons.Actions.Search)
    private val preReleaseCheckbox = JBCheckBox("Pre-releases", DepForgeSettings.getInstance().state.includePreReleasesByDefault)
    private val refreshProjectButton = JButton(AllIcons.Actions.Refresh).apply {
        toolTipText = "Refresh detected modules, catalog, and project versions"
    }

    private val constraintsBar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply { isOpaque = false }
    private val moduleCombo = JComboBox<ModuleInfo>()
    private val sourceSetCombo = JComboBox<String>()
    private val configCombo = JComboBox(
        arrayOf("implementation", "api", "ksp", "kapt", "compileOnly", "runtimeOnly", "testImplementation", "androidTestImplementation", "debugImplementation")
    )
    private val useCatalogCheckbox = JBCheckBox("TOML Catalog", true)

    private var activeFilter: SearchFilter = SearchFilter.ALL
    private val filterBar = FilterChipBar(
        SearchFilter.entries.map { it to it.label },
        SearchFilter.ALL
    ) { filter ->
        activeFilter = filter
        applyFilterToResults()
    }

    private val leftCardLayout = CardLayout()
    private val leftCardPanel = JPanel(leftCardLayout)
    private val allSearchItems = mutableListOf<SearchListItem>()
    private val resultsModel = DefaultListModel<SearchListItem>()
    private val resultsList = JBList(resultsModel)
    private val backToQuickStartBtn = JButton("Quick-Start Recipes", AllIcons.Actions.Back)

    private val detailTitleLabel = JBLabel("Select a recipe, library, BOM, or plugin").apply {
        font = font.deriveFont(Font.BOLD, font.size2D + 1.5f)
    }
    private val versionCombo = JComboBox<String>()
    private val compatBadge = PillBadge("Ready")
    private val declareInRootCheckbox = JBCheckBox("Declare in root (apply false)", DepForgeSettings.getInstance().state.declarePluginsInRootByDefault)
    private val applyInModuleCheckbox = JBCheckBox("Apply in target module", DepForgeSettings.getInstance().state.applyPluginsInModuleByDefault)
    private val pluginPolicyRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply { isOpaque = false }

    private val optionsCheckboxesPanel = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = JBUI.Borders.empty(6)
    }

    private val liveCodePane = JEditorPane("text/html", DiffHtmlRenderer.renderMultiFilePreview(emptyList())).apply {
        isEditable = false
        putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
    }
    private val docsPane = JEditorPane("text/html", "<html><body style='font-family:sans-serif;padding:10px;color:gray;'>Select an artifact to inspect POM metadata, KMP targets, and GitHub README.</body></html>").apply {
        isEditable = false
        putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
        addHyperlinkListener { e ->
            if (e.eventType == HyperlinkEvent.EventType.ACTIVATED && e.url != null) {
                BrowserUtil.browse(e.url)
            }
        }
    }
    private val preInstallTree = Tree(DefaultMutableTreeNode("Select an artifact to inspect transitive dependencies"))

    private val forgeQueue = ForgeQueueModel()
    private val stageQueueButton = JButton("+ Stage to Queue").apply { isEnabled = false }
    private val applyQueueButton = JButton("Apply Queue (0)").apply { isVisible = false }
    private val clearQueueButton = JButton("Clear").apply { isVisible = false }
    private val applyNowButton = JButton("Preview & Apply").apply { isEnabled = false }

    private var snapshot: ProjectSnapshot = service.getSnapshot()
    private var selectedItem: SearchListItem? = null
    private val recipePluginCheckboxes = mutableListOf<Pair<RecipePlugin, JBCheckBox>>()
    private val recipeArtifactCheckboxes = mutableListOf<Pair<RecipeArtifact, JBCheckBox>>()
    private val bomMemberCheckboxes = mutableListOf<Pair<BomMember, JBCheckBox>>()

    init {
        border = JBUI.Borders.empty(8)
        buildLayout()
        reloadProjectSnapshot(force = false)
        wireEvents()
    }

    private fun buildLayout() {
        // Top Header Strip
        val header = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.emptyBottom(6)
        }

        val searchRow = JPanel(BorderLayout(6, 0)).apply { isOpaque = false }
        searchRow.add(searchField, BorderLayout.CENTER)
        val searchRight = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply { isOpaque = false }
        searchRight.add(searchButton)
        searchRight.add(preReleaseCheckbox)
        searchRight.add(refreshProjectButton)
        searchRight.add(constraintsBar)
        searchRow.add(searchRight, BorderLayout.EAST)
        header.add(searchRow)

        val secondRow = JPanel(BorderLayout(8, 0)).apply {
            isOpaque = false
            border = JBUI.Borders.emptyTop(4)
        }
        secondRow.add(filterBar, BorderLayout.CENTER)

        val targetBar = JPanel(FlowLayout(FlowLayout.RIGHT, 5, 0)).apply { isOpaque = false }
        targetBar.add(JBLabel("Module:"))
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
        secondRow.add(targetBar, BorderLayout.EAST)
        header.add(secondRow)

        add(header, BorderLayout.NORTH)

        // Left Zone: Quick-Start Cards OR Search Result Cards
        val quickStartPanel = buildQuickStartPanel()
        resultsList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        resultsList.cellRenderer = RichSearchCellRenderer()

        val resultsWrapper = JPanel(BorderLayout(0, 4))
        val resultsTopBar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply { isOpaque = false }
        resultsTopBar.add(backToQuickStartBtn)
        resultsWrapper.add(resultsTopBar, BorderLayout.NORTH)
        resultsWrapper.add(JBScrollPane(resultsList), BorderLayout.CENTER)

        leftCardPanel.add(quickStartPanel, "EMPTY")
        leftCardPanel.add(resultsWrapper, "RESULTS")
        leftCardLayout.show(leftCardPanel, "EMPTY")

        // Center Zone: Inspector + Options + Forge Queue
        val centerPanel = JPanel(BorderLayout(6, 6)).apply {
            border = JBUI.Borders.empty(0, 4)
        }
        val centerTop = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
        }
        val titleRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply { isOpaque = false }
        titleRow.add(detailTitleLabel)
        titleRow.add(JBLabel("Version:"))
        titleRow.add(versionCombo)
        titleRow.add(compatBadge)
        centerTop.add(titleRow)

        pluginPolicyRow.add(declareInRootCheckbox)
        pluginPolicyRow.add(applyInModuleCheckbox)
        pluginPolicyRow.isVisible = false
        centerTop.add(pluginPolicyRow)
        centerPanel.add(centerTop, BorderLayout.NORTH)
        centerPanel.add(JBScrollPane(optionsCheckboxesPanel), BorderLayout.CENTER)

        val queueFooter = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 4)).apply {
            border = BorderFactory.createMatteBorder(1, 0, 0, 0, DepForgeColors.cardBorder)
        }
        queueFooter.add(clearQueueButton)
        queueFooter.add(applyQueueButton)
        queueFooter.add(stageQueueButton)
        queueFooter.add(applyNowButton)
        centerPanel.add(queueFooter, BorderLayout.SOUTH)

        // Right Zone: Live Code Preview / Docs & Links / Transitive Tree
        val rightTabs = JBTabbedPane()
        rightTabs.addTab("Live Code Preview", JBScrollPane(liveCodePane))
        rightTabs.addTab("Docs & Links", JBScrollPane(docsPane))
        rightTabs.addTab("Transitive Tree", JBScrollPane(preInstallTree))

        // 3-Zone Splitter
        val centerRightSplitter = JBSplitter(false, 0.50f).apply {
            firstComponent = centerPanel
            secondComponent = rightTabs
        }
        val mainSplitter = JBSplitter(false, 0.32f).apply {
            firstComponent = leftCardPanel
            secondComponent = centerRightSplitter
        }
        add(mainSplitter, BorderLayout.CENTER)
    }

    private fun buildQuickStartPanel(): JPanel {
        val container = JPanel(BorderLayout(0, 6))
        val intro = JBLabel("Quick-Start Ecosystems (click to load live versions):").apply {
            font = font.deriveFont(Font.BOLD)
            border = JBUI.Borders.empty(4, 4, 2, 4)
        }
        container.add(intro, BorderLayout.NORTH)

        val grid = JPanel(GridLayout(0, 2, 6, 6)).apply {
            border = JBUI.Borders.empty(4)
        }
        SmartRecipeCatalog.all().forEach { recipe ->
            grid.add(createRecipeQuickCard(recipe))
        }
        container.add(JBScrollPane(grid), BorderLayout.CENTER)
        return container
    }

    private fun createRecipeQuickCard(recipe: SmartRecipe): JPanel {
        val card = JPanel(BorderLayout(4, 4)).apply {
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(DepForgeColors.cardBorder, 1, true),
                JBUI.Borders.empty(7, 9)
            )
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        }
        val topRow = JPanel(BorderLayout(4, 0)).apply { isOpaque = false }
        val nameLabel = JBLabel(recipe.name).apply {
            font = font.deriveFont(Font.BOLD)
        }
        val catBadge = PillBadge(recipe.category.displayName, DepForgeColors.recipeBg, DepForgeColors.recipeFg)
        topRow.add(nameLabel, BorderLayout.CENTER)
        topRow.add(catBadge, BorderLayout.EAST)

        val summaryLabel = JBLabel("<html><body style='width:155px;'>${recipe.summary}</body></html>").apply {
            foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
            font = font.deriveFont((font.size2D - 1.5f).coerceAtLeast(10f))
        }
        card.add(topRow, BorderLayout.NORTH)
        card.add(summaryLabel, BorderLayout.CENTER)

        card.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                searchField.text = recipe.id
                performSearch()
            }
        })
        return card
    }

    private fun wireEvents() {
        searchField.textEditor.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER) performSearch()
            }
        })
        searchButton.addActionListener { performSearch() }
        refreshProjectButton.addActionListener { reloadProjectSnapshot(force = true) }
        backToQuickStartBtn.addActionListener { leftCardLayout.show(leftCardPanel, "EMPTY") }
        moduleCombo.addActionListener {
            updateSourceSetCombo()
            updateLiveCodePreview()
        }
        sourceSetCombo.addActionListener { updateLiveCodePreview() }
        configCombo.addActionListener { updateLiveCodePreview() }
        useCatalogCheckbox.addActionListener { updateLiveCodePreview() }
        declareInRootCheckbox.addActionListener { updateLiveCodePreview() }
        applyInModuleCheckbox.addActionListener { updateLiveCodePreview() }

        resultsList.addListSelectionListener {
            if (!it.valueIsAdjusting) {
                onResultSelected(resultsList.selectedValue)
            }
        }
        versionCombo.addActionListener {
            val ver = versionCombo.selectedItem as? String ?: return@addActionListener
            refreshCompatibilityAndMetadataForSelectedVersion(ver)
            updateLiveCodePreview()
        }
        stageQueueButton.addActionListener { stageCurrentSelectionToQueue() }
        clearQueueButton.addActionListener {
            forgeQueue.clear()
            refreshQueueButtons()
        }
        applyQueueButton.addActionListener { applyQueuedItems() }
        applyNowButton.addActionListener { previewAndApplyCurrentItem() }
    }

    fun reloadProjectSnapshot(force: Boolean) {
        snapshot = service.getSnapshot(forceRefresh = force)
        val targets = snapshot.modules.ifEmpty { listOfNotNull(snapshot.rootBuildFile) }
        moduleCombo.model = DefaultComboBoxModel(targets.toTypedArray())
        updateSourceSetCombo()

        constraintsBar.removeAll()
        val c = snapshot.constraints
        c.kotlinVersion?.let { constraintsBar.add(PillBadge("Kotlin $it", DepForgeColors.portalBg, DepForgeColors.portalFg)) }
        c.agpVersion?.let { constraintsBar.add(PillBadge("AGP $it", DepForgeColors.googleBg, DepForgeColors.googleFg)) }
        c.gradleVersion?.let { constraintsBar.add(PillBadge("Gradle $it", DepForgeColors.neutralBg, DepForgeColors.neutralFg)) }
        c.compileSdk?.let { constraintsBar.add(PillBadge("SDK $it", DepForgeColors.neutralBg, DepForgeColors.neutralFg)) }
        constraintsBar.revalidate()
        constraintsBar.repaint()
        updateLiveCodePreview()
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
            leftCardLayout.show(leftCardPanel, "EMPTY")
            return
        }
        searchButton.isEnabled = false
        searchButton.text = "Searching..."

        ApplicationManager.getApplication().executeOnPooledThread {
            val res = service.searchService.search(
                query = q,
                customRepos = snapshot.customRepositories,
                includePreReleases = preReleaseCheckbox.isSelected
            )
            SwingUtilities.invokeLater {
                allSearchItems.clear()
                res.recipes.forEach { allSearchItems.add(SearchListItem.RecipeItem(it)) }
                res.artifacts.forEach { allSearchItems.add(SearchListItem.ArtifactItem(it)) }
                applyFilterToResults()
                leftCardLayout.show(leftCardPanel, "RESULTS")
                searchButton.isEnabled = true
                searchButton.text = "Search"
            }
        }
    }

    private fun applyFilterToResults() {
        resultsModel.clear()
        val filtered = allSearchItems.filter { item ->
            when (activeFilter) {
                SearchFilter.ALL -> true
                SearchFilter.RECIPES -> item is SearchListItem.RecipeItem
                SearchFilter.MAVEN_CENTRAL -> item is SearchListItem.ArtifactItem && item.artifact.repoSource == RepoSource.MAVEN_CENTRAL
                SearchFilter.GOOGLE -> item is SearchListItem.ArtifactItem && item.artifact.repoSource == RepoSource.GOOGLE_MAVEN
                SearchFilter.PLUGINS -> (item is SearchListItem.ArtifactItem && item.artifact.kind == ArtifactKind.GRADLE_PLUGIN) ||
                    (item is SearchListItem.RecipeItem && item.match.recipe.plugins.isNotEmpty())
                SearchFilter.BOMS -> (item is SearchListItem.ArtifactItem && item.artifact.kind == ArtifactKind.BOM) ||
                    (item is SearchListItem.RecipeItem && item.match.recipe.artifacts.any { it.isBom })
                SearchFilter.JITPACK -> item is SearchListItem.ArtifactItem && item.artifact.repoSource == RepoSource.JITPACK
            }
        }
        filtered.forEach(resultsModel::addElement)
        if (resultsModel.size() > 0) {
            resultsList.selectedIndex = 0
        }
    }

    private fun onResultSelected(item: SearchListItem?) {
        selectedItem = item
        recipePluginCheckboxes.clear()
        recipeArtifactCheckboxes.clear()
        bomMemberCheckboxes.clear()
        optionsCheckboxesPanel.removeAll()

        if (item == null) {
            applyNowButton.isEnabled = false
            stageQueueButton.isEnabled = false
            updateLiveCodePreview()
            return
        }
        applyNowButton.isEnabled = true
        stageQueueButton.isEnabled = true

        when (item) {
            is SearchListItem.RecipeItem -> {
                val recipe = item.match.recipe
                detailTitleLabel.text = recipe.name
                val versions = item.match.availableVersions.ifEmpty { listOfNotNull(item.match.resolvedPrimaryVersion) }
                versionCombo.model = DefaultComboBoxModel(versions.toTypedArray())
                item.match.resolvedPrimaryVersion?.let { versionCombo.selectedItem = it }

                val hasPlugins = recipe.plugins.isNotEmpty()
                pluginPolicyRow.isVisible = hasPlugins

                if (hasPlugins) {
                    optionsCheckboxesPanel.add(sectionTitle("Companion Gradle Plugins (2-file apply)"))
                    recipe.plugins.forEach { plugin ->
                        val cb = JBCheckBox("${plugin.pluginId}  (alias: ${plugin.alias})", plugin.applyByDefault).apply {
                            addActionListener { updateLiveCodePreview() }
                        }
                        recipePluginCheckboxes.add(plugin to cb)
                        optionsCheckboxesPanel.add(cb)
                    }
                    optionsCheckboxesPanel.add(Box.createVerticalStrut(6))
                }

                optionsCheckboxesPanel.add(sectionTitle("Artifacts & Source Sets"))
                recipe.artifacts.forEach { art ->
                    val label = "${art.groupId}:${art.artifactId}  [${art.kmpSourceSet} · ${art.defaultConfiguration}] — ${art.description}"
                    val cb = JBCheckBox(label, art.requiredByDefault).apply {
                        addActionListener { updateLiveCodePreview() }
                    }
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
                pluginPolicyRow.isVisible = (art.kind == ArtifactKind.GRADLE_PLUGIN)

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
                            updateLiveCodePreview()
                        }
                    }
                }
                loadDocsAndTreeAsync(art, art.latestVersion)
            }
        }
        optionsCheckboxesPanel.revalidate()
        optionsCheckboxesPanel.repaint()
        updateLiveCodePreview()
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
        docsPane.text = "<html><body style='font-family:sans-serif;padding:8px;'>Loading metadata, BOM members, and documentation...</body></html>"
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
                when (eval.status) {
                    CompatibilityStatus.COMPATIBLE -> compatBadge.updateStyle("Compatible", DepForgeColors.googleBg, DepForgeColors.googleFg)
                    CompatibilityStatus.PRE_RELEASE -> compatBadge.updateStyle("Pre-release", DepForgeColors.bomBg, DepForgeColors.bomFg)
                    CompatibilityStatus.WARNING -> compatBadge.updateStyle(
                        eval.reasons.firstOrNull() ?: "Check Compatibility",
                        DepForgeColors.warningBg,
                        DepForgeColors.warningFg
                    )
                }

                if (selectedItem is SearchListItem.ArtifactItem) {
                    bomMemberCheckboxes.clear()
                    optionsCheckboxesPanel.removeAll()
                    if (isBom && bomMembers.isNotEmpty()) {
                        optionsCheckboxesPanel.add(sectionTitle("BOM Managed Libraries (versionless in TOML)"))
                        bomMembers.take(40).forEach { member ->
                            val cb = JBCheckBox("${member.coordinate} (${member.managedVersion ?: "managed"})", false).apply {
                                addActionListener { updateLiveCodePreview() }
                            }
                            bomMemberCheckboxes.add(member to cb)
                            optionsCheckboxesPanel.add(cb)
                        }
                    } else {
                        optionsCheckboxesPanel.add(sectionTitle("Artifact Coordinate"))
                        optionsCheckboxesPanel.add(JBLabel("${artifact.pluginId ?: artifact.coordinate}:$version"))
                    }
                    optionsCheckboxesPanel.revalidate()
                    optionsCheckboxesPanel.repaint()
                    updateLiveCodePreview()
                }

                docsPane.text = buildString {
                    append("<html><body style='font-family: sans-serif; padding: 8px;'>")
                    append("<h3>${docs.title} <small>(${docs.version})</small></h3>")
                    append("<p><b>Coordinate:</b> <code>${docs.coordinate}</code> &nbsp;|&nbsp; <b>Repo:</b> ${docs.repoSourceName}</p>")
                    if (docs.kmpTargets.isNotEmpty()) {
                        append("<p><b>KMP Targets (.module):</b> ${docs.kmpTargets.joinToString(", ")}</p>")
                    }
                    if (docs.licenses.isNotEmpty()) {
                        append("<p><b>License:</b> ${docs.licenses.joinToString(", ")}</p>")
                    }
                    append("<p>${docs.description}</p>")
                    docs.homepageUrl?.let { append("<p><b>Homepage:</b> <a href='$it'>$it</a></p>") }
                    docs.scmUrl?.let { append("<p><b>SCM:</b> <a href='$it'>$it</a></p>") }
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

    private fun buildCurrentSelectionPlan(targetMod: ModuleInfo): Pair<List<PlannedPluginInsert>, List<PlannedDependencyInsert>>? {
        val selectedVersion = (versionCombo.selectedItem as? String).orEmpty()
        if (selectedVersion.isBlank()) return null
        val selectedSs = (sourceSetCombo.selectedItem as? String)?.takeIf { targetMod.type == ModuleType.KMP && it != "default" }
        val selectedCfg = configCombo.selectedItem as? String ?: "implementation"

        val plugins = mutableListOf<PlannedPluginInsert>()
        val deps = mutableListOf<PlannedDependencyInsert>()

        when (val item = selectedItem) {
            is SearchListItem.RecipeItem -> {
                val recipe = item.match.recipe
                recipePluginCheckboxes.filter { it.second.isSelected }.forEach { (p, _) ->
                    val pVer = item.match.resolvedPluginVersions[p.pluginId] ?: selectedVersion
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
                recipeArtifactCheckboxes.filter { it.second.isSelected }.forEach { (art, _) ->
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
            null -> return null
        }
        return plugins to deps
    }

    private fun updateLiveCodePreview() {
        val targetMod = moduleCombo.selectedItem as? ModuleInfo
        val pair = if (targetMod != null) buildCurrentSelectionPlan(targetMod) else null
        if (targetMod == null || pair == null) {
            liveCodePane.text = DiffHtmlRenderer.renderMultiFilePreview(emptyList())
            return
        }
        val sortMode = DepForgeSettings.getInstance().state.defaultSortMode
        val previews = InsertionPlanner.plan(
            InsertionPlanRequest(
                snapshot = snapshot,
                targetModule = targetMod,
                plugins = pair.first,
                dependencies = pair.second,
                useVersionCatalog = useCatalogCheckbox.isSelected,
                createCatalogIfMissing = DepForgeSettings.getInstance().state.createCatalogIfMissing,
                sortMode = sortMode
            )
        )
        liveCodePane.text = DiffHtmlRenderer.renderMultiFilePreview(
            previews,
            emptyMessage = "All selected items are already present in ${targetMod.gradlePath}."
        )
        liveCodePane.caretPosition = 0
    }

    private fun stageCurrentSelectionToQueue() {
        val targetMod = moduleCombo.selectedItem as? ModuleInfo ?: return
        val pair = buildCurrentSelectionPlan(targetMod) ?: return
        if (pair.first.isEmpty() && pair.second.isEmpty()) return

        val title = detailTitleLabel.text
        forgeQueue.addOrReplace(
            StagedForgeItem(
                id = "${targetMod.gradlePath}:$title",
                label = "$title -> ${targetMod.gradlePath}",
                targetModule = targetMod,
                plugins = pair.first,
                dependencies = pair.second
            )
        )
        refreshQueueButtons()
        service.notifyMessage("DepForge Queue", "Staged $title for ${targetMod.gradlePath} (${forgeQueue.size()} item(s) in queue).")
    }

    private fun refreshQueueButtons() {
        val count = forgeQueue.size()
        applyQueueButton.isVisible = count > 0
        clearQueueButton.isVisible = count > 0
        applyQueueButton.text = "Apply Queue ($count)"
    }

    private fun applyQueuedItems() {
        val items = forgeQueue.all()
        if (items.isEmpty()) return
        val sortMode = DepForgeSettings.getInstance().state.defaultSortMode
        val requests = items.map { item ->
            InsertionPlanRequest(
                snapshot = snapshot,
                targetModule = item.targetModule,
                plugins = item.plugins,
                dependencies = item.dependencies,
                useVersionCatalog = useCatalogCheckbox.isSelected,
                createCatalogIfMissing = DepForgeSettings.getInstance().state.createCatalogIfMissing,
                sortMode = sortMode
            )
        }
        val previews = InsertionPlanner.planBatch(requests)
        if (previews.isEmpty()) {
            service.notifyMessage("DepForge Queue", "All queued items are already present.")
            return
        }
        val dialog = DiffPreviewDialog(project, previews, "DepForge — Apply Queued Changes (${items.size} items)")
        if (dialog.showAndGet()) {
            service.applyChangesAndNotify(previews, "DepForge Batch Applied (${items.size} items)")
            forgeQueue.clear()
            refreshQueueButtons()
            reloadProjectSnapshot(force = true)
            onAfterApplied()
        }
    }

    private fun previewAndApplyCurrentItem() {
        val targetMod = moduleCombo.selectedItem as? ModuleInfo ?: return
        val pair = buildCurrentSelectionPlan(targetMod) ?: return
        val sortMode = DepForgeSettings.getInstance().state.defaultSortMode

        // Resolve KSP version alignment if needed off-EDT when KSP plugin is checked
        val hasKsp = pair.first.any { it.pluginId == "com.google.devtools.ksp" }
        if (hasKsp && !snapshot.constraints.kotlinVersion.isNullOrBlank()) {
            applyNowButton.isEnabled = false
            ApplicationManager.getApplication().executeOnPooledThread {
                val kspVers = service.searchService.pluginPortal.fetchPluginVersions("com.google.devtools.ksp")
                val suggested = CompatibilityEngine.suggestKspVersion(snapshot.constraints.kotlinVersion, kspVers, preReleaseCheckbox.isSelected)
                val adjustedPlugins = pair.first.map { p ->
                    if (p.pluginId == "com.google.devtools.ksp" && suggested != null) p.copy(version = suggested) else p
                }
                SwingUtilities.invokeLater {
                    applyNowButton.isEnabled = true
                    executeSinglePlan(targetMod, adjustedPlugins, pair.second, sortMode)
                }
            }
        } else {
            executeSinglePlan(targetMod, pair.first, pair.second, sortMode)
        }
    }

    private fun executeSinglePlan(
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

    private fun sectionTitle(text: String): JBLabel = JBLabel(text).apply {
        font = font.deriveFont(Font.BOLD)
        border = JBUI.Borders.empty(4, 0, 2, 0)
    }

    private fun toSwingTreeNode(node: DependencyTreeNode): DefaultMutableTreeNode {
        val swingNode = DefaultMutableTreeNode(node.label)
        node.children.forEach { swingNode.add(toSwingTreeNode(it)) }
        return swingNode
    }

    private class RichSearchCellRenderer : ListCellRenderer<SearchListItem> {
        private val card = JPanel(BorderLayout(6, 2))
        private val topRow = JPanel(BorderLayout(6, 0)).apply { isOpaque = false }
        private val bottomRow = JPanel(BorderLayout(6, 0)).apply { isOpaque = false }
        private val titleLabel = JBLabel().apply { font = font.deriveFont(Font.BOLD) }
        private val subtitleLabel = JBLabel().apply {
            font = font.deriveFont((font.size2D - 1.5f).coerceAtLeast(10f))
        }
        private val versionBadge = PillBadge("", DepForgeColors.neutralBg, DepForgeColors.neutralFg)
        private val sourceBadge = PillBadge("", DepForgeColors.neutralBg, DepForgeColors.neutralFg)

        init {
            topRow.add(titleLabel, BorderLayout.CENTER)
            topRow.add(versionBadge, BorderLayout.EAST)
            bottomRow.add(subtitleLabel, BorderLayout.CENTER)
            bottomRow.add(sourceBadge, BorderLayout.EAST)
            card.add(topRow, BorderLayout.NORTH)
            card.add(bottomRow, BorderLayout.SOUTH)
        }

        override fun getListCellRendererComponent(
            list: JList<out SearchListItem>,
            value: SearchListItem?,
            index: Int,
            isSelected: Boolean,
            cellHasFocus: Boolean
        ): Component {
            card.border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, DepForgeColors.cardBorder),
                JBUI.Borders.empty(6, 8)
            )
            card.background = if (isSelected) DepForgeColors.cardSelectedBg else list.background
            titleLabel.foreground = list.foreground
            subtitleLabel.foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND

            when (value) {
                is SearchListItem.RecipeItem -> {
                    val r = value.match.recipe
                    titleLabel.text = r.name
                    subtitleLabel.text = r.summary
                    versionBadge.updateStyle(
                        value.match.resolvedPrimaryVersion ?: "live",
                        DepForgeColors.neutralBg,
                        DepForgeColors.neutralFg
                    )
                    sourceBadge.updateStyle("Recipe", DepForgeColors.recipeBg, DepForgeColors.recipeFg)
                }
                is SearchListItem.ArtifactItem -> {
                    val a = value.artifact
                    titleLabel.text = a.pluginId ?: a.artifactId
                    subtitleLabel.text = a.coordinate
                    versionBadge.updateStyle(a.latestVersion, DepForgeColors.neutralBg, DepForgeColors.neutralFg)
                    val (badgeText, bg, fg) = when {
                        a.kind == ArtifactKind.BOM -> Triple("BOM", DepForgeColors.bomBg, DepForgeColors.bomFg)
                        a.kind == ArtifactKind.GRADLE_PLUGIN -> Triple("Portal", DepForgeColors.portalBg, DepForgeColors.portalFg)
                        a.repoSource == RepoSource.GOOGLE_MAVEN -> Triple("Google", DepForgeColors.googleBg, DepForgeColors.googleFg)
                        a.repoSource == RepoSource.JITPACK -> Triple("JitPack", DepForgeColors.jitpackBg, DepForgeColors.jitpackFg)
                        else -> Triple(a.repoSource.badge, DepForgeColors.mavenBg, DepForgeColors.mavenFg)
                    }
                    sourceBadge.updateStyle(badgeText, bg, fg)
                }
                null -> Unit
            }
            return card
        }
    }
}
