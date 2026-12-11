# DepForge User Guide

## Opening DepForge

- **Tool Window**: `View -> Tool Windows -> DepForge` (docked on the right sidebar with native tabs: `Forge`, `Updates`, `Tree`, `Organizer`, plus Settings icon in the title bar).
- **Context Menu**: Right-click any `libs.versions.toml`, `build.gradle.kts`, or `build.gradle` file in the Editor or Project View and choose:
  - **Add Dependency with DepForge**
  - **Organize & Sort with DepForge**
- **Settings**: `Settings / Preferences -> Tools -> DepForge` (or the gear icon in the DepForge header) to configure plugin root declaration defaults, catalog auto-creation, and pre-release visibility.

---

## 1. `Forge` Tab — Search, Configure, & Add

1. **Search**: Enter a dependency keyword, group/plugin ID, or coordinate.
2. **Scope Filter**: Narrow results to `All`, `Libraries`, `Plugins`, or `BOMs`.
3. **Target Module & Source Set**: Pick your **Module** (`:shared`, `:androidApp`). For KMP modules, DepForge inspects the selected artifact's live `.module` metadata and automatically suggests the matching **Source Set** (`commonMain`, `androidMain`, `iosMain`, `commonTest`), while leaving you free to override it.
4. **Review Detail Tabs**:
   - **Options**: Edit the **TOML Alias** or pick/reuse an existing **Version Key** from `libs.versions.toml` with live validation (errors block invalid/colliding names immediately). When selecting a Gradle plugin or plugin companion artifact (such as `com.google.gms:google-services`), toggle `Install as Gradle Plugin`, `Declare in root (apply false)`, and `Apply in target module`, or select BOM managed members.
   - **Docs**: POM description, KMP targets, license, clickable homepage/GitHub links, and README excerpt.
   - **Tree**: Pre-install POM transitive dependency tree.
5. Click **Preview & Add** to inspect the exact multi-file diff before writing.

---

## 2. `Updates` Tab — Central Update Scanner

1. Click **Scan Updates**; the tab title updates dynamically (`Updates (N)`).
2. Filter results in real time or click **Select Patch/Minor** to select safe updates.
3. Click **Update Selected** to preview the diff and update `libs.versions.toml` and hardcoded coordinates cleanly.

---

## 3. `Tree` Tab — Project & Gradle Dependency Tree

- **Instant Project Tree**: Shows modules, applied plugins, source sets, BOM `platform()` entries, and cross-module conflicts immediately.
- **Filter & Full Gradle Graph**: Filter nodes by keyword or select a module and click **Resolve Transitive** to inspect the complete Gradle dependency tree with conflict highlighting.

---

## 4. `Organizer` Tab — Alphabetical (A–Z) Sorting

1. Toggle whether to include `libs.versions.toml` and `build.gradle(.kts)` files.
2. Click **Preview & Sort A–Z** to review the exact diff and apply while preserving custom comments and keeping `platform(...)` BOMs pinned first.
