// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("FunctionName")

package com.intellij.mcpserver.configurables

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import com.intellij.icons.AllIcons
import com.intellij.ide.impl.ProjectUtil
import com.intellij.mcpserver.McpServerBundle
import com.intellij.mcpserver.clients.McpClient
import com.intellij.mcpserver.createSseServerJsonEntry
import com.intellij.mcpserver.createStdioMcpServerJsonConfiguration
import com.intellij.mcpserver.createStreamableServerJsonEntry
import com.intellij.mcpserver.util.getConsentDialog
import com.intellij.mcpserver.icons.McpserverIcons
import com.intellij.mcpserver.impl.IJ_MCP_AUTH_TOKEN
import com.intellij.mcpserver.impl.McpClientDetector
import com.intellij.mcpserver.impl.McpServerService
import com.intellij.mcpserver.impl.McpServerServiceImpl
import com.intellij.mcpserver.impl.McpServerTerminalPromotionDismissalState
import com.intellij.mcpserver.impl.util.network.isValidPort
import com.intellij.mcpserver.settings.McpServerSettings
import com.intellij.mcpserver.util.getHelpLink
import com.intellij.mcpserver.util.getPathForMcp
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.fileEditor.FileEditorComposite
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.NlsActions
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.compose.swing.ComposeSwingSearchableConfigurable
import com.intellij.platform.compose.swing.components.ActionLink
import com.intellij.platform.compose.swing.components.BrowserLink
import com.intellij.platform.compose.swing.components.Comment
import com.intellij.platform.compose.swing.components.FormGap
import com.intellij.platform.compose.swing.components.FormPanel
import com.intellij.platform.compose.swing.components.FormRightGap
import com.intellij.platform.compose.swing.components.FormScope
import com.intellij.platform.compose.swing.components.OptionButton
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.TaskCancellation
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.ui.JBColor
import com.intellij.util.io.createParentDirectories
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import com.intellij.util.ui.ColorizeProxyIcon
import com.intellij.util.ui.TextTransferable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.TestOnly
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.button.CheckBox
import org.jetbrains.compose.swing.components.style.icon
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.style.enabled
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.style.toolTip
import org.jetbrains.compose.swing.style.visible
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import javax.swing.Icon
import javax.swing.JComponent
import kotlin.io.path.createFile


@Service(Service.Level.APP)
private class McpServerSettingsCoroutineScope(val cs: CoroutineScope)

/**
 * Settings page of the MCP Server plugin, rendered with the Swing-Compose UI stack.
 *
 * Persisted flags are wired with [bind] (Compose state is the source of UI truth; the base derives
 * `isModified`/`apply`/`reset`). The remaining display state — server status, detected clients — is
 * plain Compose state driven by the plugin services.
 */
@ApiStatus.Internal
class McpServerSettingsConfigurable : ComposeSwingSearchableConfigurable() {
  private val PORT_TXT_WIDTH = 5
  private val TOKEN_TXT_COLUMNS = 36
  private val settings get() = McpServerSettings.getInstance()

  private var enabled by bind(settings::enableMcpServer)
  private var port by bind(settings::mcpServerPort)
  private var portChangedWarning by mutableStateOf<@NlsContexts.DetailedDescription String?>(null)

  // The token row is not backed by [McpServerSettings] - it edits a file - so the page tracks its modification itself.
  private var tokenValue by mutableStateOf("")
  private var tokenInEffect by mutableStateOf("")

  private var braveMode by bind(settings::enableBraveMode)
  private var showTerminalPromotion by bind(TerminalPromotionSetting::isShown, TerminalPromotionSetting::setShown)
  private var terminalAnsiHighlighting by bind(settings::enableTerminalAnsiHighlighting)

  private var serverRunning by mutableStateOf(false)
  private var sseUrl by mutableStateOf("")
  private var streamUrl by mutableStateOf("")
  private var globalClientRows by mutableStateOf<List<ClientRowState>>(emptyList())
  private var projectClients by mutableStateOf<ProjectClientsState?>(null)

