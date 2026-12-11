package dev.fandiidnaf.depforge.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.panel
import dev.fandiidnaf.depforge.model.SortMode

@Service(Service.Level.APP)
@State(
    name = "DepForgeSettings",
    storages = [Storage("depforge.xml")]
)
class DepForgeSettings : PersistentStateComponent<DepForgeSettings.State> {

    data class State(
        var defaultSortMode: SortMode = SortMode.GROUPED_ALPHA,
        var includePreReleasesByDefault: Boolean = false,
        var declarePluginsInRootByDefault: Boolean = true,
        var applyPluginsInModuleByDefault: Boolean = true,
        var createCatalogIfMissing: Boolean = true,
        var migratedToRightSidebar: Boolean = false
    )

    private var myState = State()

    override fun getState(): State = myState

    override fun loadState(state: State) {
        myState = state
    }

    companion object {
        fun getInstance(): DepForgeSettings =
            ApplicationManager.getApplication().getService(DepForgeSettings::class.java)
    }
}

class DepForgeConfigurable : BoundConfigurable("DepForge") {
    private val settings = DepForgeSettings.getInstance()

    override fun createPanel(): DialogPanel = panel {
        group("Catalog & Build Script Formatting") {
            row("Default sort mode:") {
                comboBox(SortMode.entries)
                    .bindItem(
                        { settings.state.defaultSortMode },
                        { settings.state.defaultSortMode = it ?: SortMode.GROUPED_ALPHA }
                    )
            }
            row {
                checkBox("Create gradle/libs.versions.toml automatically if missing")
                    .bindSelected(settings.state::createCatalogIfMissing)
            }
        }
        group("2-File Gradle Plugin Application") {
            row {
                checkBox("Declare new plugins in root build.gradle(.kts) with apply false")
                    .bindSelected(settings.state::declarePluginsInRootByDefault)
            }
            row {
                checkBox("Apply new plugins in target module build.gradle(.kts)")
                    .bindSelected(settings.state::applyPluginsInModuleByDefault)
            }
        }
        group("Version Resolution") {
            row {
                checkBox("Include alpha / beta / RC pre-releases by default")
                    .bindSelected(settings.state::includePreReleasesByDefault)
            }
        }
    }
}
