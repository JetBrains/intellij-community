package com.intellij.terminal.frontend.view.impl

// @spec community/plugins/terminal/openspec/specs/startup-metrics/spec.md
// @spec community/plugins/terminal/openspec/specs/typeahead/spec.md

import com.intellij.execution.impl.EditorTextDecorationApplier
import com.intellij.execution.impl.createEditorTextDecorationApplier
import com.intellij.ide.ActivityTracker
import com.intellij.ide.dnd.DnDSupport
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.isFocusAncestor
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.util.coroutines.childScope
import com.intellij.platform.util.coroutines.flow.mapStateIn
import com.intellij.psi.PsiDocumentManager
import com.intellij.terminal.JBTerminalSystemSettingsProviderBase
import com.intellij.terminal.TerminalTitle
import com.intellij.terminal.actions.TerminalPlatformDataKeys
import com.intellij.terminal.frontend.fus.TerminalCommandCompletionStatistics
import com.intellij.terminal.frontend.fus.TerminalShortcutsPressStatistics
import com.intellij.terminal.frontend.fus.TerminalStartupTracker
import com.intellij.terminal.frontend.fus.TerminalTabLocationTracker
import com.intellij.terminal.frontend.fus.installTypingLatencyTracker
import com.intellij.terminal.frontend.view.TerminalKeyEvent
import com.intellij.terminal.frontend.view.TerminalKeyEventsListener
import com.intellij.terminal.frontend.view.TerminalTextSelectionModel
import com.intellij.terminal.frontend.view.TerminalView
import com.intellij.terminal.frontend.view.TerminalViewSessionState
import com.intellij.terminal.frontend.view.completion.ShellDataGeneratorsExecutorReworkedImpl
import com.intellij.terminal.frontend.view.completion.ShellRuntimeContextProviderReworkedImpl
import com.intellij.terminal.frontend.view.completion.TerminalCommandCompletionTypingListener
import com.intellij.terminal.frontend.view.hyperlinks.FrontendTerminalHyperlinkFacade
import com.intellij.terminal.frontend.view.hyperlinks.installHyperlinksProcessing
import com.intellij.terminal.frontend.view.hyperlinks.installOsc8HyperlinksProcessing
import com.intellij.terminal.frontend.view.impl.dnd.TerminalViewDropHandler
import com.intellij.terminal.frontend.view.inlineCompletion.TerminalInlineCompletionController
import com.intellij.terminal.frontend.view.typeahead.TerminalTypeAhead
import com.intellij.terminal.frontend.view.typeahead.TerminalTypeAheadOutputModelControllerV2
import com.intellij.terminal.frontend.view.typeahead.v3.AlternateBufferTypeAheadHandler
import com.intellij.terminal.frontend.view.typeahead.v3.PrimaryBufferTypeAheadHandler
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadOutputModelControllerV3
import com.intellij.terminal.refreshVfsOnFocusChange
import com.intellij.ui.components.JBLayeredPane
import com.intellij.ui.components.panels.ListLayout
import com.intellij.util.asDisposable
import com.intellij.util.containers.ContainerUtil
import com.intellij.util.ui.components.BorderLayoutPanel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.plugins.terminal.TerminalPanelMarker
import org.jetbrains.plugins.terminal.block.completion.ShellCommandSpecsManagerImpl
import org.jetbrains.plugins.terminal.block.completion.spec.impl.TerminalCommandCompletionServices
import org.jetbrains.plugins.terminal.block.output.TerminalOutputEditorInputMethodSupport
import org.jetbrains.plugins.terminal.block.output.TerminalTextHighlighter
import org.jetbrains.plugins.terminal.block.reworked.TerminalAiInlineCompletion
import org.jetbrains.plugins.terminal.block.reworked.TerminalSessionModel
import org.jetbrains.plugins.terminal.block.reworked.TerminalSessionModelImpl
import org.jetbrains.plugins.terminal.block.reworked.lang.TerminalOutputPsiFile
import org.jetbrains.plugins.terminal.block.ui.TerminalUiUtils
import org.jetbrains.plugins.terminal.block.ui.addToLayer
import org.jetbrains.plugins.terminal.block.ui.calculateGridGeometry
import org.jetbrains.plugins.terminal.block.ui.calculateTerminalSize
import org.jetbrains.plugins.terminal.fus.TerminalStartupFusInfo
import org.jetbrains.plugins.terminal.hyperlinks.TerminalHyperlinkDataKeys
import org.jetbrains.plugins.terminal.session.TerminalGridSize
import org.jetbrains.plugins.terminal.session.TerminalStartupOptions
import org.jetbrains.plugins.terminal.session.impl.TerminalSession
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalGridGeometryDto
import org.jetbrains.plugins.terminal.util.convertNativePathToNioPath
import org.jetbrains.plugins.terminal.util.getNow
import org.jetbrains.plugins.terminal.view.TerminalContentChangeEvent
import org.jetbrains.plugins.terminal.view.TerminalCursorOffsetChangeEvent
import org.jetbrains.plugins.terminal.view.TerminalOffset
import org.jetbrains.plugins.terminal.view.TerminalOutputModel
import org.jetbrains.plugins.terminal.view.TerminalOutputModelListener
import org.jetbrains.plugins.terminal.view.TerminalOutputModelsSet
import org.jetbrains.plugins.terminal.view.TerminalSendTextBuilder
import org.jetbrains.plugins.terminal.view.impl.MutableTerminalOutputModel
import org.jetbrains.plugins.terminal.view.impl.MutableTerminalOutputModelImpl
import org.jetbrains.plugins.terminal.view.impl.TerminalOutputModelsSetImpl
import org.jetbrains.plugins.terminal.view.impl.TerminalSendTextBuilderImpl
import org.jetbrains.plugins.terminal.view.impl.TerminalSendTextOptions
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalBlocksModel
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalOutputStatus
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalShellIntegration
import java.awt.Component
import java.awt.Dimension
import java.awt.Point
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.FocusEvent
import java.awt.event.FocusListener
import java.nio.file.Path
import javax.swing.JComponent
import javax.swing.JPanel
import kotlin.math.min

