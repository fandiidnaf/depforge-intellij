# Changelog

## 1.0.0

### Added
- Pure live federated multi-repository search across Maven Central, Google Maven, Gradle Plugin Portal, JitPack, `mavenLocal()`, and project custom repositories (no hardcoded templates).
- Dynamic `.module` & `.pom` inspection for KMP target detection and automatic source-set suggestion based on each module's real `build.gradle(.kts)`.
- Project analyzer supporting KMP (`commonMain`, `androidMain`, `iosMain`, `jvmMain`, `jsMain`, `wasmJsMain`), Android App/Library, Kotlin JVM, and `build-logic` convention modules.
- 2-file Gradle plugin insertion (`alias(...) apply false` in root + `alias(...)` in target module) with Kotlin DSL (`.kts`), Groovy DSL (`.gradle`), and `libs.versions.toml` support.
- BOM detector and handler (`platform(...)` pinning + versionless catalog member entries).
- Compatibility engine with project Kotlin/AGP/Gradle/`compileSdk`/`jvmTarget` checks and KSP alignment (`2.3.0+` standalone and legacy `<kotlin>-<ksp>`).
- Editable TOML alias and reusable `[versions]` key picker with real-time validation (syntax, reserved keywords, and normalized collision checks).
- Automatic companion Gradle plugin detection (such as `com.google.gms:google-services` -> `com.google.gms.google-services`).
- Alphabetical (A–Z) organizer for `libs.versions.toml` and `build.gradle(.kts)` with diff preview.
- Clean right-sidebar Tool Window (`Forge`, `Updates (N)`, `Tree`, `Organizer`) following native IntelliJ Platform UI conventions with POM/GitHub documentation preview and pre-install/project dependency trees.
