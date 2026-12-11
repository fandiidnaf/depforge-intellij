package dev.fandiidnaf.depforge.repo

import com.google.gson.JsonParser

data class ModuleMetadataInfo(
    val kmpTargets: List<String> = emptyList(),
    val minJvmVersion: String? = null,
    val variantDependencies: List<PomDependency> = emptyList(),
    val hasGradleMetadata: Boolean = false
)

object ModuleMetadataParser {

    fun parse(jsonText: String): ModuleMetadataInfo {
        return runCatching {
            val root = JsonParser.parseString(jsonText).asJsonObject
            val variants = root.getAsJsonArray("variants") ?: return ModuleMetadataInfo(hasGradleMetadata = true)

            val targets = linkedSetOf<String>()
            var minJvm: String? = null
            val deps = linkedMapOf<String, PomDependency>()

            for (el in variants) {
                val obj = el.asJsonObject
                val attrs = obj.getAsJsonObject("attributes")
                if (attrs != null) {
                    val kmpType = attrs.get("org.jetbrains.kotlin.platform.type")?.asString
                    val nativeTarget = attrs.get("org.jetbrains.kotlin.native.target")?.asString
                    val jvmEnv = attrs.get("org.gradle.jvm.environment")?.asString
                    val jvmVer = attrs.get("org.gradle.jvm.version")?.asString

                    when (kmpType) {
                        "common" -> targets.add("commonMain")
                        "androidJvm" -> targets.add("androidMain")
                        "jvm" -> targets.add(if (jvmEnv == "android") "androidMain" else "jvmMain")
                        "js" -> targets.add("jsMain")
                        "wasm" -> targets.add("wasmJsMain")
                        "native" -> {
                            when {
                                nativeTarget == null -> targets.add("nativeMain")
                                nativeTarget.startsWith("ios") -> targets.add("iosMain")
                                nativeTarget.startsWith("macos") -> targets.add("macosMain")
                                nativeTarget.startsWith("linux") -> targets.add("linuxMain")
                                nativeTarget.startsWith("mingw") -> targets.add("windowsMain")
                                else -> targets.add("nativeMain")
                            }
                        }
                    }

                    if (jvmVer != null && (minJvm == null || (jvmVer.toIntOrNull() ?: 99) < (minJvm.toIntOrNull() ?: 99))) {
                        minJvm = jvmVer
                    }
                }

                val depArr = obj.getAsJsonArray("dependencies")
                if (depArr != null) {
                    for (depEl in depArr) {
                        val depObj = depEl.asJsonObject
                        val g = depObj.get("group")?.asString ?: continue
                        val a = depObj.get("module")?.asString ?: continue
                        val v = depObj.getAsJsonObject("version")?.let { verObj ->
                            verObj.get("requires")?.asString
                                ?: verObj.get("strictly")?.asString
                                ?: verObj.get("prefers")?.asString
                        }
                        deps.putIfAbsent("$g:$a", PomDependency(g, a, v))
                    }
                }
            }

            ModuleMetadataInfo(
                kmpTargets = targets.toList(),
                minJvmVersion = minJvm,
                variantDependencies = deps.values.toList(),
                hasGradleMetadata = true
            )
        }.getOrElse { ModuleMetadataInfo(hasGradleMetadata = false) }
    }

    /**
     * Suggests the best matching KMP source set declared in the target module based on
     * live `.module` metadata (and artifact naming fallback when `.module` is absent).
     */
    fun suggestSourceSet(
        moduleSourceSets: List<String>,
        moduleMeta: ModuleMetadataInfo?,
        artifactId: String
    ): String? {
        if (moduleSourceSets.isEmpty()) return null
        val lower = artifactId.lowercase()
        val isTest = lower.endsWith("-test") || lower.contains("junit") || lower.contains("mockk") ||
            lower.contains("turbine") || lower.contains("kotest") || lower.contains("truth")
        if (isTest && "commonTest" in moduleSourceSets) return "commonTest"

        val targets = moduleMeta?.kmpTargets.orEmpty()
        if (targets.isNotEmpty()) {
            if ("commonMain" in targets && "commonMain" in moduleSourceSets) return "commonMain"
            for (t in listOf("androidMain", "iosMain", "jvmMain", "jsMain", "wasmJsMain", "nativeMain")) {
                if (t in targets && t in moduleSourceSets) return t
            }
        }

        return when {
            (lower.contains("android") || lower.endsWith("-ktx")) && "androidMain" in moduleSourceSets -> "androidMain"
            (lower.contains("ios") || lower.contains("darwin") || lower.contains("native")) && "iosMain" in moduleSourceSets -> "iosMain"
            (lower.contains("jvm") || lower.contains("sqlite-driver") || lower.contains("desktop")) && "jvmMain" in moduleSourceSets -> "jvmMain"
            lower.contains("wasm") && "wasmJsMain" in moduleSourceSets -> "wasmJsMain"
            lower.contains("-js") && "jsMain" in moduleSourceSets -> "jsMain"
            "commonMain" in moduleSourceSets -> "commonMain"
            else -> moduleSourceSets.firstOrNull()
        }
    }
}
