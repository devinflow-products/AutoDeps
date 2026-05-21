package org.elwit.settings

import com.intellij.openapi.options.Configurable
import com.intellij.openapi.project.Project
import com.intellij.ui.TitledSeparator
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel

class DemoSettingsConfigurable(private val project: Project) : Configurable {

    private val settings by lazy { DemoPluginProjectSettings.getInstance(project) }

    private val autoResolveOnImport = JBCheckBox("Auto-resolve on import (Alt+Enter)")
    private val autoSyncMavenAfterUpdate = JBCheckBox("Auto-sync Maven after update")
    private val includeTestScopeDependencies = JBCheckBox("Include test scope dependencies")
    private val enableAiSuggestions = JBCheckBox("Enable AI suggestions")
    private val useLocalSettingsXml = JBCheckBox("Use Maven settings.xml configured in IntelliJ IDEA")
    private val useLocalSettingsXmlHelp =
        JBLabel("Keep this option unchecked unless you are using private artifact repositories such as JFrog or Nexus").apply {
            foreground = UIUtil.getContextHelpForeground()
            border = JBUI.Borders.emptyLeft(JBUI.scale(22))
        }
    private val mavenCentralEnabled = JBCheckBox("Maven Central")
    private val customRepositoryUrlEnabled = JBCheckBox("Custom Repo URL:")
    private val customRepositoryUrl = JBTextField()
    private val customSearchApiEndpointEnabled = JBCheckBox("Custom Search API Endpoint:")
    private val customSearchApiEndpoint = JBTextField()

    private val root = JPanel(BorderLayout())

    override fun getDisplayName(): String = "AutoDeps"

    override fun createComponent(): JComponent {
        if (root.componentCount == 0) {
            val box = JPanel()
            box.layout = BoxLayout(box, BoxLayout.Y_AXIS)
            box.border = JBUI.Borders.empty(0, 0, 10, 0)

            box.add(autoResolveOnImport)
            box.add(Box.createVerticalStrut(JBUI.scale(6)))
            box.add(autoSyncMavenAfterUpdate)
            box.add(Box.createVerticalStrut(JBUI.scale(6)))
            box.add(includeTestScopeDependencies)
            box.add(Box.createVerticalStrut(JBUI.scale(6)))
            box.add(enableAiSuggestions)
            box.add(Box.createVerticalStrut(JBUI.scale(10)))
            box.add(useLocalSettingsXml)
            box.add(Box.createVerticalStrut(JBUI.scale(2)))
            box.add(useLocalSettingsXmlHelp)
            box.add(Box.createVerticalStrut(JBUI.scale(12)))
            box.add(TitledSeparator("Repository Sources"))
            box.add(Box.createVerticalStrut(JBUI.scale(6)))
            box.add(mavenCentralEnabled)
            box.add(Box.createVerticalStrut(JBUI.scale(6)))

            val customRow = JPanel(BorderLayout(JBUI.scale(HORIZONTAL_GAP), 0))
            customRow.isOpaque = false
            customRow.add(customRepositoryUrlEnabled, BorderLayout.WEST)
            customRow.add(customRepositoryUrl, BorderLayout.CENTER)
            box.add(customRow)
            box.add(Box.createVerticalStrut(JBUI.scale(6)))

            val customSearchApiRow = JPanel(BorderLayout(JBUI.scale(HORIZONTAL_GAP), 0))
            customSearchApiRow.isOpaque = false
            customSearchApiRow.add(customSearchApiEndpointEnabled, BorderLayout.WEST)
            customSearchApiRow.add(customSearchApiEndpoint, BorderLayout.CENTER)
            box.add(customSearchApiRow)

            root.add(box, BorderLayout.NORTH)
            customRepositoryUrl.toolTipText =
                "Solr-style search endpoint base (same query shape as search.maven.org), e.g. https://search.maven.org/solrsearch/select"
            customSearchApiEndpoint.toolTipText =
                "Search API endpoint URL. Supports Maven Central Solr (/solrsearch/select), Artifactory (/api/search/gavc), or Nexus (/service/rest/v1/search/assets)."
        }
        reset()
        return root
    }

    override fun isModified(): Boolean {
        val s = settings.state
        return autoResolveOnImport.isSelected != s.autoResolveOnImport ||
            autoSyncMavenAfterUpdate.isSelected != s.autoSyncMavenAfterUpdate ||
            includeTestScopeDependencies.isSelected != s.includeTestScopeDependencies ||
            enableAiSuggestions.isSelected != s.enableAiSuggestions ||
            useLocalSettingsXml.isSelected != s.useLocalSettingsXml ||
            mavenCentralEnabled.isSelected != s.mavenCentralEnabled ||
            customRepositoryUrlEnabled.isSelected != s.customRepositoryUrlEnabled ||
            customRepositoryUrl.text.trim() != s.customRepositoryUrl.trim() ||
            customSearchApiEndpointEnabled.isSelected != s.customSearchApiEndpointEnabled ||
            customSearchApiEndpoint.text.trim() != s.customSearchApiEndpoint.trim()
    }

    override fun apply() {
        val s = settings.state
        s.autoResolveOnImport = autoResolveOnImport.isSelected
        s.autoSyncMavenAfterUpdate = autoSyncMavenAfterUpdate.isSelected
        s.includeTestScopeDependencies = includeTestScopeDependencies.isSelected
        s.enableAiSuggestions = enableAiSuggestions.isSelected
        s.useLocalSettingsXml = useLocalSettingsXml.isSelected
        s.mavenCentralEnabled = mavenCentralEnabled.isSelected
        s.customRepositoryUrlEnabled = customRepositoryUrlEnabled.isSelected
        s.customRepositoryUrl = customRepositoryUrl.text.trim()
        s.customSearchApiEndpointEnabled = customSearchApiEndpointEnabled.isSelected
        s.customSearchApiEndpoint = customSearchApiEndpoint.text.trim()
    }

    override fun reset() {
        val s = settings.state
        autoResolveOnImport.isSelected = s.autoResolveOnImport
        autoSyncMavenAfterUpdate.isSelected = s.autoSyncMavenAfterUpdate
        includeTestScopeDependencies.isSelected = s.includeTestScopeDependencies
        enableAiSuggestions.isSelected = s.enableAiSuggestions
        useLocalSettingsXml.isSelected = s.useLocalSettingsXml
        mavenCentralEnabled.isSelected = s.mavenCentralEnabled
        customRepositoryUrlEnabled.isSelected = s.customRepositoryUrlEnabled
        customRepositoryUrl.text = s.customRepositoryUrl
        customSearchApiEndpointEnabled.isSelected = s.customSearchApiEndpointEnabled
        customSearchApiEndpoint.text = s.customSearchApiEndpoint
    }

    companion object {
        private const val HORIZONTAL_GAP = 8
    }
}
