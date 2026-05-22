# AutoDeps — Automatic Maven Dependency Resolver

[![Developers Forum](https://img.shields.io/badge/JetBrains%20Platform-Join-blue)](https://platform.jetbrains.com/)

**AutoDeps** is an IntelliJ IDEA plugin that detects unresolved Java imports, searches Maven repositories, updates `pom.xml`, and reloads the Maven model—so you spend less time fixing missing dependencies by hand.

**Supported:** IntelliJ IDEA 2025.3+ · Maven · Java (single- and multi-module)

## Documentation

- **[Getting Started Guide](GETTING_STARTED.md)** — install, first analysis, Resolution Report, settings, proxies, and troubleshooting for developers using the plugin
- **[CHANGELOG](CHANGELOG.md)** — release notes

## Install

Install from [JetBrains Marketplace](https://plugins.jetbrains.com) (search for **AutoDeps**), then open **View → Tool Windows → AutoDeps**.

## Plugin development

This repository builds the AutoDeps plugin with Gradle and the [IntelliJ Platform Gradle Plugin](https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin.html).

### Project structure

```
.
├── src/main/kotlin/     Plugin implementation
├── src/main/resources/  plugin.xml, icons, messages
├── build.gradle.kts     Build configuration
└── gradle.properties    Version and Gradle settings
```

### Run locally

| Configuration | Gradle task |
|---------------|-------------|
| Run Plugin | `:runIde` |
| Run Tests | `:test` |
| Run Verifications | `:verifyPlugin` |

Predefined run configurations are in `.run/`.

### Publish

See [Publishing a Plugin](https://plugins.jetbrains.com/docs/intellij/publishing-plugin.html). Use `./gradlew publishPlugin` or upload the ZIP from `build/distributions/`.

## Links

- [IntelliJ Platform SDK](https://plugins.jetbrains.com/docs/intellij)
- [Plugin configuration (`plugin.xml`)](https://plugins.jetbrains.com/docs/intellij/plugin-configuration-file.html)
- [Marketplace quality guidelines](https://plugins.jetbrains.com/docs/marketplace/quality-guidelines.html)