  private val activeProject: Project? = ProjectUtil.getActiveProject()
  private val globalClientControllers = McpClientDetector.detectGlobalMcpClients()?.map { ClientController(it, project = null) } ?: emptyList()
  private var projectClientControllers = emptyList<ClientController>()
  private val disabledExplanationHtml: @NlsContexts.DetailedDescription String = buildDisabledExplanation()

  /** Runs only the enable-toggle coroutines, so [reset] can cancel the queued toggles as a unit. */
  @Suppress("RAW_SCOPE_CREATION")
  private val enableChangeScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  /** Runs the server restart from [apply], so the restart survives [disposeUIResources] on OK. */
  private val portChangeScope = service<McpServerSettingsCoroutineScope>().cs

  init {
    refreshServerStatus()
    globalClientRows = globalClientControllers.map { it.toRowState() }
  }

  override fun getDisplayName(): String = McpServerBundle.message("configurable.name.mcp.plugin")

  override fun getHelpTopic(): @NonNls String = "settings.mcp.server"

  override fun getId(): @NonNls String = "com.intellij.mcpserver.settings"

  override fun isModified(): Boolean = super.isModified() || tokenValue != tokenInEffect

  /** The token travels in HTTP headers and JSON client configs, so spaces and non-ASCII characters would make clients fail strangely. */
  private fun isValidToken(value: String): Boolean = value.isNotEmpty() && value.all { it.code in 33..126 }

  @Composable
  override fun ComposeContent() {
    FormPanel {
      EnableStatusRow()

      // Hidden rather than left out while the server is on, because the row being there is what stops the
      // enable row's gap below collapsing into the first group's gap above, and so puts everything below it
      // 8px lower. The page this replaced hid it with visibleIf and stood that way.
      // TODO Ask the page's owners whether those 8px are meant. They only show while the server is on - the
      //  state in which the row they come from is invisible - which reads more like a side effect of
      //  visibleIf than a decision. If they are not, this goes back to being an `if` and the page moves up.
      FormRow { Comment(disabledExplanationHtml, modifier = SwingModifier.styleable { visible(!enabled) }) }

      if (enabled) {
        projectClients?.let { ProjectClientsGroup(it) }
        ClientsGroup()
        ManualConfigGroup()
        CommandExecutionGroup()
      }

      TerminalGroup()
    }

    LaunchedEffect(Unit) { initialize() }
  }

  override fun reset() {
    super.reset()
    // A pending toggle is stale once the checkbox reverts: it would re-apply a discarded click after this reset.
    val staleToggles = enableChangeScope.coroutineContext.job.children.toList()
    staleToggles.forEach { it.cancel() }
    // Revert the live server state to the persisted value (the enable toggle starts/stops it eagerly).
    // Not cancellable: the checkbox is already reverted, so the restoration has to complete.
    runWithModalProgressBlocking(
      ModalTaskOwner.guess(),
      McpServerBundle.message("apply.mcp.server.state.progress.text"),
      TaskCancellation.nonCancellable(),
    ) {
      // The join cannot hang under this modal dialog: the EDT dispatcher resumes a cancelled coroutine
      // with ModalityState.any(). After the join no toggle can touch the server, so the persisted value wins.
      staleToggles.joinAll()
      updateServerSettings(settings.enableMcpServer)
      refreshServerStatus()
    }
    portChangedWarning = null
  }

