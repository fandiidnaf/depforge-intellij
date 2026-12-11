# Building, Verifying, and Publishing DepForge

## Marketplace Identity

- **Plugin Name**: `DepForge`
- **Plugin ID**: `dev.fandiidnaf.depforge`
- **Vendor**: `fandiidnaf` (`fandigit7@gmail.com`)
- **IDE Compatibility**: `sinceBuild = "242"` (IntelliJ IDEA / Android Studio 2024.2+ and newer)

## Local Development Without Downloading an Extra IDE

Set `depforge.localIdePath` in `local.properties` (git-ignored) to point at an already-installed Android Studio or IntelliJ IDEA:

```properties
depforge.localIdePath=/Users/<you>/Applications/Android Studio.app
```

When `depforge.localIdePath` is unset (such as in GitHub Actions CI), `build.gradle.kts` automatically resolves `intellijIdeaCommunity("2024.2.4")`.

## Build & Verification Commands

```bash
# Run full unit test suite
./gradlew test

# Build distributable plugin ZIP
./gradlew buildPlugin

# Run JetBrains Plugin Verifier against target IDE
./gradlew verifyPlugin
```

## Installing Locally in Android Studio

1. Run `./gradlew buildPlugin`.
2. In Android Studio: **Settings / Preferences -> Plugins -> Gear Icon -> Install Plugin from Disk...**
3. Select `build/distributions/depforge-intellij-1.0.0.zip` and restart the IDE.

## Automated Releases (GitHub Actions)

- `.github/workflows/ci.yml` runs `./gradlew test buildPlugin` on every push to `main` and every pull request.
- `.github/workflows/release.yml` runs `./gradlew test verifyPlugin buildPlugin` on `v*.*.*` tags and attaches the plugin ZIP to the GitHub Release.
