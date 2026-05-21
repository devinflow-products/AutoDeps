import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.PrepareSandboxTask
import java.io.File

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.changelog")
    id("org.jetbrains.intellij.platform")
}

// Read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin.html
dependencies {
    testImplementation(libs.junit)
    implementation(libs.poi.ooxml)

    // IntelliJ Platform Gradle Plugin Dependencies Extension - read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin-dependencies-extension.html
    intellijPlatform {
        intellijIdea("2025.3.4.1")
        testFramework(TestFrameworkType.Platform)

        // Add plugin dependencies for compilation here:
        bundledPlugin("com.intellij.java")
        bundledPlugin("org.jetbrains.kotlin")
        bundledPlugin("org.jetbrains.idea.maven")
    }
}

tasks.named<PrepareSandboxTask>("prepareSandbox") {
    doLast {
        val managedSandboxOptionFiles = listOf(
            "colors.scheme.xml",
            "ide.general.xml",
            "laf.xml",
            "ui.lnf.xml",
        )
        val sandboxConfigDir = sandboxConfigDirectory.get().asFile
        val optionsDir = sandboxConfigDir.resolve("options")
        optionsDir.mkdirs()
        val userHome = System.getProperty("user.home").orEmpty()
        val configRoots = listOfNotNull(
            System.getenv("APPDATA")?.let(::File)?.resolve("JetBrains"),
            userHome.takeIf { it.isNotBlank() }?.let(::File)?.resolve("Library/Application Support/JetBrains"),
            userHome.takeIf { it.isNotBlank() }?.let(::File)?.resolve(".config/JetBrains"),
        ).asSequence().filter(File::isDirectory)
        val sourceOptionsDir = configRoots
            .flatMap { root -> root.listFiles().orEmpty().asSequence() }
            .filter(File::isDirectory)
            .map { it.resolve("options") }
            .filter(File::isDirectory)
            .filter { candidate ->
                managedSandboxOptionFiles.any { name -> candidate.resolve(name).isFile }
            }
            .maxByOrNull { candidate ->
                managedSandboxOptionFiles.maxOfOrNull { name ->
                    candidate.resolve(name).takeIf(File::isFile)?.lastModified() ?: Long.MIN_VALUE
                } ?: Long.MIN_VALUE
            }

        managedSandboxOptionFiles.forEach { name ->
            val target = optionsDir.resolve(name)
            if (target.exists()) {
                target.delete()
            }
            sourceOptionsDir
                ?.resolve(name)
                ?.takeIf(File::isFile)
                ?.copyTo(target, overwrite = true)
        }

        if (sourceOptionsDir == null) {
            logger.warn("No JetBrains IDE options directory with theme settings was found; sandbox will use default theme settings.")
        } else {
            logger.lifecycle("Copied sandbox theme settings from ${sourceOptionsDir.absolutePath}")
        }
    }
}