  override fun apply() {
    // we need to check this before applying the settings.
    val portChanged = port != settings.mcpServerPort
    val tokenChanged = tokenValue != tokenInEffect
    if (tokenChanged && !isValidToken(tokenValue)) {
      Messages.showErrorDialog(McpServerBundle.message("mcp.server.global.token.error"),
                               McpServerBundle.message("mcp.server.global.token.error.title"))
      return
    }
    super.apply()
    if (tokenChanged) {
      // The new token is live at once: every request compares against the value the service keeps.
      McpServerServiceImpl.getInstance().updateGlobalAuthToken(tokenValue)
      tokenInEffect = tokenValue
      // The written client entries hold the old token, so their status has to be recomputed.
      refreshClients(resetAutoConfig = true)
    }
    if (portChanged) {
      // A toggle that holds the lock refreshes `port` to the running server's port, so read it before queuing.
      val requestedPort = port
      // The restart touches the server like a toggle does, so it queues behind the toggles under the same lock.
      // The restart runs outside `enableChangeScope`, because `disposeUIResources` cancels that scope on OK.
      portChangeScope.launch(Dispatchers.EDT + ModalityState.stateForComponent(getContent()).asContextElement()) {
        enableChangeMutex.withLock {
          updateServerSettings(settings.enableMcpServer, requestedPort)
          val service = McpServerService.getInstance()
          // The user can turn the server off before Apply. `service.port` throws when no server runs, so check `isRunning` first.
          if (service.isRunning) {
            if (requestedPort != service.port) {
              portChangedWarning =
                McpServerBundle.message("mcp.server.port.changed.warning.message", requestedPort.toString(), service.port.toString())
            }
          }
        }
        refreshServerStatus()
        // Note that we need to reset auto-config for all clients, as the port may have changed.
        refreshClients(resetAutoConfig = true)
      }
    }
  }

  private suspend fun updateServerSettings(enabled: Boolean, port: Int? = null) {
    // Note that when this function is called concurrently by different threads/coroutines
    // it might lead to a race condition on currentServer, e.g. multiple threads will attempt to
    // stop it. In addition, multiple threads might call startGlobalServer in parallel, creating
    // multiple uncontrolled instances. For soundness, the life-cycle of the server and the creation
    // of a new instance should be protected by e.g. a Mutex.
    withContext(Dispatchers.Default) {
      McpServerServiceImpl.getInstance().settingsChanged(enabled, port)
    }
  }

  override fun disposeUIResources() {
    // A toggle already inside its background block outlives the cancel, so `enabled` cannot prove the
    // live server state. The scheduled reset joins the toggles, then applies the persisted setting.
    val staleToggles = enableChangeScope.coroutineContext.job.children.toList()
    enableChangeScope.cancel()
    McpServerServiceImpl.getInstance().scheduleResetToSettings(after = staleToggles)
    super.disposeUIResources()
  }

  @Composable
  private fun FormScope.EnableStatusRow() {
    FormRow(bottomGap = FormGap.SMALL) {
      // The label reads as a caption for the links that follow it, so they keep a small gap from it and
      // from each other rather than the gap that separates two unrelated controls.
      CheckBox(
        text = if (serverRunning) McpServerBundle.message("enable.mcp.server.when.enabled")
        else McpServerBundle.message("enable.mcp.server"),
        checked = enabled,
        modifier = SwingModifier.gap(FormRightGap.SMALL),
        onCheckedChange = ::requestEnabledChange,
      )
    }
    if (enabled) {
      FormGroup(McpServerBundle.message("mcp.server.global.configuration"), indent = true) {
        FormRow(McpServerBundle.message("mcp.server.global.port.label")) {
          TextField(
            value = port.toString(),
            onValueChange = { newVal ->
              newVal.toIntOrNull()?.let { parsedPort ->
                if (isValidPort(parsedPort)) {
                  port = parsedPort
                  portChangedWarning = null
                }
              }
            },
            modifier = SwingModifier.gap(FormRightGap.SMALL),
            columns = PORT_TXT_WIDTH
          )
          portChangedWarning?.let {
            Label(text = "", modifier = SwingModifier.gap(FormRightGap.SMALL), style = { icon(AllIcons.General.Warning) })
            Comment(it)
          }
        }
        FormRow {
          BrowserLink(
            text = sseUrl,
            url = sseUrl,
            modifier = SwingModifier.gap(FormRightGap.SMALL).styleable { toolTip(sseUrl) },
          )
          BrowserLink(text = streamUrl, url = streamUrl, modifier = SwingModifier.styleable { toolTip(streamUrl) })
        }
        FormRow(McpServerBundle.message("mcp.server.global.token"),
                comment = McpServerBundle.message("mcp.server.global.token.comment", IJ_MCP_AUTH_TOKEN)) {
          TextField(
            value = tokenValue,
            onValueChange = { tokenValue = it },
            modifier = SwingModifier.gap(FormRightGap.SMALL),
            columns = TOKEN_TXT_COLUMNS,
          )
          ActionLink(
            text = McpServerBundle.message("copy.mcp.server.token"),
            onClick = { CopyPasteManager.getInstance().setContents(TextTransferable(tokenValue as CharSequence)) },
            modifier = SwingModifier.styleable { toolTip(McpServerBundle.message("copy.mcp.server.token.tooltip")) },
          )
        }
        if (tokenValue != tokenInEffect && !isValidToken(tokenValue)) {
          FormComment(McpServerBundle.message("mcp.server.global.token.invalid"))
        }
      }
    }
  }

