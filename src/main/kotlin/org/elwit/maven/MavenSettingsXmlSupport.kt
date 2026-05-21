package org.elwit.maven

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory


internal object MavenSettingsXmlSupport {

    fun readRepositoriesFromSettingsFile(file: File): List<String> {
        if (!file.isFile) return emptyList()
        return try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isExpandEntityReferences = false
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
            val doc = factory.newDocumentBuilder().parse(file).apply { documentElement?.normalize() }
            val activeProfiles = doc.getElementsByTagName("activeProfile")
                .let { nodes -> (0 until nodes.length).mapNotNull { idx -> nodes.item(idx)?.textContent?.trim() } }
                .toSet()

            val repositories = mutableListOf<String>()
            val profileNodes = doc.getElementsByTagName("profile")
            for (idx in 0 until profileNodes.length) {
                val profile = profileNodes.item(idx) ?: continue
                val idNodes = profile.childNodes
                var profileId: String? = null
                for (childIdx in 0 until idNodes.length) {
                    val child = idNodes.item(childIdx) ?: continue
                    if (child.nodeName == "id") {
                        profileId = child.textContent?.trim()
                        break
                    }
                }
                if (!profileId.isNullOrBlank() && activeProfiles.isNotEmpty() && profileId !in activeProfiles) continue
                val reposNodes = (0 until profile.childNodes.length).mapNotNull { profile.childNodes.item(it) }
                    .firstOrNull { it.nodeName == "repositories" || it.nodeName.endsWith(":repositories") }
                    ?: continue
                for (repoIdx in 0 until reposNodes.childNodes.length) {
                    val repo = reposNodes.childNodes.item(repoIdx) ?: continue
                    if (repo.nodeName != "repository" && !repo.nodeName.endsWith(":repository")) continue
                    for (entryIdx in 0 until repo.childNodes.length) {
                        val entry = repo.childNodes.item(entryIdx) ?: continue
                        if (entry.nodeName == "url" || entry.nodeName.endsWith(":url")) {
                            val value = entry.textContent?.trim().orEmpty()
                            if (value.isNotBlank()) repositories += normalizeRepositoryBase(value)
                        }
                    }
                }
            }
            repositories.distinct()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun normalizeRepositoryBase(raw: String): String {
        var value = raw.trim().trimEnd('/')
        if (value.endsWith("solrsearch/select", ignoreCase = true)) {
            value = value.substringBeforeLast("/solrsearch/select", value)
        } else if (value.endsWith("solrsearch", ignoreCase = true)) {
            value = value.substringBeforeLast("/solrsearch", value)
        } else if (value.endsWith("search", ignoreCase = true)) {
            value = value.substringBeforeLast("/search", value)
        }
        return value.trimEnd('/')
    }
}
