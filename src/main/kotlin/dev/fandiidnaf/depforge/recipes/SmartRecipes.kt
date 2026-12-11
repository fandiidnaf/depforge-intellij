package dev.fandiidnaf.depforge.recipes

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dev.fandiidnaf.depforge.model.LibraryCategory

data class RecipePlugin(
    val pluginId: String,
    val alias: String,
    val applyByDefault: Boolean = true,
    val note: String? = null
)

data class RecipeArtifact(
    val groupId: String,
    val artifactId: String,
    val alias: String,
    val defaultConfiguration: String = "implementation",
    val kmpSourceSet: String = "commonMain",
    val androidOnly: Boolean = false,
    val isBom: Boolean = false,
    val isBomMember: Boolean = false,
    val requiredByDefault: Boolean = false,
    val description: String = ""
)

data class SmartRecipe(
    val id: String,
    val name: String,
    val category: LibraryCategory,
    val summary: String,
    val keywords: List<String>,
    val kmpSupported: Boolean,
    val versionGroupKey: String,
    val plugins: List<RecipePlugin> = emptyList(),
    val artifacts: List<RecipeArtifact> = emptyList(),
    val docsUrl: String? = null
)

object SmartRecipeCatalog {
    private val recipes: List<SmartRecipe> by lazy { loadBundledRecipes() }

    fun all(): List<SmartRecipe> = recipes

    fun search(query: String): List<SmartRecipe> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return recipes
        val tokens = q.split(' ', '-', ':', '.').filter { it.isNotBlank() }
        return recipes.filter { recipe ->
            val haystack = buildString {
                append(recipe.id).append(' ')
                append(recipe.name).append(' ')
                append(recipe.summary).append(' ')
                append(recipe.keywords.joinToString(" ")).append(' ')
                recipe.plugins.forEach { append(it.pluginId).append(' ') }
                recipe.artifacts.forEach { append(it.groupId).append(':').append(it.artifactId).append(' ') }
            }.lowercase()
            tokens.all { haystack.contains(it) }
        }
    }

    private fun loadBundledRecipes(): List<SmartRecipe> {
        val stream = SmartRecipeCatalog::class.java.getResourceAsStream("/recipes/smart_recipes.json")
            ?: return emptyList()
        val json = stream.bufferedReader().use { it.readText() }
        val type = object : TypeToken<List<SmartRecipe>>() {}.type
        val raw = runCatching { Gson().fromJson<List<SmartRecipe>>(json, type) }.getOrElse { emptyList() }
        // Gson bypasses Kotlin default parameter values for omitted JSON keys and can leave collections null.
        return raw.map { r ->
            @Suppress("USELESS_ELVIS")
            r.copy(
                keywords = r.keywords ?: emptyList(),
                plugins = r.plugins ?: emptyList(),
                artifacts = r.artifacts ?: emptyList()
            )
        }
    }
}