  @OptIn(LowLevelLocalMachineAccess::class)
  private fun exportEnvToken(tokenFile: Path): String =
    if (OS.CURRENT == OS.Windows) {
      $$"$env:$$IJ_MCP_AUTH_TOKEN = Get-Content \"$$tokenFile\""
    }
    else {
      $$"export $$IJ_MCP_AUTH_TOKEN=\"$(cat \"$$tokenFile\")\""
    }

  @Composable
  private fun FormScope.ProjectClientsGroup(projectClients: ProjectClientsState) {
    val tokenFile = McpServerService.getInstance().globalAuthTokenFile
    FormGroup(McpServerBundle.message("settings.client.project.group", projectClients.projectName), indent = false) {
      FormComment(McpServerBundle.message("settings.client.project.setup.description", IJ_MCP_AUTH_TOKEN))
      FormIndent {
        FormRow {
          ActionLink(
            text = McpServerBundle.message("settings.client.project.setup.copy.env.cmd"),
            onClick = { CopyPasteManager.getInstance().setContents(TextTransferable(exportEnvToken(tokenFile) as CharSequence)) },
            modifier = SwingModifier.styleable { toolTip(McpServerBundle.message("settings.client.project.setup.copy.env.cmd.tooltip")) },
          )
        }
      }
      FormIndent {
        projectClients.clients.forEach { key(it.displayName) { ClientRows(it) } }
      }
    }
  }

  @Composable
  private fun FormScope.ClientsGroup() {
    FormGroup(McpServerBundle.message("settings.client.group"), indent = false) {
      FormComment(McpServerBundle.message("settings.setup.description"))
      FormIndent {
        globalClientRows.forEach { key(it.displayName) { ClientRows(it) } }
      }
    }
  }

  @Composable
  private fun FormScope.ManualConfigGroup() {
    val server = McpServerService.getInstance()
    FormGroup(McpServerBundle.message("mcp.general.client"), indent = false) {
      FormComment(McpServerBundle.message("settings.comment.manual.config"))
      FormIndent {
        // The copy actions read the server port, so they stay disabled until the server runs.
        FormRow {
          Button(
            McpServerBundle.message("copy.mcp.server.sse.configuration"),
            style = { enabled(serverRunning) },
            onClick = {
              copyJsonToClipboard(createSseServerJsonEntry(server.port,
                                                           mcpPath(),
                                                           server.getGlobalAuthToken()))
            },
          )
          Button(
            McpServerBundle.message("copy.mcp.server.stdio.configuration"),
            style = { enabled(serverRunning) },
            onClick = {
              copyJsonToClipboard(createStdioMcpServerJsonConfiguration(server.port,
                                                                        mcpPath(),
                                                                        server.getGlobalAuthToken()))
            },
          )
          Button(
            McpServerBundle.message("copy.mcp.server.stream.configuration"),
            style = { enabled(serverRunning) },
            onClick = {
              copyJsonToClipboard(createStreamableServerJsonEntry(server.port,
                                                                  mcpPath(),
                                                                  server.getGlobalAuthToken()))
            },
          )
        }
      }
    }
  }

  @Composable
  private fun FormScope.CommandExecutionGroup() {
    FormGroup(McpServerBundle.message("border.title.commands.execution")) {
      FormRow(
        comment = McpServerBundle.message(
          "text.warning.enabling.brave.mode.will.allow.terminal.commands.to.execute.without.confirmation.use.with.caution"
        ),
      ) {
        CheckBox(
          text = McpServerBundle.message("checkbox.enable.brave.mode.skip.command.execution.confirmations"),
          checked = braveMode,
          onCheckedChange = { braveMode = it },
        )
      }
    }
  }

