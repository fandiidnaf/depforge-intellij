# DepForge User Guide

## Opening DepForge

- **Tool Window**: `View -> Tool Windows -> DepForge` (anchored at the bottom of Android Studio / IntelliJ IDEA).
- **Context Menu**: Right-click any `libs.versions.toml`, `build.gradle.kts`, or `build.gradle` file in the Editor or Project View and choose:
  - **Add Dependency with DepForge**
  - **Organize & Sort with DepForge**
- **Settings**: `Settings / Preferences -> Tools -> DepForge` to configure default sort mode (`Grouped by Category + A–Z` or `Alphabetical (A–Z)`), plugin root declaration defaults, and pre-release visibility.

---

## 1. Search & Add (Libraries, Plugins, Recipes, BOMs)

1. Select your **Target Module** (e.g., `:shared [KMP]`, `:androidApp [APP]`, `:core:network [ANDROID]`).
2. If you select a **KMP** module, choose the **Source Set** (`commonMain`, `androidMain`, `iosMain`, `jvmMain`, etc.).
3. Type a keyword (e.g., `sqldelight`, `ktor`, `compose-bom`, `retrofit`) or exact Maven coordinate (`group:artifact`) or Gradle plugin ID (`app.cash.sqldelight`).
4. Pick a **[Recipe]** card or individual repository artifact (`[MC]`, `[Google]`, `[Portal]`, `[JitPack]`, `[BOM]`):
   - **SQLDelight KMP Example**: Select `[Recipe] SQLDelight (KMP & Android)`, verify `Declare plugin in root build.gradle(.kts) (apply false)` and `Apply plugin in target module` are checked, check `runtime`, `coroutines-extensions`, `android-driver`, and `native-driver`, then click **Preview Diff & Add to Project**.
   - **BOM Example**: Search `compose-bom`, `okhttp-bom`, or `koin-bom`. DepForge detects `<dependencyManagement>`, lets you check member libraries, inserts `implementation(platform(libs.xxx.bom))` in your build script, and writes member entries in `libs.versions.toml` without `version.ref`.
5. Inspect **Documentation** (POM description, KMP targets from `.module`, license, GitHub README excerpt) and **Pre-install Tree** before confirming the diff.

---

## 2. Central Update Scanner (`Updates` Tab)

1. Click **Scan Central Updates**.
2. DepForge checks every `[libraries]` and `[plugins]` entry in `libs.versions.toml` plus hardcoded `"group:artifact:version"` strings across all modules.
3. Review **Patch**, **Minor**, and **Major** bumps along with compatibility notes.
4. Click **Select Patch & Minor** (or check individual rows) and click **Preview Diff & Update Selected**.

---

## 3. Dependency Tree (`Dependency Tree` Tab)

- **Instant Project Tree**: Immediately displays all modules (`[KMP]`, `[APP]`, `[ANDROID]`), applied plugins, source sets, BOM `platform()` entries, and cross-module version conflicts without starting Gradle.
- **Resolve Full Transitive (Gradle)**: Select a module (and optionally a configuration such as `releaseRuntimeClasspath`), then click **Resolve Full Transitive (Gradle)** to run Gradle's dependency graph and highlight resolved conflict chains (`->`, shown in red) and repeated subtrees (`(*)`, shown in gray).

---

## 4. Format & Organize (`Format & Organize` Tab)

1. Choose **Grouped by Category + A–Z** (groups entries under clean `# --- Category ---` / `// --- config ---` headers and sorts A–Z inside each group) or **Alphabetical (A–Z)**.
2. Select whether to organize `gradle/libs.versions.toml`, `build.gradle(.kts)` files, or both.
3. Click **Preview Diff & Organize** to review the exact diff and apply. Custom user comments are preserved, and `platform(...)` BOMs remain pinned at the top of dependency blocks.
