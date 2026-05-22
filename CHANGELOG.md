<!-- Keep a Changelog guide -> https://keepachangelog.com -->

# AutoDeps Changelog

## [Unreleased]

## [1.0.2] - 2026-05-22

### Fixed
- Replace internal `StartupManager.runAfterOpened` with public `DumbService.runWhenSmart` for Marketplace compatibility verification.
- Replace internal `MavenGeneralSettings.getLocalRepository()` with public `MavenProjectsManager.getRepositoryPath()`.

## [1.0.1] - 2026-05-21

### Fixed
- Declare `com.intellij.modules.platform` in `plugin.xml` for Marketplace compatibility.

### Changed
- Add `pluginIcon_dark.svg` and refresh plugin icons for light and dark IDE themes.

## [1.0.0] - 2026-05-21

### Added
- Initial Marketplace release for IntelliJ IDEA 2025.3+.
