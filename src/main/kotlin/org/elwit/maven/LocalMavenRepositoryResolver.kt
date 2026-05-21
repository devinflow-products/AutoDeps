package org.elwit.maven

import com.intellij.openapi.project.Project
import org.apache.maven.artifact.versioning.ComparableVersion
import org.elwit.MavenDependency
import org.jetbrains.idea.maven.project.MavenProjectsManager
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
/**
 * Resolves coordinates and artifacts from the local Maven repository (~/.m2 by default)
 * without contacting remote repositories.
 */
object LocalMavenRepositoryResolver {

    fun resolveRepositoryRoot(project: Project): File {
        val configured = try {
            MavenProjectsManager.getInstance(project).generalSettings.localRepository?.trim()
        } catch (_: Throwable) {
            null
        }
        return when {
            !configured.isNullOrEmpty() -> File(configured)
            else -> File(System.getProperty("user.home"), ".m2${File.separator}repository")
        }
    }

    fun findDependencyForClass(project: Project, fullyQualifiedClass: String): MavenDependency? =
        LocalMavenRepositoryIndex.getOrCreate(project).findClass(fullyQualifiedClass)

    fun latestInstalledVersion(repositoryRoot: File, dependency: MavenDependency): String? {
        val artifactDir = artifactDirectory(repositoryRoot, dependency) ?: return null
        val metadataVersion = readMetadataVersion(File(artifactDir, "maven-metadata.xml"))
        val directoryVersion = artifactDir.listFiles()
            ?.asSequence()
            ?.filter { it.isDirectory }
            ?.map { it.name }
            ?.maxWithOrNull(::compareVersions)
        return chooseNewerVersion(metadataVersion, directoryVersion)
    }

    fun isArtifactInstalled(repositoryRoot: File, dependency: MavenDependency, version: String): Boolean {
        val versionDir = versionDirectory(repositoryRoot, dependency, version) ?: return false
        if (File(versionDir, "${dependency.artifactId}-$version.pom").isFile) return true
        return listRuntimeJars(versionDir).any { it.isFile }
    }

    fun findClassCandidatesInArtifact(
        repositoryRoot: File,
        dependency: MavenDependency,
        simpleClassName: String,
    ): List<String> {
        if (simpleClassName.isBlank()) return emptyList()
        val preferredVersion = dependency.version?.takeIf { it.isNotBlank() }
            ?: latestInstalledVersion(repositoryRoot, dependency)
        val versionDir = preferredVersion?.let { versionDirectory(repositoryRoot, dependency, it) }
        if (versionDir == null || !versionDir.isDirectory) return emptyList()
        val classSuffix = "/$simpleClassName.class"
        val results = linkedSetOf<String>()
        for (jar in listRuntimeJars(versionDir)) {
            try {
                ZipFile(jar).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory || !entry.name.endsWith(classSuffix)) continue
                        if (entry.name.contains('$')) continue
                        val fqName = entry.name.removeSuffix(".class").replace('/', '.')
                        results += fqName
                    }
                }
            } catch (_: Exception) {
                // Ignore unreadable jars.
            }
        }
        return results.toList()
    }

    internal fun compareVersions(left: String, right: String): Int {
        return ComparableVersion(left).compareTo(ComparableVersion(right))
    }

    private fun artifactDirectory(repositoryRoot: File, dependency: MavenDependency): File? {
        val dir = File(
            repositoryRoot,
            "${dependency.groupId.replace('.', File.separatorChar)}${File.separator}${dependency.artifactId}",
        )
        return dir.takeIf { it.isDirectory }
    }

    private fun versionDirectory(repositoryRoot: File, dependency: MavenDependency, version: String): File? {
        val dir = File(artifactDirectory(repositoryRoot, dependency) ?: return null, version)
        return dir.takeIf { it.isDirectory }
    }

    private fun readMetadataVersion(metadataFile: File): String? {
        if (!metadataFile.isFile) return null
        return try {
            val content = Files.readString(metadataFile.toPath())
            val release = Regex("<release>([^<]+)</release>").find(content)?.groupValues?.getOrNull(1)
            val latest = Regex("<latest>([^<]+)</latest>").find(content)?.groupValues?.getOrNull(1)
            chooseNewerVersion(release, latest)
        } catch (_: Exception) {
            null
        }
    }

    private fun chooseNewerVersion(left: String?, right: String?): String? {
        if (left == null) return right
        if (right == null) return left
        return if (compareVersions(left, right) >= 0) left else right
    }

    private fun listRuntimeJars(versionDir: File): List<File> =
        versionDir.listFiles()
            ?.asSequence()
            ?.filter { file ->
                file.isFile &&
                    file.name.endsWith(".jar", ignoreCase = true) &&
                    !file.name.endsWith("-sources.jar", ignoreCase = true) &&
                    !file.name.endsWith("-javadoc.jar", ignoreCase = true)
            }
            ?.toList()
            .orEmpty()
}
