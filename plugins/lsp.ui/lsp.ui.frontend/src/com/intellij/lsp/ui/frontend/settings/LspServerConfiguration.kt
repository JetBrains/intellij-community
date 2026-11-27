// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lsp.ui.frontend.settings

import com.intellij.configurationStore.Property
import com.intellij.execution.configuration.EnvironmentVariablesData
import com.intellij.icons.AllIcons
import com.intellij.lang.LangBundle
import com.intellij.lsp.ui.frontend.ConfigurableLspIntegrationProvider
import com.intellij.lsp.ui.frontend.LspUiBundle
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.fileTypes.FileNameMatcher
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.lang.lsWidget.impl.fus.LanguageServiceWidgetActionKind
import com.intellij.platform.lang.lsWidget.impl.fus.LanguageServiceWidgetUsagesCollector
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspPluginServerConfiguration
import com.intellij.platform.lsp.api.LspIntegrationSettings
import com.intellij.platform.lsp.api.LspIntegrationSettingsProvider
import com.intellij.platform.lsp.api.LspServerEnvironmentData
import com.intellij.util.execution.ParametersListUtil
import com.intellij.util.xmlb.XmlSerializerUtil
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.XCollection
import com.intellij.util.xmlb.annotations.XMap
import org.jetbrains.annotations.ApiStatus

@State(
  name = "LspServerSettings",
  storages = [Storage(StoragePathMacros.WORKSPACE_FILE, roamingType = RoamingType.LOCAL)],
)
@ApiStatus.Experimental
class LspIntegrationSettingsImpl : PersistentStateComponent<LspIntegrationSettingsImpl>, LspIntegrationSettings {
  @XCollection(style = XCollection.Style.v2)
  internal var servers: MutableList<LspServerConfiguration> = mutableListOf()

  @get:XMap(entryTagName = "pluginServer", keyAttributeName = "id")
  internal var pluginServers: MutableMap<String, PluginServerState> = LinkedHashMap()

  override fun getState(): LspIntegrationSettingsImpl = this

  override fun loadState(state: LspIntegrationSettingsImpl) {
    XmlSerializerUtil.copyBean(state, this)
  }

  override fun getPluginConfiguration(serverId: String): LspPluginServerConfiguration {
    val provider = LspIntegrationSettingsProvider.EP_NAME.extensionList.firstOrNull { it.serverId == serverId }
                   ?: error("No LSP server settings provider is registered for '$serverId'")
    return getPluginConfiguration(provider)
  }

  override fun createOpenSettingsAction(client: LspClient): AnAction? {
    // the name of the server in the list on the Language Servers page
    val serverName = when (client.providerClass) {
      // the list shows a server without a name under the default name
      ConfigurableLspIntegrationProvider::class.java ->
        client.descriptor.presentableName.ifEmpty { LspUiBundle.message("lsp.settings.default.name") }
      else -> LspIntegrationSettingsProvider.EP_NAME.extensionList
                .find { it.integrationProviderClass == client.providerClass }?.defaultConfiguration?.name ?: return null
    }
    val project = client.project
    return DumbAwareAction.create(LangBundle.message("language.services.widget.open.settings.action"), AllIcons.General.Settings) {
      val pageClass = LspServersConfigurable::class.java
      LanguageServiceWidgetUsagesCollector.actionInvoked(project, LanguageServiceWidgetActionKind.OpenSettings, pageClass)
      ShowSettingsUtil.getInstance().showSettingsDialog(project, pageClass) { page -> page.selectServer(serverName) }
    }
  }

  internal fun getPluginConfiguration(provider: LspIntegrationSettingsProvider): LspPluginServerConfiguration {
    val serverId = provider.serverId
    val state = pluginServers[serverId]
    return provider.defaultConfiguration.copy(
      arguments = state?.arguments?.toList() ?: provider.defaultConfiguration.arguments,
      filePatterns = state?.filePatterns?.toList() ?: provider.defaultConfiguration.filePatterns,
      initializationOptions = state?.initializationOptions ?: provider.defaultConfiguration.initializationOptions,
      environmentVariables = state?.environmentVariables?.let {
        LspServerEnvironmentData(
          variables = it.envs,
          passParentEnvironment = it.isPassParentEnvs,
        )
      }
                             ?: provider.defaultConfiguration.environmentVariables,
    )
  }

  internal fun updatePluginConfiguration(serverId: String, configuration: LspPluginServerConfiguration) {
    val state = pluginServers[serverId] ?: PluginServerState().also { pluginServers[serverId] = it }
    state.arguments = configuration.arguments.toMutableList()
    state.filePatterns = configuration.filePatterns.toMutableList()
    state.initializationOptions = configuration.initializationOptions
    state.environmentVariables.setEnvironment(
      configuration.environmentVariables.variables,
      configuration.environmentVariables.passParentEnvironment,
    )
  }

  internal class PluginServerState {
    @get:XCollection(style = XCollection.Style.v2, elementName = "argument")
    var arguments: MutableList<String> = mutableListOf()

    @get:XCollection(style = XCollection.Style.v2, elementName = "pattern")
    var filePatterns: MutableList<String> = mutableListOf()

    @Tag("initializationOptions")
    var initializationOptions: String = ""

    var environmentVariables: EnvironmentVariablesDataOptions = EnvironmentVariablesDataOptions()
  }

  internal companion object {
    fun getInstance(project: Project): LspIntegrationSettingsImpl =
      project.service<LspIntegrationSettings>() as LspIntegrationSettingsImpl
  }
}

@Tag("server")
internal data class LspServerConfiguration(
  @NlsSafe @Attribute("name")
  var name: String = "",

  @Attribute("enabled")
  var enabled: Boolean = true,

  @Attribute("executablePath")
  var executablePath: String = "",

  var envVars: EnvironmentVariablesDataOptions = EnvironmentVariablesDataOptions(),

  @Tag("arguments")
  var arguments: String = "",

  @Tag("filePatterns")
  var filePatterns: String = "",

  @Tag("initializationOptions")
  var initializationOptions: String = "",

  @Attribute("communicationMode")
  var communicationMode: CommunicationMode = CommunicationMode.STDIO,

  @Attribute("socketPort")
  var socketPort: Int = 0,
) {
  enum class CommunicationMode {
    STDIO,
    SOCKET
  }

  fun getFileExtensions(): List<String> {
    return filePatterns.split(";")
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .map { it.substringAfterLast(".") }
      .distinct()
  }

  fun getFileMatchers(): List<FileNameMatcher> {
    return filePatterns.split(";")
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .map { LspPatternsPanel.parsePattern(it) }
  }

  fun getArgumentsList(): List<String> {
    return ParametersListUtil.parse(arguments)
  }
}

@Tag("")
internal class EnvironmentVariablesDataOptions : BaseState() {
  // user order of env must be preserved - do not sort user input
  @Property(description = "Environment variables")
  @get:XMap(entryTagName = "env", keyAttributeName = "key")
  val envs by linkedMap<String, String>()

  var isPassParentEnvs by property(true)

  fun set(envData: EnvironmentVariablesData) {
    envs.clear()
    envs.putAll(envData.envs)
    isPassParentEnvs = envData.isPassParentEnvs
    incrementModificationCount()
  }

  fun get(): EnvironmentVariablesData = EnvironmentVariablesData.create(envs, isPassParentEnvs)

  internal fun setEnvironment(variables: Map<String, String>, passParentEnvironment: Boolean) {
    envs.clear()
    envs.putAll(variables)
    isPassParentEnvs = passParentEnvironment
    incrementModificationCount()
  }
}
