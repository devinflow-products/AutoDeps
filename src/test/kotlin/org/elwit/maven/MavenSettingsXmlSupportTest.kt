package org.elwit.maven

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MavenSettingsXmlSupportTest {

    @Test
    fun `reads repositories from settings xxml file`() {
        val file = writeTempSettingsFile(
            "settings.xxml",
            """
            <settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">
              <activeProfiles>
                <activeProfile>corp</activeProfile>
              </activeProfiles>
              <profiles>
                <profile>
                  <id>corp</id>
                  <repositories>
                    <repository>
                      <id>internal</id>
                      <url>https://repo.acme.com/maven2/</url>
                    </repository>
                  </repositories>
                </profile>
                <profile>
                  <id>ignored</id>
                  <repositories>
                    <repository>
                      <id>ignored</id>
                      <url>https://ignored.example.com/maven2</url>
                    </repository>
                  </repositories>
                </profile>
              </profiles>
            </settings>
            """.trimIndent(),
        )

        val repositories = MavenSettingsXmlSupport.readRepositoriesFromSettingsFile(file)

        assertEquals(listOf("https://repo.acme.com/maven2"), repositories)
    }

    @Test
    fun `returns empty repositories for missing settings file`() {
        val file = File("C:/this/path/does/not/exist/settings.xxml")

        val repositories = MavenSettingsXmlSupport.readRepositoriesFromSettingsFile(file)

        assertTrue(repositories.isEmpty())
    }

    @Test
    fun `returns empty repositories for malformed settings file`() {
        val file = writeTempSettingsFile("settings.xxml", "<settings><profiles>")

        val repositories = MavenSettingsXmlSupport.readRepositoriesFromSettingsFile(file)

        assertTrue(repositories.isEmpty())
    }

    @Test
    fun `normalizes solr and search endpoints`() {
        assertEquals(
            "https://search.maven.org",
            MavenSettingsXmlSupport.normalizeRepositoryBase("https://search.maven.org/solrsearch/select"),
        )
        assertEquals(
            "https://repo.maven.apache.org/maven2",
            MavenSettingsXmlSupport.normalizeRepositoryBase("https://repo.maven.apache.org/maven2/"),
        )
    }

    private fun writeTempSettingsFile(fileName: String, content: String): File {
        val dir = Files.createTempDirectory("demo-settings-test").toFile()
        dir.deleteOnExit()
        val file = File(dir, fileName)
        file.writeText(content)
        file.deleteOnExit()
        return file
    }
}