  @Composable
  private fun FormScope.TerminalGroup() {
    FormGroup(McpServerBundle.message("settings.terminal.group"), indent = false) {
      FormRow(comment = McpServerBundle.message("settings.terminal.promotion.comment", McpServerBundle.ideDisplayName())) {
        CheckBox(
          text = McpServerBundle.message("settings.terminal.promotion.show"),
          checked = showTerminalPromotion,
          onCheckedChange = { showTerminalPromotion = it },
        )
      }
      FormRow(comment = McpServerBundle.message("settings.terminal.ansi.highlighting.flag.comment")) {
        CheckBox(
          text = McpServerBundle.message("settings.terminal.ansi.highlighting.flag"),
          checked = terminalAnsiHighlighting,
          onCheckedChange = { terminalAnsiHighlighting = it },
        )
      }
    }
  }

  /** One client: its name on a row of its own, then the button that configures it and how it stands. */
  @Composable
  private fun FormScope.ClientRows(state: ClientRowState) {
    // Detecting the per-transport options touches client config, so it is loaded off the UI thread when the rows appear.
    // The rows appear while the server is still starting, and the URL options need its port.
    // serverRunning is a key, so the load runs again when the server state flips.
    val options by produceState(emptyList(), serverRunning) { value = state.loadOptions() }

    FormRow(topGap = FormGap.SMALL) { Label(state.displayName) }
    FormRow {
      // The configure actions need the port, so the button stays disabled until the server runs.
      OptionButton(
        text = McpServerBundle.message("autoconfigure.mcp.server"),
        onClick = state.onAutoConfigure,
        options = options,
        addSeparator = false,
        enabled = serverRunning,
      )
      state.statusIcon?.let {
        Label(text = "", modifier = SwingModifier.gap(FormRightGap.SMALL), style = { icon(it) })
      }
      if (state.statusText.isNotEmpty()) {
        if (state.statusIsComment) Comment(state.statusText) else Label(state.statusText)
      }
    }
  }

  private suspend fun initialize() {
    val project = activeProject ?: return
    val detected = withContext(Dispatchers.Default) { McpClientDetector.detectProjectMcpClients(project) }
    if (detected.isEmpty()) return
    projectClientControllers = detected.map { ClientController(it, project) }
    projectClients = ProjectClientsState(project.name, projectClientControllers.map { it.toRowState() })
  }

  /**
   * Applies the enable toggles to the server in click order. The lock is fair and is taken on the EDT
   * before the first suspension, so a later toggle cannot overtake a slow earlier one on [Dispatchers.Default].
   */
  private val enableChangeMutex = Mutex()

  private fun requestEnabledChange(requested: Boolean) {
    enableChangeScope.launch(Dispatchers.EDT + ModalityState.stateForComponent(getContent()).asContextElement()) {
      if (!ConsentValidator.isValidNewValue(requested, activeProject)) return@launch
      enabled = requested
      enableChangeMutex.withLock {
        updateServerSettings(requested)
      }
      refreshServerStatus()
    }
  }

  @TestOnly
  suspend fun joinEnableChanges() {
    enableChangeScope.coroutineContext.job.children.toList().joinAll()
  }

  private fun refreshServerStatus() {
    val service = McpServerService.getInstance()
    serverRunning = service.isRunning
    if (serverRunning) {
      port = service.port
    }
    sseUrl = if (serverRunning) service.serverSseUrl else ""
    streamUrl = if (serverRunning) service.serverStreamUrl else ""
    // An unapplied edit in the token field survives a refresh; otherwise the field shows the token in effect.
    if (tokenValue == tokenInEffect) {
      val token = service.getGlobalAuthToken().second
      tokenValue = token
      tokenInEffect = token
    }
  }

  private fun refreshClients(resetAutoConfig: Boolean = false) {
    globalClientRows = globalClientControllers.map {
      it.refresh(resetAutoConfig)
      it.toRowState()
    }
    projectClients = projectClientControllers.takeIf { it.isNotEmpty() }?.let { controllers ->
      projectClients?.copy(clients = controllers.map {
        it.refresh(resetAutoConfig)
        it.toRowState()
      })
    }
  }

