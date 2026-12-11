# DepForge User Guide

## Opening DepForge

- **Tool Window**: `View -> Tool Windows -> DepForge` (native header tabs: `Forge`, `Updates`, `Dependency Graph`, `Organizer`, plus Settings button in the title bar).
- **Context Menu**: Right-click any `libs.versions.toml`, `build.gradle.kts`, or `build.gradle` file in the Editor or Project View and choose:
  - **Add Dependency with DepForge**
  - **Organize & Sort with DepForge**
- **Settings**: `Settings / Preferences -> Tools -> DepForge` (or the gear icon in the DepForge header) to configure default sort mode (`Grouped by Category + A–Z` or `Alphabetical (A–Z)`), plugin root declaration defaults, and pre-release visibility.

---

## 1. `Forge` Tab — 3-Zone Discovery, Options, & Live Code Preview

1. **Quick-Start or Search**: When idle, click any ecosystem card in the **Quick-Start** grid (`SQLDelight`, `Ktor`, `Koin`, `Room`, `Compose BOM`, etc.) or search Maven Central, Google Maven, Gradle Plugin Portal, JitPack, or `group:artifact`.
2. **Filter Pills**: Narrow results with `All`, `Recipes`, `Maven Central`, `Google Maven`, `Plugins`, `BOMs`, or `JitPack`.
3. **Target Selectors**: Pick your **Module** (`:shared [KMP]`, `:androidApp [APP]`), **Source Set** (`commonMain`, `androidMain`, `iosMain`, etc. for KMP), **Config** (`implementation`, `api`, `ksp`, ...), and **TOML Catalog** toggle.
4. **Configure Options (Center Zone)**:
   - **2-File Plugin Toggle**: Toggle `Declare in root (apply false)` and `Apply in target module` independently.
   - **BOMs**: Check BOM-managed member libraries; DepForge inserts `implementation(platform(...))` and keeps member entries versionless in `libs.versions.toml`.
5. **Inspect Live Output (Right Zone)**:
   - **Live Code Preview**: Updates in real time as you toggle options, versions, or target modules.
   - **Docs & Links**: POM metadata, KMP target pills, clickable Homepage/GitHub links, and README excerpt.
   - **Transitive Tree**: Pre-install POM dependency tree.
6. **Apply or Stage (`Forge Queue`)**:
   - Click **Preview & Apply** for immediate confirmation, or **`+ Stage to Queue`** to collect multiple libraries/plugins across different modules and apply them together with **Apply Queue (N)**.

---

## 2. `Updates` Tab — Central Update Scanner

1. Click **Scan Central Updates**; the tab title updates dynamically (`Updates (N)`).
2. Inspect KPI pills (`Total`, `Patch`, `Minor`, `Major`, `Warn`) and filter via `All`, `Patch & Minor`, `Major`, `Plugins`, `Warnings`, or text search.
3. Click any row to view its **inline diff preview** on the right, then click **Select Patch & Minor** (or check specific rows) and **Preview & Update Selected**.

---

## 3. `Dependency Graph` Tab — Hybrid Tree & Node Inspector

- **Instant Project Tree**: Displays all modules, applied plugins, source sets, BOM `platform()` entries, and cross-module version conflicts immediately.
- **Live Tree Filter & Node Inspector**: Filter nodes in real time and click any node to inspect its coordinate, requested/resolved versions, conflict status, and which modules use it.
- **Resolve Full Transitive (Gradle)**: Select a module (and optional configuration such as `releaseRuntimeClasspath`) to run Gradle's dependency graph and highlight resolved conflicts (`->`).

---

## 4. `Organizer` Tab — Live Before/After Formatting

1. Switch between **Grouped by Category + A–Z** (`# --- Category ---` / `// --- config ---`) and **Alphabetical (A–Z)**.
2. Select any file (`libs.versions.toml` or `build.gradle(.kts)`) on the left to see its **Live Diff Preview** on the right immediately, with `Needs Sort` / `Clean` badges.
3. Click **Apply Organization** to format all dirty files cleanly while preserving custom comments and keeping `platform(...)` BOMs pinned first.