@Suppress("TestOnlyProblems")
@ApiStatus.Internal
class TerminalViewImpl(
  private val project: Project,
  private val settings: JBTerminalSystemSettingsProviderBase,
  startupFusInfo: TerminalStartupFusInfo?,
  override val coroutineScope: CoroutineScope,
) : TerminalView {
  override val sessionDeferred: CompletableDeferred<TerminalSession> = CompletableDeferred(coroutineScope.coroutineContext.job)

  @VisibleForTesting
  val sessionModel: TerminalSessionModel

  private val encodingManager: TerminalKeyEncodingManager
  private val controller: TerminalSessionController

  private val terminalInput: TerminalInput
  private val terminalSearchController: TerminalSearchController

  @VisibleForTesting
  val outputEditor: EditorImpl

  private val mutableAlternateBufferEditorDeferred: CompletableDeferred<EditorImpl> =
    CompletableDeferred(coroutineScope.coroutineContext.job)

  /**
   * Completes when the view creates the alternate buffer editor on the first switch to the alternate buffer.
   * Wait for it or use [getNow] to reach the editor. Do not create the editor in other places.
   */
  @VisibleForTesting
  val alternateBufferEditorDeferred: Deferred<EditorImpl> = mutableAlternateBufferEditorDeferred

  private val alternateBufferOutputModel: MutableTerminalOutputModel
  private val alternateBufferModelController: TerminalOutputModelController

  @VisibleForTesting
  val outputEditorDecorationApplier: EditorTextDecorationApplier

  private val scrollingModel: TerminalOutputScrollingModel

  @VisibleForTesting
  var isAlternateScreenBuffer: Boolean = false

  /** The geometry of the last resize event sent, so an equal one is not sent again. */
  private var lastSentGeometry: TerminalGridGeometryDto? = null

  private val terminalPanel: TerminalPanel
  private val tabLocationTracker: TerminalTabLocationTracker

  @VisibleForTesting
  val outputEditorKeyEventsHandler: TerminalKeyEventsHandler

  @VisibleForTesting
  val shellIntegrationFeaturesInitJob: Job

  override val component: JComponent
    get() = terminalPanel
  override val preferredFocusableComponent: JComponent
    get() = terminalPanel.preferredFocusableComponent
  override val gridSize: TerminalGridSize?
    get() = getCurEditor()?.calculateTerminalSize()
  override val gridGeometry: TerminalGridGeometryDto?
    get() = getCurEditor()?.calculateGridGeometry()
  override val title: TerminalTitle = TerminalTitle()

  private val mutableOutputModels: TerminalOutputModelsSetImpl
  override val outputModels: TerminalOutputModelsSet

  override val textSelectionModel: TerminalTextSelectionModel

  private val mutableSessionState: MutableStateFlow<TerminalViewSessionState> = MutableStateFlow(TerminalViewSessionState.NotStarted)
  override val sessionState: StateFlow<TerminalViewSessionState> = mutableSessionState.asStateFlow()

  private val mutableKeyEventsFlow = MutableSharedFlow<TerminalKeyEvent>(
    replay = 0,                 // Do not use replay cache because we don't need to send the last event to the new collector
    extraBufferCapacity = 100,  // Add some meaningful buffer for slow collectors.
    onBufferOverflow = BufferOverflow.DROP_OLDEST
  )
  override val keyEventsFlow: Flow<TerminalKeyEvent> = mutableKeyEventsFlow.asSharedFlow()
  private val keyEventsListeners = ContainerUtil.createLockFreeCopyOnWriteList<TerminalKeyEventsListener>().apply {
    add(object : TerminalKeyEventsListener {
      override fun afterKeyEvent(event: TerminalKeyEvent) {
        check(mutableKeyEventsFlow.tryEmit(event))
      }
    })
  }

  override val workingDirectoryFlow: StateFlow<Path?>
  override val bracketedPasteMode: StateFlow<Boolean>

  override val shellIntegrationDeferred: CompletableDeferred<TerminalShellIntegration> =
    CompletableDeferred(coroutineScope.coroutineContext.job)
  override val startupOptionsDeferred: CompletableDeferred<TerminalStartupOptions> =
    CompletableDeferred(coroutineScope.coroutineContext.job)

  private val startupTracker: TerminalStartupTracker?

  init {
    sessionModel = TerminalSessionModelImpl()
    workingDirectoryFlow = sessionModel.terminalState.mapStateIn(coroutineScope.childScope("workingDirectoryFlow")) {
      val directoryString = it.currentDirectory ?: return@mapStateIn null
      val eelDescriptor = sessionDeferred.getNow()?.eelDescriptor ?: return@mapStateIn null
      convertNativePathToNioPath(directoryString, eelDescriptor)
    }
    bracketedPasteMode = sessionModel.terminalState.mapStateIn(coroutineScope.childScope("bracketedPasteMode")) {
      it.isBracketedPasteMode
    }

    encodingManager = TerminalKeyEncodingManager(sessionModel)

    // Use the same instance of the tracker for both editors to report the metrics only once.
    // Usually, the cursor is painted or output received first in the output editor
    // because it is shown by default on a new session opening.
    // But in the case of session restoration in RemDev, there can be an alternate buffer.
    startupTracker = startupFusInfo?.let { TerminalStartupTracker(it) }

    terminalInput = TerminalInput(
      sessionDeferred,
      sessionModel,
      coroutineScope.childScope("TerminalInput"),
      encodingManager,
      onInputChannelReady = { startupTracker?.shellStarted() },
    )
    installSessionColorSchemeUpdating(terminalInput, coroutineScope.childScope("TerminalColorSchemeUpdating"))
    installSessionCursorStateUpdating(terminalInput, coroutineScope.childScope("TerminalCursorStateUpdating"))

    // The session controller writes to the alternate model before the view switches to it.
    // So the model is created here, and its editor is created on the first switch (see getOrCreateAlternateBufferEditor).
    alternateBufferOutputModel = MutableTerminalOutputModelImpl(DocumentImpl("", true), maxOutputLength = 0)
    alternateBufferModelController = createOutputModelController(
      project,
      alternateBufferOutputModel,
      shellIntegrationDeferred,
      coroutineScope.childScope("TerminalAlternateTypeAheadOutputModelController"),
      isAlternateBuffer = true,
    )

    outputEditor = TerminalEditorFactory.createOutputEditor(project, settings, coroutineScope.childScope("TerminalOutputEditor"))
    outputEditor.putUserData(TerminalInput.KEY, terminalInput)
    val outputModel = MutableTerminalOutputModelImpl(outputEditor.document, maxOutputLength = TerminalUiUtils.getDefaultMaxOutputLength())

    scrollingModel = TerminalOutputScrollingModelImpl(outputEditor, outputModel, sessionModel,
                                                      coroutineScope.childScope("TerminalOutputScrollingModel"))
    outputEditor.putUserData(TerminalOutputScrollingModel.KEY, scrollingModel)

    val outputModelController = createOutputModelController(
      project,
      outputModel,
      shellIntegrationDeferred,
      coroutineScope.childScope("TerminalTypeAheadOutputModelController")
    )
    val typeAhead = outputModelController as? TerminalTypeAhead

    val outputEditorFeatures = installBufferEditorFeatures(
      editor = outputEditor,
      model = outputModel,
      scrollingModel = scrollingModel,
      typeAhead = typeAhead,
      coroutineScope = coroutineScope.childScope("TerminalOutputBuffer"),
    )
    outputEditorKeyEventsHandler = outputEditorFeatures.keyEventsHandler
    outputEditorDecorationApplier = outputEditorFeatures.decorationApplier
    installOutputPsiFileSync(outputModel)

    // Not a buffer editor feature: the alternate model can get content before its editor exists.
    if (startupTracker != null) {
      outputModel.addListener(coroutineScope.asDisposable(), startupTracker)
      alternateBufferOutputModel.addListener(coroutineScope.asDisposable(), startupTracker)
    }
    if (startupTracker != null) {
      coroutineScope.launch(CoroutineName("Terminal startup prompt tracking")) {
        shellIntegrationDeferred.await().outputStatus.first { it == TerminalOutputStatus.TypingCommand }
        startupTracker.promptReady()
      }
    }

    outputEditor.putUserData(TerminalSessionModel.KEY, sessionModel)

    mutableOutputModels = TerminalOutputModelsSetImpl(outputModel, alternateBufferOutputModel)
    outputModels = mutableOutputModels

    textSelectionModel = TerminalTextSelectionModelImpl(
      outputModels,
      outputEditor,
      alternateBufferEditorDeferred,
      coroutineScope.childScope("TerminalTextSelectionModel")
    )

    terminalSearchController = TerminalSearchController(project)

    controller = TerminalSessionController(
      sessionModel,
      outputModelController,
      alternateBufferModelController,
      startupOptionsDeferred,
      settings,
      coroutineScope.childScope("TerminalSessionController")
    )
    val shellIntegrationEventsHandler = TerminalShellIntegrationEventsHandler(
      outputModelController,
      sessionModel,
      shellIntegrationDeferred,
      sessionDeferred,
      startupOptionsDeferred,
      coroutineScope.childScope("TerminalShellIntegrationEventsHandler"),
    )
    controller.addEventsHandler(shellIntegrationEventsHandler)
    controller.addTerminationCallback(coroutineScope.asDisposable()) {
      mutableSessionState.value = TerminalViewSessionState.Terminated
      // Hide the cursor on process termination
      val currentState = sessionModel.terminalState.value
      sessionModel.updateTerminalState(currentState.copy(isCursorVisible = false))
    }

    terminalPanel = TerminalPanel(initialContent = outputEditor)
    tabLocationTracker = TerminalTabLocationTracker(terminalPanel, coroutineScope.asDisposable())

    listenSearchController()
    listenPanelSizeChanges()
    listenAlternateBufferSwitch()
    listenApplicationTitleChanges()

    coroutineScope.launch(Dispatchers.Default) {
      refreshVfsOnFocusChange(
        component = terminalPanel,
        coroutineScope.childScope("Terminal VFS refresh on focus change"),
      )
    }
    // No command can finish before the session starts, so do not install this in the constructor event.
    coroutineScope.launch(Dispatchers.Default) {
      sessionDeferred.await()
      refreshVfsOnCommandFinish(
        terminalView = this@TerminalViewImpl,
        coroutineScope.childScope("Terminal VFS refresh on command finish")
      )
    }

    shellIntegrationFeaturesInitJob = coroutineScope.launch(
      Dispatchers.EDT +
      ModalityState.any().asContextElement() +
      CoroutineName("Shell integration features init")
    ) {
      val shellIntegration = shellIntegrationDeferred.await()
      val commandCompletionStatistics = TerminalCommandCompletionStatistics.install(
        project = project,
        shellIntegration = shellIntegration,
        outputModel = outputModel,
        isCursorVisible = { sessionModel.terminalState.value.isCursorVisible },
        registerKeyEventsListener = this@TerminalViewImpl::addKeyEventsListener,
        coroutineScope = coroutineScope.childScope("TerminalCommandCompletionStatistics"),
        tabLocationProvider = tabLocationTracker::currentLocation,
      )

      outputEditor.putUserData(TerminalBlocksModel.KEY, shellIntegration.blocksModel)
      outputEditor.putUserData(TerminalCommandCompletionStatistics.KEY, commandCompletionStatistics)

      TerminalBlocksDecorator(
        outputEditor,
        outputModel,
        shellIntegration.blocksModel,
        scrollingModel,
        coroutineScope.childScope("TerminalBlocksDecorator")
      )

      installPromptClickHandling(
        outputEditor,
        outputModel,
        shellIntegration,
        terminalInput,
        coroutineScope.asDisposable()
      )

      val typingTracker = installTypingTracker(
        project = project,
        terminalView = this@TerminalViewImpl,
        model = outputModel,
        shellIntegration = shellIntegration,
        coroutineScope = coroutineScope.childScope("TerminalTypingTracker")
      )
      installTypingLatencyTracker(
        terminalView = this@TerminalViewImpl,
        editor = outputEditor,
        typingTracker = typingTracker,
        coroutineScope = coroutineScope.childScope("TerminalTypingLatencyTracker"),
      )

      if (TerminalAiInlineCompletion.isEnabled()) {
        configureInlineCompletion(outputModel, shellIntegration, typingTracker)
      }

      val startupOptions = startupOptionsDeferred.await()
      val eelDescriptor = sessionDeferred.await().eelDescriptor
      configureCommandCompletion(
        terminalView = this@TerminalViewImpl,
        outputEditor,
        sessionModel,
        shellIntegration,
        startupOptions.envVariables,
        eelDescriptor,
        coroutineScope.childScope("TerminalCommandCompletion")
      )
    }

    addKeyEventsListener(coroutineScope.asDisposable(), TerminalShortcutsPressStatistics(project, this))
    installDropHandler()
  }

  fun connectToSession(session: TerminalSession) {
    sessionDeferred.complete(session)
    controller.handleEvents(session)
    mutableSessionState.value = TerminalViewSessionState.Running
    ActivityTracker.getInstance().inc()  // Make actions notice that session is initialized
  }

  override suspend fun hasChildProcesses(): Boolean {
    val session = sessionDeferred.getNow() ?: return false
    return withContext(Dispatchers.Default) {
      session.hasRunningCommands()
    }
  }

  override fun getCurrentDirectory(): String? {
    return sessionModel.terminalState.value.currentDirectory
  }

  override fun sendText(text: String) {
    createSendTextBuilder().send(text)
  }

  override fun createSendTextBuilder(): TerminalSendTextBuilder {
    return TerminalSendTextBuilderImpl(this::doSendText)
  }

  override fun addKeyEventsListener(parentDisposable: Disposable, listener: TerminalKeyEventsListener) {
    keyEventsListeners.add(listener)
    Disposer.register(parentDisposable) {
      keyEventsListeners.remove(listener)
    }
  }

  private fun doSendText(options: TerminalSendTextOptions): Boolean {
    return terminalInput.sendText(options)
  }

  override fun setTopComponent(component: JComponent, disposable: Disposable) {
    val resizeListener = object : ComponentAdapter() {
      override fun componentResized(e: ComponentEvent) {
        // Update scroll position on top component size change
        // to always keep the cursor visible
        scrollingModel.scrollToCursor(force = false)
      }
    }
    component.addComponentListener(resizeListener)
    terminalPanel.setTopComponent(component)

    Disposer.register(disposable) {
      component.removeComponentListener(resizeListener)
      terminalPanel.removeTopComponent(component)
    }
  }

  private fun listenSearchController() {
    terminalSearchController.addListener(object : TerminalSearchControllerListener {
      override fun searchSessionStarted(session: TerminalSearchSession) {
        terminalPanel.installSearchComponent(session.wrapper)
      }

      override fun searchSessionFinished(session: TerminalSearchSession) {
        terminalPanel.removeSearchComponent(session.wrapper)
      }
    })
  }

  private fun listenPanelSizeChanges() {
    // Top components shrink the editor without resizing the whole panel, so listen to the editor's container.
    terminalPanel.layeredPane.addComponentListener(object : ComponentAdapter() {
      override fun componentResized(e: ComponentEvent) {
        sendResizeEvent()
      }
    })
    // Moving terminal between different displays changes the cell size in device pixels.
    terminalPanel.layeredPane.addPropertyChangeListener("graphicsConfiguration") {
      // Container.remove sets the graphicsConfiguration of the removed component to null, skip it.
      if (it.newValue != null) {
        sendResizeEvent()
      }
    }
  }

  private fun sendResizeEvent() {
    val geometry = gridGeometry ?: return
    // A window drag changes the size in pixels many times before the grid changes.
    if (geometry == lastSentGeometry) return
    controller.applyPendingUpdates()
    if (terminalInput.sendResize(geometry)) {
      lastSentGeometry = geometry
    }
  }

  private fun listenAlternateBufferSwitch() {
    coroutineScope.launch(Dispatchers.EDT + ModalityState.any().asContextElement() + CoroutineName("Alternate buffer switch listener")) {
      sessionModel.terminalState.collect { state ->
        if (state.isAlternateScreenBuffer != isAlternateScreenBuffer) {
          isAlternateScreenBuffer = state.isAlternateScreenBuffer

          // Check the whole terminal panel to not miss the case of focus in a search bar.
          // And check both editors because buffer change requests can arrive in a row, before the previous focus change is processed.
          val terminalWasFocused = terminalPanel.isFocusAncestor()
                                   || outputEditor.component.isFocusAncestor()
                                   || mutableAlternateBufferEditorDeferred.getNow()?.component?.isFocusAncestor() == true
          val editor = if (state.isAlternateScreenBuffer) getOrCreateAlternateBufferEditor() else outputEditor
          terminalPanel.setTerminalContent(editor)
          terminalSearchController.finishSearchSession()
          mutableOutputModels.setActiveModel(state.isAlternateScreenBuffer)

          if (terminalWasFocused) {
            IdeFocusManager.getInstance(project).requestFocus(terminalPanel.preferredFocusableComponent, true)
          }
        }
      }
    }
  }

  private fun listenApplicationTitleChanges() {
    coroutineScope.launch {
      sessionModel.terminalState.collect { state ->
        title.change {
          @Suppress("HardCodedStringLiteral")
          applicationTitle = state.windowTitle
        }
      }
    }
  }

  private fun createOutputModelController(
    project: Project,
    outputModel: MutableTerminalOutputModel,
    shellIntegrationDeferred: Deferred<TerminalShellIntegration>,
    coroutineScope: CoroutineScope,
    isAlternateBuffer: Boolean = false,
  ): TerminalOutputModelController {
    return if (RegistryManager.getInstance().get("terminal.type.ahead.v3").asBoolean()) {
      TerminalTypeAheadOutputModelControllerV3(
        project,
        outputModel,
        coroutineScope,
        handler = if (isAlternateBuffer) {
          AlternateBufferTypeAheadHandler { gridSize?.columns ?: 0 }
        }
        else {
          PrimaryBufferTypeAheadHandler()
        },
      )
    }
    else if (isAlternateBuffer || IdeProductMode.isMonolith) {
      TerminalOutputModelControllerImpl(project, outputModel)
    }
    else {
      TerminalTypeAheadOutputModelControllerV2(project, outputModel, shellIntegrationDeferred, coroutineScope)
    }
  }

  /** Returns null if the state is already switched to the alternate buffer, but its editor is not created yet. */
  private fun getCurEditor(): EditorEx? {
    return if (sessionModel.terminalState.value.isAlternateScreenBuffer) mutableAlternateBufferEditorDeferred.getNow() else outputEditor
  }

  private fun getOrCreateAlternateBufferEditor(): EditorImpl {
    mutableAlternateBufferEditorDeferred.getNow()?.let { return it }

    val editor = TerminalEditorFactory.createAlternateBufferEditor(
      project = project,
      settings = settings,
      document = alternateBufferOutputModel.document,
      coroutineScope = coroutineScope.childScope("TerminalAlternateBufferEditor")
    )
    installBufferEditorFeatures(
      editor = editor,
      model = alternateBufferOutputModel,
      scrollingModel = null,
      typeAhead = alternateBufferModelController as? TerminalTypeAhead,
      coroutineScope = coroutineScope.childScope("TerminalAlternateBuffer"),
    )
    mutableAlternateBufferEditorDeferred.complete(editor)
    return editor
  }

  /**
   * Installs the features of one buffer editor: key and mouse handling, decorations, the cursor, IME, fonts, and hyperlinks.
   * Add a new per-editor feature here, so that the output editor and the alternate buffer editor both get it.
   */
  private fun installBufferEditorFeatures(
    editor: EditorImpl,
    model: MutableTerminalOutputModel,
    scrollingModel: TerminalOutputScrollingModel?,
    typeAhead: TerminalTypeAhead?,
    coroutineScope: CoroutineScope,
  ): BufferEditorFeatures {
    val parentDisposable = coroutineScope.asDisposable()

    editor.putUserData(TerminalView.KEY, this@TerminalViewImpl)
    editor.putUserData(TerminalOutputModel.KEY, model)
    editor.putUserData(TerminalTypeAhead.KEY, typeAhead)

    val keyEventsHandler = TerminalKeyEventsHandlerImpl(
      editor,
      terminalInput,
      scrollingModel,
      model,
      typeAhead,
      keyEventsListeners = keyEventsListeners,
      sessionDeferred = sessionDeferred,
      coroutineScope = coroutineScope.childScope("TerminalKeyEvents"),
    )
    val mouseEventsHandler = TerminalMouseEventsHandlerImpl(editor, terminalInput, sessionDeferred, sessionModel)

    // Should be created before the mouse reporting is configured in "setupMouseEventsHandling".
    // To make mouse events first handled by hyperlinks logic and only then reported to the process.
    val decorationApplier = createEditorTextDecorationApplier(editor, coroutineScope) {
      consumeOnlyOnCtrlClick = true
    }

    model.addListener(parentDisposable, object : TerminalOutputModelListener {
      override fun afterContentChanged(event: TerminalContentChangeEvent) {
        // Repaint the whole screen to update all changed highlightings.
        repaintEditorScreen(editor)
      }
    })

    editor.highlighter = TerminalTextHighlighter { model.getHighlightings() }

    val cursorPainter = TerminalCursorPainter.install(editor, model, sessionModel, coroutineScope.childScope("TerminalCursorPainter"))
    if (startupTracker != null) {
      cursorPainter.addListener(parentDisposable, startupTracker)
    }

    setupKeyEventsHandling(editor, settings, keyEventsHandler, parentDisposable)
    setupMouseEventsHandling(editor, mouseEventsHandler, parentDisposable)

    TerminalOutputEditorInputMethodSupport(
      editor,
      coroutineScope = coroutineScope.childScope("TerminalInputMethodSupport"),
      getCaretPosition = {
        val offset = model.cursorOffset.toRelative(model)
        editor.offsetToLogicalPosition(offset)
      },
      cursorOffsetFlow = model.cursorOffsetFlow.map { it.toRelative(model) },
      sendInputString = { text -> terminalInput.sendString(text) },
    )

    TerminalEditorFactory.listenEditorFontChanges(editor, settings, parentDisposable) {
      editor.resizeIfShowing()
    }

    // The filter-based and OSC8 hyperlinks of an editor must share a single decoration applier,
    // because its click/hover handling operates on editor-global markup.
    installOsc8HyperlinksProcessing(
      project = project,
      outputModel = model,
      editor = editor,
      applier = decorationApplier,
      coroutineScope = coroutineScope.childScope("TerminalOsc8Hyperlinks"),
    )
    coroutineScope.launch {
      val eelDescriptor = sessionDeferred.await().eelDescriptor
      val hyperlinksFacade = installHyperlinksProcessing(
        project = project,
        outputModel = model,
        decorationApplier = decorationApplier,
        sessionModel = sessionModel,
        eelDescriptor = eelDescriptor,
        coroutineScope = coroutineScope.childScope("TerminalHyperlinks"),
      )
      editor.putUserData(FrontendTerminalHyperlinkFacade.KEY, hyperlinksFacade)
    }

    return BufferEditorFeatures(keyEventsHandler, decorationApplier)
  }

  private fun installOutputPsiFileSync(model: MutableTerminalOutputModel) {
    // Resolve and cache the PSI file here, not inside the listener below: getPsiFile may require a read lock,
    // which can be acquired at this point but not in afterContentChanged — that listener runs on the
    // strict UI output dispatcher (see TerminalSessionController), where taking a lock is prohibited.
    val psiFile = WriteIntentReadAction.compute {
      PsiDocumentManager.getInstance(project).getPsiFile(model.document) as? TerminalOutputPsiFile
    } ?: return
    model.addListener(coroutineScope.asDisposable(), object : TerminalOutputModelListener {
      override fun afterContentChanged(event: TerminalContentChangeEvent) {
        psiFile.charsSequence = model.document.immutableCharSequence
      }
    })
  }

  private fun repaintEditorScreen(editor: EditorEx) {
    val document = editor.document
    if (document.textLength == 0 || document.lineCount == 0) return

    val visibleArea = editor.scrollingModel.visibleArea
    val screenTopLine = editor.xyToLogicalPosition(visibleArea.location).line.coerceAtMost(document.lineCount - 1)
    val screenBottomPoint = Point(visibleArea.x + visibleArea.width, visibleArea.y + visibleArea.height)
    val screenBottomLine = editor.xyToLogicalPosition(screenBottomPoint).line.coerceAtMost(document.lineCount - 1)
    val screenStartOffset = editor.document.getLineStartOffset(screenTopLine)
    val screenEndOffset = editor.document.getLineEndOffset(screenBottomLine)
    editor.repaint(screenStartOffset, screenEndOffset)
  }

  private fun EditorImpl.resizeIfShowing() {
    if (component.isShowing) { // to avoid sending the resize event twice, for the regular and alternate buffer editors
      sendResizeEvent()
    }
  }

  private fun configureCommandCompletion(
    terminalView: TerminalView,
    editor: EditorEx,
    sessionModel: TerminalSessionModel,
    shellIntegration: TerminalShellIntegration,
    envVariables: Map<String, String>,
    eelDescriptor: EelDescriptor,
    coroutineScope: CoroutineScope,
  ) {
    val services = TerminalCommandCompletionServices(
      commandSpecsManager = ShellCommandSpecsManagerImpl.getInstance(),
      runtimeContextProvider = ShellRuntimeContextProviderReworkedImpl(project, sessionModel, envVariables, eelDescriptor),
      dataGeneratorsExecutor = ShellDataGeneratorsExecutorReworkedImpl(
        shellIntegration,
        coroutineScope.childScope("ShellDataGeneratorsExecutorReworkedImpl")
      ),
      eelDescriptor = eelDescriptor,
    )
    editor.putUserData(TerminalCommandCompletionServices.KEY, services)

    TerminalCommandCompletionTypingListener.install(
      terminalView,
      editor,
      coroutineScope.childScope("TerminalCommandCompletionTypingListener")
    )
  }

  private fun configureInlineCompletion(
    outputModel: MutableTerminalOutputModel,
    shellIntegration: TerminalShellIntegration,
    typingTracker: TerminalTypingTracker,
  ) {
    val inlineCompletionScope = coroutineScope.childScope("TerminalInlineCompletion")
    val inlineCompletionController = TerminalInlineCompletionController(
      editor = outputEditor,
      model = outputModel,
      shellIntegration = shellIntegration,
      typingTracker = typingTracker,
      coroutineScope = inlineCompletionScope
    )
    inlineCompletionController.install()
  }

  private fun installDropHandler() {
    // Drag-and-drop and docking rely on the tool window decorator (real UI), which is absent in a headless environment.
    // Skip them there so the tool window can still be initialized in tests.
    if (ApplicationManager.getApplication().isHeadlessEnvironment) return

    DnDSupport.createBuilder(component)
      .setDropHandler(
        TerminalViewDropHandler(
          project = project,
          terminalView = this,
          scrollingModel = scrollingModel,
        )
      )
      .setDisposableParent(coroutineScope.asDisposable())
      .enableAsNativeTarget()
      .disableAsSource()
      .install()
  }

  override fun toString(): String {
    val commandText = startupOptionsDeferred.getNow()?.let { "${it.shellCommand}" }
    return "TerminalViewImpl(state=${sessionState.value}, command=$commandText, cwd=${workingDirectoryFlow.value})"
  }

  private inner class TerminalPanel(initialContent: Editor) : BorderLayoutPanel(), UiDataProvider, TerminalPanelMarker {
    val layeredPane = TerminalLayeredPane(initialContent)
    private var curEditor: Editor = initialContent
    private var topComponentsPanel: JPanel? = null

    val preferredFocusableComponent: JComponent
      get() = layeredPane.preferredFocusableComponent

    private val delegatingFocusListener = object : FocusListener {
      override fun focusGained(e: FocusEvent) {
        focusListeners.forEach { it.focusGained(e) }
      }

      override fun focusLost(e: FocusEvent) {
        focusListeners.forEach { it.focusLost(e) }
      }
    }

    init {
      addToCenter(layeredPane)
      updateFocusListeners(initialContent, initialContent)
    }

    @Suppress("unused")
    @ApiStatus.Internal
    @VisibleForTesting
    fun getActiveOutputModel(): TerminalOutputModel {
      return outputModels.active.value
    }

    override fun uiDataSnapshot(sink: DataSink) {
      sink[TerminalView.DATA_KEY] = this@TerminalViewImpl
      sink[TerminalPlatformDataKeys.EDITOR_KEY] = curEditor
      sink[TerminalInput.DATA_KEY] = terminalInput
      sink[TerminalOutputModel.DATA_KEY] = outputModels.active.value
      sink[TerminalSearchController.KEY] = terminalSearchController
      sink.setNull(PlatformDataKeys.COPY_PROVIDER)

      // Add selection text to the data context, so features like Search Everywhere and Find in Files
      // can use it as an initial query.
      val selection = textSelectionModel.selection
      if (selection != null) {
        val selectionText = outputModels.active.value.getText(selection.startOffset, selection.endOffset).toString()
        sink[PlatformDataKeys.PREDEFINED_TEXT] = selectionText
      }

      // Hyperlinks data
      val hyperlinksFacade = curEditor.getUserData(FrontendTerminalHyperlinkFacade.KEY)
      sink[TerminalHyperlinkDataKeys.SESSION_ID] = hyperlinksFacade?.sessionId
      sink[TerminalHyperlinkDataKeys.HYPERLINK_ID] = hyperlinksFacade?.getHoveredHyperlinkId()
    }

    fun setTerminalContent(editor: Editor) {
      layeredPane.setTerminalContent(editor)
      updateFocusListeners(curEditor, editor)
      curEditor = editor
    }

    fun installSearchComponent(component: JComponent) {
      layeredPane.installSearchComponent(component)
    }

    fun removeSearchComponent(component: JComponent) {
      layeredPane.removeSearchComponent(component)
    }

    fun setTopComponent(component: JComponent) {
      val panel = topComponentsPanel ?: JPanel(ListLayout.vertical(0)).also {
        topComponentsPanel = it
        addToTop(it)
      }
      panel.add(component)
      revalidate()
      repaint()
    }

    fun removeTopComponent(component: JComponent) {
      val panel = topComponentsPanel ?: return
      panel.remove(component)
      if (panel.componentCount == 0) {
        remove(panel)
        topComponentsPanel = null
      }
      revalidate()
      repaint()
    }

    private fun updateFocusListeners(prevEditor: Editor, newEditor: Editor) {
      prevEditor.contentComponent.removeFocusListener(delegatingFocusListener)
      newEditor.contentComponent.addFocusListener(delegatingFocusListener)
    }
  }

  private class TerminalLayeredPane(initialContent: Editor) : JBLayeredPane() {
    private var curEditor: Editor = initialContent

    val preferredFocusableComponent: JComponent
      get() = curEditor.contentComponent

    init {
      setTerminalContent(initialContent)
    }

    fun setTerminalContent(editor: Editor) {
      val prevEditor = curEditor
      @Suppress("SENSELESS_COMPARISON") // called from init when curEditor == null
      if (prevEditor != null) {
        remove(curEditor.component)
      }
      curEditor = editor
      addToLayer(editor.component, DEFAULT_LAYER)

      revalidate()
      repaint()
    }

    fun installSearchComponent(component: JComponent) {
      addToLayer(component, POPUP_LAYER)
      revalidate()
      repaint()
    }

    fun removeSearchComponent(component: JComponent) {
      remove(component)
      revalidate()
      repaint()
    }

    override fun getPreferredSize(): Dimension {
      return if (curEditor.document.textLength == 0) Dimension() else (curEditor as EditorImpl).preferredSize
    }

    override fun doLayout() {
      for (component in components) {
        when (component) {
          curEditor.component -> layoutEditor(component)
          else -> layoutSearchComponent(component)
        }
      }
    }

    private fun layoutEditor(component: Component) {
      component.setBounds(0, 0, width, height)
    }

    private fun layoutSearchComponent(component: Component) {
      val prefSize = component.preferredSize
      val maxSize = component.maximumSize
      val compWidth = minOf(width, prefSize.width, maxSize.width)
      val compHeight = min(prefSize.height, maxSize.height)
      component.setBounds(width - compWidth, 0, compWidth, compHeight)
    }
  }

  /** The parts of [installBufferEditorFeatures] that the view uses later. */
  private class BufferEditorFeatures(
    val keyEventsHandler: TerminalKeyEventsHandlerImpl,
    val decorationApplier: EditorTextDecorationApplier,
  )
}

internal fun TerminalOffset.toRelative(model: TerminalOutputModel): Int = (this - model.startOffset).toInt()

@get:ApiStatus.Internal
val TerminalOutputModel.cursorOffsetFlow: Flow<TerminalOffset>
  get() = callbackFlow {
    addListener(asDisposable(), object : TerminalOutputModelListener {
      override fun cursorOffsetChanged(event: TerminalCursorOffsetChangeEvent) {
        trySendBlocking(event.newOffset)
      }
    })
    awaitClose()
  }
