# DepForge

**DepForge** (`dev.fandiidnaf.depforge`) is a native IntelliJ Platform & Android Studio plugin for **multi-repository Gradle dependency, plugin, and BOM management** across **Kotlin Multiplatform (KMP)**, **Android**, **JVM**, and **`build-logic`** projects.

Unlike curated-only dependency tools that miss libraries like **SQLDelight**, DepForge queries **live public & project Maven/Gradle repositories** while combining them with **bundled smart KMP/Android recipes** and **Gradle Module Metadata (`.module`)** inspection.

---

## Key Features

- **Federated Multi-Repository Search (No Backend Server)**
  - Searches **Maven Central**, **Google Maven** (`dl.google.com` cached XML index), **Gradle Plugin Portal**, **JitPack**, **`mavenLocal()`**, and **custom project repositories** parsed from `settings.gradle(.kts)` / `build.gradle(.kts)` in parallel.
- **Bundled Smart Recipes + Live Versions**
  - Built-in ecosystem recipes (**SQLDelight**, **Room**, **Ktor**, **Koin**, **Hilt**, **Compose BOM**, **Firebase BOM**, **OkHttp BOM**, **Retrofit**, **Coil 3**, **Kotlinx Serialization**, **Kotlinx Coroutines**) map companion plugins + KMP source sets automatically while still fetching live versions from official repositories.
- **KMP, Android, JVM & `build-logic` Detection**
  - Detects module types (`[KMP]`, `[APP]`, `[ANDROID]`, `[JVM]`, `[BUILD-LOGIC]`), available KMP source sets (`commonMain`, `androidMain`, `iosMain`, `jvmMain`, `jsMain`, `wasmJsMain`), and routes compiler configurations (`ksp`, `kapt`) to top-level `dependencies { }` automatically.
- **2-File Gradle Plugin Application**
  - Supports toggling both **`Declare in root build.gradle(.kts) (apply false)`** and **`Apply in target module`** in a single workflow, updating `gradle/libs.versions.toml`, root `build.gradle(.kts)`, and module `build.gradle(.kts)` without duplicates.
- **BOM (Bill of Materials) Handling**
  - Detects BOM artifacts (`packaging=pom` / `<dependencyManagement>`), lists managed libraries inside the BOM with checkboxes, inserts `implementation(platform(...))` at the top of the dependencies block, and writes BOM-managed member entries **without `version.ref`** in `libs.versions.toml`.
- **Compatibility Engine**
  - Reads project constraints (**Kotlin**, **AGP**, **Gradle**, **`compileSdk`**, **`jvmTarget`**) and flags JVM/Kotlin/SDK mismatches, pre-releases, and **KSP version alignment** (supporting both legacy `<kotlin>-<ksp>` and independent KSP `2.3.0+` versioning).
- **Alphabetical (A–Z) & Category-Grouped Formatting**
  - **Smart Positional Insert** places new entries directly in A–Z / category order without scrambling team comments, and the **Format & Organize** tab/context action reorganizes `libs.versions.toml` and `build.gradle(.kts)` / `build.gradle` in **Grouped by Category + A–Z** or **Flat A–Z** mode.
- **Central Update Scanner**
  - Scans both `libs.versions.toml` and hardcoded coordinates in build scripts, classifies **Patch / Minor / Major** bumps with compatibility badges, and supports batch updates.
- **JetBrains New UI 4-Tab Workspace (`Forge`, `Updates`, `Dependency Graph`, `Organizer`)**
  - **3-Zone `Forge` Workspace**: Quick-Start ecosystem grid when idle, 2-line rich result cards with repo/kind filter pills (`Recipes`, `Maven Central`, `Google`, `Plugins`, `BOMs`, `JitPack`), interactive module/source-set options, **Live Code Preview** (`libs.versions.toml` + `.kts` updating in real time), and **Forge Queue** to stage multiple libraries across modules in a single Gradle sync.
- **Documentation Preview & Hybrid Dependency Tree**
  - Previews `.pom` descriptions, licenses, KMP targets from `.module`, clickable homepage/SCM links, and GitHub README summaries before installing.
  - Inspects **Pre-install POM Transitive Trees**, **Instant Project Trees** with live node filtering & cross-module inspector, and **Full Gradle Transitive Graphs** (via `./gradlew :module:dependencies`) with version conflict highlighting.
- **Live Diff Previews Everywhere**
  - Inline live diff previews in `Forge`, `Updates`, and `Organizer`, plus a multi-file confirmation diff dialog before writing to disk.

---

## Supported Repositories

| Repository | Search Method | Metadata & Versions |
| :--- | :--- | :--- |
| **Maven Central** | `search.maven.org` Solr API | `repo1.maven.org` `maven-metadata.xml`, `.pom`, `.module` |
| **Google Maven** | Cached `master-index.xml` + `group-index.xml` | `dl.google.com/dl/android/maven2` `.pom`, `.module` |
| **Gradle Plugin Portal** | Plugin Portal search + marker probe | `plugins.gradle.org/m2` `.gradle.plugin` metadata & `.pom` |
| **JitPack** | `com.github.*` + GitHub search | `jitpack.io` `maven-metadata.xml` |
| **Project Custom & Local** | Parsed from `settings.gradle(.kts)` | Custom `maven { url }` + `~/.m2/repository` |

---

## Documentation

- [User Guide](docs/user-guide.md) — Step-by-step walkthrough for Search & Add, 2-file plugins, BOMs, Updates, Tree Inspector, and Formatting.
- [Architecture](docs/architecture.md) — Internal design, package layout, parsing/writing rules, and compatibility engine details.
- [Publishing & Verification](docs/publishing.md) — Local build, `verifyPlugin`, and JetBrains Marketplace release checklist.
- [Changelog](CHANGELOG.md) — Release history.

---

## Building Locally

DepForge targets **Java 21**, **Gradle 9.9.3**, **Kotlin 2.4.21** (with `KOTLIN_2_0` API compatibility for `sinceBuild = "242"`), and **IntelliJ Platform Gradle Plugin 2.20.1**.

To avoid downloading a separate ~1 GB+ IDE distribution during local development on macOS when Android Studio is already installed, configure `local.properties`:

```properties
depforge.localIdePath=/Users/<you>/Applications/Android Studio.app
```

Then run:

```bash
./gradlew test
./gradlew buildPlugin
```

The installable ZIP archive is generated in `build/distributions/depforge-intellij-1.0.0.zip`.

---

## License

Licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).
