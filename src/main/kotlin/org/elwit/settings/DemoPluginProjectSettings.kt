package org.elwit.settings

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project

@Service(Service.Level.PROJECT)
@State(name = "DemoPluginSettings", storages = [Storage("demo-plugin.xml")])
class DemoPluginProjectSettings : PersistentStateComponent<DemoPluginSettingsState> {
    private var state = DemoPluginSettingsState()

    override fun getState(): DemoPluginSettingsState = state

    override fun loadState(state: DemoPluginSettingsState) {
        this.state = state
    }

    companion object {
        fun getInstance(project: Project): DemoPluginProjectSettings = project.service()
    }
}
