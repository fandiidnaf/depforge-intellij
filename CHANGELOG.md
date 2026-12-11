# Changelog

## 1.0.0

### Added
- Federated multi-repository search across Maven Central, Google Maven, Gradle Plugin Portal, JitPack, `mavenLocal()`, and project custom repositories.
- Bundled smart recipes (`SQLDelight`, `Room`, `Ktor`, `Koin`, `Hilt`, `Compose BOM`, `Firebase BOM`, `OkHttp BOM`, `Retrofit`, `Coil 3`, `Kotlinx Serialization`, `Kotlinx Coroutines`) with live version resolution.
- Project analyzer supporting KMP (`commonMain`, `androidMain`, `iosMain`, `jvmMain`, `jsMain`, `wasmJsMain`), Android App/Library, Kotlin JVM, and `build-logic` convention modules.
- 2-file Gradle plugin insertion (`alias(...) apply false` in root + `alias(...)` in target module) with Kotlin DSL (`.kts`), Groovy DSL (`.gradle`), and `libs.versions.toml` support.
- BOM detector and handler (`platform(...)` pinning + versionless catalog member entries).
- Compatibility engine with project Kotlin/AGP/Gradle/`compileSdk`/`jvmTarget` checks and KSP alignment (`2.3.0+` standalone and legacy `<kotlin>-<ksp>`).
- Alphabetical (A–Z) and category-grouped organizer for `libs.versions.toml` and `build.gradle(.kts)` with live before/after diff preview.
- JetBrains New UI 4-tab Tool Window (`Forge`, `Updates (N)`, `Dependency Graph`, `Organizer`) featuring Quick-Start ecosystem cards, filter pills, 2-line rich result cards, real-time Live Code Preview, Forge Queue multi-module batch staging, KPI summary pills, and clickable documentation links.