  private fun buildDisabledExplanation(): @NlsContexts.DetailedDescription String =
    McpServerBundle.message(
      "settings.explanation.when.server.disabled",
      McpServerBundle.message("mcp.server.status.bar.popup.description"),
      getHelpLink("mcp-server.html#supported-tools"),
      McpServerBundle.message("mcp.server.status.bar.popup.all.mcp.tools"),
      McpServerBundle.message("mcp.server.status.bar.popup.clients.hint"),
      globalClientControllers.joinToString("<br/>") { " • " + it.client.mcpClientInfo.displayName },
    )

  private fun copyJsonToClipboard(json: JsonElement) {
    CopyPasteManager.getInstance().setContents(TextTransferable(McpClient.json.encodeToString(json) as CharSequence))
  }

  private fun mcpPath(): String? = activeProject?.getPathForMcp()

  /** Owns the mutable per-client status and derives an immutable [ClientRowState] for the view. */
  private inner class ClientController(val client: McpClient, val project: Project?) {
    private var isConfigured = client.isConfigured() ?: false
    private var isConfigUpToDate = client.isConfigUpToDate() && !client.missesScopeHeaders()
    private var autoConfigured = false
    private var errorMessage: String? = null

    fun toRowState(): ClientRowState {
      val status = status()
      return ClientRowState(
        displayName = client.mcpClientInfo.displayName,
        statusIcon = status.icon,
        statusText = status.text,
        statusIsComment = status.isComment,
        loadOptions = ::loadOptions,
        onAutoConfigure = { performConfiguration { client.autoConfigure() } },
      )
    }

    fun refresh(resetAutoConfig: Boolean) {
      if (resetAutoConfig) {
        autoConfigured = false
      }
      isConfigured = client.isConfigured() ?: false
      isConfigUpToDate = client.isConfigUpToDate() && !client.missesScopeHeaders()
    }

    /** How the client stands, in the order the states override one another. */
    private fun status(): ClientStatus {
      val error = errorMessage
      if (error != null) {
        return ClientStatus.problem(McpServerBundle.message("mcp.server.client.autoconfig.error", error))
      }

      val transport = client.getTransportTypesDisplayString()
      val configured =
        if (transport != null) McpServerBundle.message("mcp.server.configured.with.transport", transport)
        else McpServerBundle.message("mcp.server.configured")

      return when {
        autoConfigured -> ClientStatus.configured(McpServerBundle.message("mcp.server.client.restart.info.settings", configured))
        isConfigured && isConfigUpToDate -> ClientStatus.configured(configured)
        isConfigured -> ClientStatus.problem(McpServerBundle.message("mcp.server.configured.port.invalid"))
        else -> ClientStatus(
          icon = ColorizeProxyIcon.Simple(McpserverIcons.Expui.StatusDisabled, JBColor.GRAY),
          text = McpServerBundle.message("mcp.server.not.configured"),
          isComment = true,
        )
      }
    }

    suspend fun loadOptions(): List<AnAction> =
      withContext(Dispatchers.Default) {
        buildList {
          if (runCatching { client.getStreamableHttpConfig() }.getOrNull() != null) {
            add(action(McpServerBundle.message("configure.with.0.transport", "Streamable HTTP")) {
              performConfiguration {
                // reevaluate the httpConfig, make sure the configuration is up to date.
                client.getStreamableHttpConfig()?.let { config -> client.configure(config) }
              }
            })
          }
          if (runCatching { client.getSSEConfig() }.getOrNull() != null) {
            add(action(McpServerBundle.message("configure.with.0.transport", "SSE")) {
              performConfiguration {
                // reevaluate the SSEConfig, make sure the configuration is up to date.
                client.getSSEConfig()?.let { config ->
                  client.configure(config)
                }
              }
            })
          }
          add(action(McpServerBundle.message("configure.with.0.transport", "Stdio")) {
            performConfiguration { client.configure(client.getStdioConfig()) }
          })
          add(action(McpServerBundle.message("open.settings.json")) { event ->
            requestOpenFileInEditor(client.configPath, event.project ?: project)
          })
          add(action(McpServerBundle.message("copy.mcp.server.configuration")) { event ->
            event.coroutineScope.launch {
              copyJsonToClipboard(buildJsonObject {
                put(McpClient.productSpecificServerKey(), McpClient.json.encodeToJsonElement(client.getPreferredConfig()))
              })
              showCopiedBallon(event)
            }
          })
        }
      }

    private fun performConfiguration(action: suspend () -> Unit) {
      runCatching {
        runWithModalProgressBlocking(
          ModalTaskOwner.guess(),
          McpServerBundle.message("autoconfigure.progress.title"),
          TaskCancellation.nonCancellable(),
        ) {
          action()
        }
      }.onFailure {
        thisLogger().info(it)
        errorMessage =
          (it as? McpClient.McpClientConfigurationException)?.message
          ?: McpServerBundle.message("mcp.server.client.autoconfig.unknown.error")
      }.onSuccess {
        errorMessage = null
        isConfigured = true
        isConfigUpToDate = true
        autoConfigured = true
      }
      refreshClients()
    }
  }
}

