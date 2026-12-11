# DepForge Architecture

## High-Level Component Map

```mermaid
flowchart LR
    UI["Tool Window (4 Tabs) & Actions"] --> Service["DepForgeProjectService"]
    Service --> Analyzer["ProjectAnalyzer"]
    Service --> Search["FederatedSearchService"]
    Service --> Compat["CompatibilityEngine"]
    Service --> BOM["BomService"]
    Service --> Docs["DocsPreviewService"]
    Service --> Updater["CentralUpdateScanner"]
    Service --> Tree["HybridDependencyTreeService"]
    UI --> Planner["InsertionPlanner + DiffPreviewDialog"]
    Planner --> Catalog["VersionCatalogEngine (TOML)"]
    Planner --> Writer["BuildScriptWriter (.kts & .gradle)"]
```

## Package Structure (`dev.fandiidnaf.depforge`)

| Package | Responsibility |
| :--- | :--- |
| `model` | Core immutable models: `ProjectSnapshot`, `ModuleInfo`, `ArtifactCoordinate`, `FileChangePreview`, `LibraryCategory`, `SortMode`. |
| `project` | `ProjectAnalyzer` — parses `settings.gradle(.kts)`, `gradle-wrapper.properties`, `libs.versions.toml`, `build-logic`/`buildSrc`, custom repositories, KMP source sets, and Kotlin/AGP/SDK constraints. |
| `catalog` | `AliasNormalizer` (kebab/snake/camel/dot equivalence) and `VersionCatalogEngine` (TOML parsing, positional insert, BOM versionless entries, `GROUPED_ALPHA` & `FLAT_ALPHA` organizer). |
| `writer` | `BuildScriptWriter` (dual Kotlin/Groovy DSL brace-block writer, 2-file plugin insertion, KMP `sourceSets` routing, `ksp` top-level routing, dependency block organizer) and `InsertionPlanner`. |
| `repo` | `DiskCache`, `VersionComparator`, `PomParser`, `ModuleMetadataParser` (`.module`), `MavenCentralClient`, `GoogleMavenClient`, `GradlePluginPortalClient`, `JitPackClient`, `CustomMavenClient`, and `FederatedSearchService`. |
| `recipes` | `SmartRecipeCatalog` loading `/recipes/smart_recipes.json` for popular Android/KMP bundles without hardcoding versions. |
| `compat` | `CompatibilityEngine` — evaluates JVM bytecode, Kotlin stdlib, `compileSdk`, pre-release flags, and KSP version alignment (`2.3.0+` standalone vs legacy `<kotlin>-<ksp>`). |
| `bom` | `BomService` — detects BOMs and extracts `<dependencyManagement>` members. |
| `docs` | `DocsPreviewService` — extracts POM metadata and optional GitHub README summaries. |
| `updater` | `CentralUpdateScanner` — scans TOML + hardcoded coordinates across modules and plans patch/minor/major updates. |
| `tree` | `HybridDependencyTreeService` — builds remote pre-install POM trees, instant project trees, and parses `./gradlew :module:dependencies` output with conflict detection. |
| `settings` | `DepForgeSettings` & `DepForgeConfigurable` (`Tools -> DepForge`). |
| `ui` & `actions` | 4-tab Tool Window (`SearchAndAddPanel`, `UpdatesPanel`, `DependencyTreePanel`, `FormatAndOrganizePanel`), `DiffPreviewDialog`, and editor/project context actions. |

## Design Invariants

1. **No External Backend Dependency**: Every version and artifact lookup hits official repository endpoints directly with local TTL caching under `~/.cache/depforge/`.
2. **Idempotent Deduplication**: Catalog aliases are normalized via `AliasNormalizer` and matched alongside exact Maven coordinates (`groupId:artifactId`) and plugin IDs so entries are never duplicated across style conventions (`composeBom` vs `compose-bom`).
3. **Preview Before Write**: All file mutations produce `FileChangePreview` objects rendered in `DiffPreviewDialog` before touching disk and refreshing IntelliJ VFS.
4. **KMP Compiler Safety**: `ksp` / `kapt` / `annotationProcessor` configurations are always routed to top-level `dependencies { }` even when targeting a KMP module.
