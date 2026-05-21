package org.elwit.maven

import org.elwit.MavenDependency
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.nio.file.Files

class LocalMavenRepositoryResolverTest {

    @Test
    fun `compareVersions treats milestone as newer than prior minor`() {
        val result = LocalMavenRepositoryResolver.compareVersions("4.1.0-M1", "4.0.2")

        assertTrue(result > 0)
    }

    @Test
    fun `latestInstalledVersion prefers newer latest metadata entry`() {
        val repositoryRoot = Files.createTempDirectory("resolver-test").toFile()
        val dependency = MavenDependency("jakarta.xml.bind", "jakarta.xml.bind-api", null)
        val artifactDir = repositoryRoot
            .resolve("jakarta/xml/bind/jakarta.xml.bind-api")
            .apply { mkdirs() }
        artifactDir.resolve("maven-metadata.xml").writeText(
            """
            <metadata>
              <versioning>
                <release>4.0.2</release>
                <latest>4.1.0-M1</latest>
              </versioning>
            </metadata>
            """.trimIndent(),
        )

        val version = LocalMavenRepositoryResolver.latestInstalledVersion(repositoryRoot, dependency)

        assertEquals("4.1.0-M1", version)
    }

    @Test
    fun `latestInstalledVersion falls back to newer directory version when metadata is stale`() {
        val repositoryRoot = Files.createTempDirectory("resolver-test").toFile()
        val dependency = MavenDependency("jakarta.xml.bind", "jakarta.xml.bind-api", null)
        val artifactDir = repositoryRoot
            .resolve("jakarta/xml/bind/jakarta.xml.bind-api")
            .apply { mkdirs() }
        artifactDir.resolve("maven-metadata.xml").writeText(
            """
            <metadata>
              <versioning>
                <release>2.3.3</release>
              </versioning>
            </metadata>
            """.trimIndent(),
        )
        artifactDir.resolve("2.3.3").mkdirs()
        artifactDir.resolve("4.1.0-M1").mkdirs()

        val version = LocalMavenRepositoryResolver.latestInstalledVersion(repositoryRoot, dependency)

        assertEquals("4.1.0-M1", version)
    }

    @Test
    fun `findClassCandidatesInArtifact finds relocated class names`() {
        val repositoryRoot = Files.createTempDirectory("resolver-test").toFile()
        val dependency = MavenDependency("org.apache.httpcomponents.client5", "httpclient5", "5.6.1")
        val versionDir = repositoryRoot
            .resolve("org/apache/httpcomponents/client5/httpclient5/5.6.1")
            .apply { mkdirs() }
        val jarFile = versionDir.resolve("httpclient5-5.6.1.jar")
        ZipOutputStream(jarFile.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("org/apache/hc/client5/http/impl/classic/CloseableHttpClient.class"))
            zip.write(byteArrayOf(0x1, 0x2, 0x3))
            zip.closeEntry()
        }

        val candidates = LocalMavenRepositoryResolver.findClassCandidatesInArtifact(
            repositoryRoot = repositoryRoot,
            dependency = dependency,
            simpleClassName = "CloseableHttpClient",
        )

        assertTrue(candidates.contains("org.apache.hc.client5.http.impl.classic.CloseableHttpClient"))
    }
}