/**
 * Whether the terminal promotion is shown, which is what the settings page offers, said the other way round
 * from what is stored: the store records that the user dismissed it.
 */
@ApiStatus.Internal
object TerminalPromotionSetting {
  fun isShown(): Boolean = !McpServerTerminalPromotionDismissalState.isDismissed()

  fun setShown(shown: Boolean) {
    if (shown) McpServerTerminalPromotionDismissalState.showAgain() else McpServerTerminalPromotionDismissalState.dismiss()
  }
}

@Immutable
internal data class ProjectClientsState(
  val projectName: String,
  val clients: List<ClientRowState>,
)

@Immutable
internal data class ClientRowState(
  val displayName: String,
  val statusIcon: Icon?,
  @NlsContexts.DetailedDescription
  val statusText: String,
  val statusIsComment: Boolean,
  val loadOptions: suspend () -> List<AnAction>,
  val onAutoConfigure: () -> Unit,
)

/**
 * The icon and the line beside a client's button: what is wrong with a client is said as a comment, what is
 * right about it as ordinary text.
 */
private class ClientStatus(
  val icon: Icon,
  val text: @NlsContexts.DetailedDescription String,
  val isComment: Boolean,
) {
  companion object {
    fun configured(text: @NlsContexts.DetailedDescription String): ClientStatus =
      ClientStatus(McpserverIcons.Expui.StatusEnabled, text, isComment = false)

    fun problem(text: @NlsContexts.DetailedDescription String): ClientStatus =
      ClientStatus(AllIcons.General.Error, text, isComment = true)
  }
}

private fun action(text: @NlsActions.ActionText String, perform: (AnActionEvent) -> Unit): AnAction = object : AnAction(text) {
  override fun actionPerformed(e: AnActionEvent) {
    perform(e)
  }
}

private object ConsentValidator : CheckboxValidator {
  override fun isValidNewValue(isSelected: Boolean, project: Project?): Boolean =
    !isSelected || getConsentDialog(project)
}

private interface CheckboxValidator {
  fun isValidNewValue(isSelected: Boolean, project: Project?): Boolean
}

@ApiStatus.Internal
fun requestOpenFileInEditor(filePath: Path, project: Project?): CompletableFuture<FileEditorComposite>? {
  if (project == null) {
    return null
  }
  val definitelyCreatedFile = if (!Files.exists(filePath)) {
    filePath.createParentDirectories().createFile()
  }
  else {
    filePath
  }
  val virtualFile = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(definitelyCreatedFile) ?: return null
  return FileEditorManager.getInstance(project).requestOpenFile(virtualFile, FileEditorOpenRequest.withFocus(true))
}

private fun showCopiedBallon(event: AnActionEvent) {
  JBPopupFactory.getInstance()
    .createHtmlTextBalloonBuilder(McpServerBundle.message("json.configuration.copied.to.clipboard"), null, null, null).createBalloon()
    .showInCenterOf(event.inputEvent?.source as JComponent)
}
