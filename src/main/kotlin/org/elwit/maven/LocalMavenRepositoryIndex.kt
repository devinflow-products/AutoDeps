package org.elwit.maven

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import org.elwit.MavenDependency
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

/**
 * In-memory index of class names → Maven coordinates under the local repository.
 * Indexes each Maven groupId directory once per session for O(1) lookups afterward.
 */
class LocalMavenRepositoryIndex private constructor(val repositoryRoot: File) {

    private val classIndex = ConcurrentHashMap<String, MavenDependency>()
    private val indexedGroups = ConcurrentHashMap.newKeySet<String>()
    private val groupLocks = ConcurrentHashMap<String, Any>()

    fun findClass(fullyQualifiedClass: String): MavenDependency? {
        val classEntry = classEntryPath(fullyQualifiedClass) ?: return null
        classIndex[classEntry]?.let { return it }
        for (groupId in groupIdHints(fullyQualifiedClass)) {
            ensureGroupIndexed(groupId)
            classIndex[classEntry]?.let { return it }
        }
        return null
    }

    fun warmForClassNames(fullyQualifiedClasses: Collection<String>) {
        val groupIds = fullyQualifiedClasses
            .flatMap { groupIdHints(it) }
            .distinct()
        groupIds.forEach { ensureGroupIndexed(it) }
    }

    private fun ensureGroupIndexed(groupId: String) {
        if (groupId in indexedGroups) return
        val lock = groupLocks.computeIfAbsent(groupId) { Object() }
        synchronized(lock) {
            if (!indexedGroups.add(groupId)) return
            indexGroup(groupId)
        }
    }

    private fun indexGroup(groupId: String) {
        val groupDir = File(repositoryRoot, groupId.replace('.', File.separatorChar))
        if (!groupDir.isDirectory) return
        val artifactDirs = groupDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        if (artifactDirs.size > MAX_ARTIFACT_DIRS_PER_GROUP) return

        artifactDirs.asSequence()
            .map { artifactDir ->
                val artifactId = artifactDir.name
                val version = latestInstalledVersionInDir(artifactDir) ?: return@map null
                artifactDir to MavenDependency(groupId, artifactId, version)
            }
            .filterNotNull()
            .forEach { (artifactDir, dependency) ->
                val versionDir = File(artifactDir, dependency.version ?: return@forEach)
                indexJarsInVersionDir(versionDir, dependency)
            }
    }

    private fun indexJarsInVersionDir(versionDir: File, dependency: MavenDependency) {
        for (jar in listRuntimeJars(versionDir)) {
            try {
                ZipFile(jar).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory || !entry.name.endsWith(".class")) continue
                        classIndex.putIfAbsent(entry.name, dependency)
                    }
                }
            } catch (_: Exception) {
                // Ignore unreadable jars.
            }
        }
    }

    companion object {
        private val INDEX_KEY = Key.create<LocalMavenRepositoryIndex>("org.elwit.demo.localMavenIndex")
        private const val MAX_ARTIFACT_DIRS_PER_GROUP = 80

        fun getOrCreate(project: Project): LocalMavenRepositoryIndex {
            val root = LocalMavenRepositoryResolver.resolveRepositoryRoot(project)
            val cached = project.getUserData(INDEX_KEY)
            if (cached != null && cached.repositoryRoot == root) {
                return cached
            }
            return LocalMavenRepositoryIndex(root).also { project.putUserData(INDEX_KEY, it) }
        }

        private fun classEntryPath(fullyQualifiedClass: String): String? {
            val binaryName = fullyQualifiedClass.substringBefore('$').trim()
            if (binaryName.isBlank()) return null
            return "${binaryName.replace('.', '/')}.class"
        }

        private fun groupIdHints(fullyQualifiedClass: String): List<String> {
            val packageName = fullyQualifiedClass.substringBeforeLast('.', missingDelimiterValue = "")
            if (packageName.isBlank()) return emptyList()
            val parts = packageName.split('.')
            if (parts.size < 2) return emptyList()
            return (parts.size downTo 2).map { i -> parts.take(i).joinToString(".") }
        }

        private fun latestInstalledVersionInDir(artifactDir: File): String? {
            val metadataVersion = readMetadataVersion(File(artifactDir, "maven-metadata.xml"))
            val directoryVersion = artifactDir.listFiles()
                ?.asSequence()
                ?.filter { it.isDirectory }
                ?.map { it.name }
                ?.maxWithOrNull(LocalMavenRepositoryResolver::compareVersions)
            return when {
                metadataVersion == null -> directoryVersion
                directoryVersion == null -> metadataVersion
                LocalMavenRepositoryResolver.compareVersions(metadataVersion, directoryVersion) >= 0 -> metadataVersion
                else -> directoryVersion
            }
        }

        private fun readMetadataVersion(metadataFile: File): String? {
            if (!metadataFile.isFile) return null
            return try {
                val content = Files.readString(metadataFile.toPath())
                val release = Regex("<release>([^<]+)</release>").find(content)?.groupValues?.getOrNull(1)
                val latest = Regex("<latest>([^<]+)</latest>").find(content)?.groupValues?.getOrNull(1)
                when {
                    release == null -> latest
                    latest == null -> release
                    LocalMavenRepositoryResolver.compareVersions(release, latest) >= 0 -> release
                    else -> latest
                }
            } catch (_: Exception) {
                null
            }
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
}
