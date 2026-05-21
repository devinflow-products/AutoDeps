package org.elwit.settings

/**
 * Serializable project settings for the Demo plugin (stored in .idea/demo-plugin.xml).
 */
class DemoPluginSettingsState {
    var autoResolveOnImport: Boolean = true
    var autoSyncMavenAfterUpdate: Boolean = true
    var includeTestScopeDependencies: Boolean = true
    var enableAiSuggestions: Boolean = true
    var useLocalSettingsXml: Boolean = false
    var mavenCentralEnabled: Boolean = true
    var customRepositoryUrlEnabled: Boolean = true
    var customRepositoryUrl: String = ""
    var customSearchApiEndpointEnabled: Boolean = false
    var customSearchApiEndpoint: String = ""
}
