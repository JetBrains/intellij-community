// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.codeVision

import com.intellij.codeInsight.codeVision.settings.CodeVisionGroupDefaultSettingModel
import com.intellij.codeInsight.codeVision.settings.CodeVisionSettings
import com.intellij.codeInsight.codeVision.settings.CodeVisionSettingsLiveModel
import com.intellij.codeInsight.codeVision.ui.CodeVisionView
import com.intellij.codeInsight.codeVision.ui.model.PlaceholderCodeVisionEntry
import com.intellij.codeInsight.codeVision.ui.model.RichTextCodeVisionEntry
import com.intellij.codeInsight.codeVision.ui.model.richText.RichText
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.hints.CodeVisionInlayHintSettingsKey
import com.intellij.codeInsight.hints.InlayGroup
import com.intellij.codeInsight.hints.InlayHintSettingsOverrider
import com.intellij.codeInsight.hints.codeVision.CodeVisionProjectSettings
import com.intellij.codeInsight.hints.codeVision.ModificationStampUtil
import com.intellij.codeInsight.hints.settings.language.isInlaySettingsEditor
import com.intellij.codeInsight.hints.settings.showInlaySettings
import com.intellij.codeInsight.multiverse.EditorContextManager
import com.intellij.codeInsight.multiverse.isSharedSourceSupportEnabled
import com.intellij.codeWithMe.ClientId
import com.intellij.concurrency.JobLauncher
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.PowerSaveMode
import com.intellij.ide.plugins.DynamicPluginListener
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.lang.Language
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.invokeLater
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.extensions.ExtensionPointListener
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.impl.BaseRemoteFileEditor
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.rd.createLifetime
import com.intellij.openapi.rd.createNestedDisposable
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.testFramework.TestModeFlags
import com.intellij.ui.SimpleTextAttributes
import com.intellij.util.application
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.update.DebouncedUpdates
import com.jetbrains.rd.util.lifetime.Lifetime
import com.jetbrains.rd.util.lifetime.SequentialLifetimes
import com.jetbrains.rd.util.reactive.Signal
import com.jetbrains.rd.util.reactive.whenTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.CompletableFuture
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

@ApiStatus.NonExtendable
open class CodeVisionHost(val project: Project, protected val coroutineScope: CoroutineScope) {
  companion object {
    private val logger = logger<CodeVisionHost>()
    const val defaultVisibleLenses: Int = 5
    const val settingsLensProviderId: String = "!Settings"

    /**
     * Flag which is enabled when executed test in [com.intellij.java.codeInsight.codeVision.CodeVisionTestCase].
     * Code vision can access different files during its work (and it is expected, e.g. references). So it is better to disable
     * particular implementations of code vision to make sure that other tests' performance is not hurt.
     */
    val isCodeVisionTestKey: Key<Boolean> = Key.create("code.vision.test")
    private val editorTrackingStart: Key<TimeSource.Monotonic.ValueTimeMark> = Key.create("editor.tracking.start")

    /**
     * Returns true iff we are in test in [com.intellij.java.codeInsight.codeVision.CodeVisionTestCase].
     */
    @JvmStatic
    fun isCodeLensTest(): Boolean {
      return TestModeFlags.`is`(isCodeVisionTestKey)
    }

    internal fun isCodeVisionApplicableToEditor(editor: Editor): Boolean {
      return editor.editorKind == EditorKind.MAIN_EDITOR || editor.editorKind == EditorKind.UNTYPED
    }
  }

  val codeVisionLifetime: Lifetime = project.createLifetime()

  @ApiStatus.Internal
  val lifeSettingModel: CodeVisionSettingsLiveModel = CodeVisionSettingsLiveModel(codeVisionLifetime)

  /**
   * Pass empty list to update ALL providers in editor
   */
  data class LensInvalidateSignal(val editor: Editor?, val providerIds: Collection<String> = emptyList())

  val invalidateProviderSignal: Signal<LensInvalidateSignal> = Signal()

  /** The providers that apply to the project, see [CodeVisionProviderFactory.createApplicableProviders]. */
  var providers: List<CodeVisionProvider<*>> = CodeVisionProviderFactory.createApplicableProviders(project)
    private set

  /** The ids of the providers that left [providers]. An editor removes their lenses at its next update. */
  @Volatile
  private var removedProviderIds: Set<String> = emptySet()

  private val defaultSortedProvidersList = mutableListOf<String>()

  @RequiresEdt
  internal fun initializeIfNeeded() {
    if (_isInitialised) return
    initialize()
    _isInitialised = true
  }

  @RequiresEdt
  protected open fun initialize() {
    lifeSettingModel.isRegistryEnabled.whenTrue(codeVisionLifetime) { enableCodeVisionLifetime ->
      runReadActionBlocking {
        if (project.isDisposed) return@runReadActionBlocking

        subscribeEditorCreated(enableCodeVisionLifetime)
        subscribeAnchorLimitChanged(enableCodeVisionLifetime)
        subscribeMetricsPositionChanged()
        subscribeDynamicPluginLoaded(enableCodeVisionLifetime)
        subscribeCVSettingsChanged(enableCodeVisionLifetime)
      }
    }
  }

  @get:RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  val isInitialised: Boolean get() = _isInitialised
  private var _isInitialised = false

  init {
    CodeVisionContextExtensionProvider.EP_NAME.addExtensionPointListener(
      coroutineScope,
      object : ExtensionPointListener<CodeVisionContextExtensionProvider> {
        override fun extensionAdded(
          extension: CodeVisionContextExtensionProvider,
          pluginDescriptor: PluginDescriptor,
        ) {
          EditorFactory.getInstance().editorList.asSequence()
            .mapNotNull { it.getUserData(editorLensContextKey) }
            .forEach { lensContext ->
              val contextExtension = extension.createCodeVisionContext(project, lensContext) ?: return@forEach
              lensContext.registerExtension(contextExtension)
            }
        }
      }
    )
  }

  open fun handleLensClick(editor: Editor, range: TextRange, entry: CodeVisionEntry) {
    //todo intellij statistic
    logger.trace { "Handling click for entry with id: ${entry.providerId}" }
    if (entry.providerId == settingsLensProviderId) {
      openCodeVisionSettings()
      return
    }
    firstProviderWithId(entry.providerId)?.handleClick(editor, range, entry)
  }

  open fun handleLensExtraAction(editor: Editor, range: TextRange, entry: CodeVisionEntry, actionId: String) {
    if (actionId == settingsLensProviderId) {
      val provider = getProviderById(entry.providerId)
      openCodeVisionSettings(provider)
      return
    }
    firstProviderWithId(entry.providerId)?.handleExtraAction(editor, range, entry, actionId)
  }

  fun getAnchorForEntry(entry: CodeVisionEntry): CodeVisionAnchorKind {
    val provider = getProviderById(entry.providerId) ?: return lifeSettingModel.defaultPosition.value
    return getAnchorForProvider(provider)
  }

   fun getProviderById(id: String): CodeVisionProvider<*>? {
    return providers.firstOrNull { it.id == id }
  }

  suspend fun collectPlaceholders(editor: Editor, psiFile: PsiFile?): List<Pair<TextRange, CodeVisionEntry>> {
    return withTimeoutOrNull(100.milliseconds) {
      readAction {
        collectPlaceholdersInner(editor, psiFile)
      }
    } ?: emptyList()
  }

  fun invalidateProvider(signal: LensInvalidateSignal) {
    invalidateProviderSignal.fire(signal)
  }

  fun CodeVisionAnchorKind?.nullIfDefault(): CodeVisionAnchorKind? = if (this === CodeVisionAnchorKind.Default) null else this

  fun getPriorityForEntry(entry: CodeVisionEntry): Int {
    return getPriorityForId(entry.providerId)
  }

  /**
   * In particular tests, consider using
   * `CodeVisionTestCase.waitForCodeVisionSync`
   */
  @TestOnly
  fun calculateCodeVisionSync(editor: Editor, testRootDisposable: Disposable): CompletableFuture<Unit> {
    val future = CompletableFuture<Unit>()
    calculateFrontendLenses(testRootDisposable.createLifetime(), editor) { lenses, _ ->
      runReadActionBlocking {
        editor.lensContext?.setResults(lenses)
        future.complete(Unit)
      }
    }
    return future
  }

  protected open fun subscribeForDocumentChanges(editor: Editor, editorLifetime: Lifetime, onDocumentChanged: () -> Unit) {
    if (IdeProductMode.isFrontend) return

    editor.document.addDocumentListener(object : DocumentListener {
      override fun documentChanged(event: DocumentEvent) {
        onDocumentChanged()
      }
    }, editorLifetime.createNestedDisposable())
  }

  protected open fun openCodeVisionSettings(provider: CodeVisionProvider<*>? = null) {
    val groupId = provider?.groupId
    showInlaySettings(project, Language.ANY) {
      if (groupId == null) return@showInlaySettings it.group == InlayGroup.CODE_VISION_GROUP_NEW

      return@showInlaySettings it.group == InlayGroup.CODE_VISION_GROUP_NEW && it.id == groupId
    }
  }

  @ApiStatus.Internal
  @RequiresEdt
  fun recollectAndRearrangeProviders() {
    val oldIds = providers.mapTo(HashSet()) { it.id }
    providers = CodeVisionProviderFactory.createApplicableProviders(project)
    val newIds = providers.mapTo(HashSet()) { it.id }
    removedProviderIds = (removedProviderIds + oldIds) - newIds
    rearrangeProviders()
  }

  protected fun rearrangeProviders() {
    val allProviders = providers.map { it.id to it }
    defaultSortedProvidersList.clear()
    defaultSortedProvidersList.addAll(allProviders.getTopSortedIdList())
  }

  private fun subscribeForContextChanged(editor: Editor, editorLifetime: Lifetime, onContextChanged: () -> Unit) {
    val project = editor.project ?: return
    if (!isSharedSourceSupportEnabled(project)) return
    project.messageBus.connect(editorLifetime.createNestedDisposable()).subscribe(EditorContextManager.topic, object : EditorContextManager.ChangeEventListener {
      override fun editorContextsChanged(event: EditorContextManager.ChangeEvent) {
        if (editor == event.editor) {
          application.invokeLater {
            editorLifetime.executeIfAlive {
              onContextChanged()
            }
          }
        }
      }
    })
  }

  private fun subscribeEditorCreated(enableCodeVisionLifetime: Lifetime) {
    val liveEditorList = ProjectEditorLiveList(enableCodeVisionLifetime, project)
    liveEditorList.editorList.view(enableCodeVisionLifetime) { editorLifetime, editor ->
      if (isCodeVisionApplicableToEditor(editor)) {
        onEditorCreated(editorLifetime, editor)
      }
    }
  }

  private fun subscribeAnchorLimitChanged(enableCodeVisionLifetime: Lifetime) {
    val viewService = project.service<CodeVisionView>()
    viewService.setPerAnchorLimits(
      CodeVisionAnchorKind.entries.associateWith { (lifeSettingModel.getAnchorLimit(it) ?: defaultVisibleLenses) })

    invalidateProviderSignal.advise(enableCodeVisionLifetime) { invalidateSignal ->
      if (invalidateSignal.editor == null && invalidateSignal.providerIds.isEmpty())
        viewService.setPerAnchorLimits(
          CodeVisionAnchorKind.entries.associateWith { (lifeSettingModel.getAnchorLimit(it) ?: defaultVisibleLenses) })
    }
  }

  private fun subscribeMetricsPositionChanged() {
    lifeSettingModel.visibleMetricsAboveDeclarationCount.advise(codeVisionLifetime) {
      invalidateProvider(LensInvalidateSignal(null, emptyList()))
    }

    lifeSettingModel.visibleMetricsNextToDeclarationCount.advise(codeVisionLifetime) {
      invalidateProvider(LensInvalidateSignal(null, emptyList()))
    }
  }

  /**
   * We also rely on the [com.intellij.codeInsight.hints.InlayHintsTechnologyFilterListener]
   */
  private fun subscribeDynamicPluginLoaded(enableCodeVisionLifetime: Lifetime) {
    recollectAndRearrangeProviders()
    project.messageBus.connect(enableCodeVisionLifetime.createNestedDisposable())
      .subscribe(DynamicPluginListener.TOPIC,
                 object : DynamicPluginListener {
                   override fun pluginsLoaded() {
                     recollectAndRearrangeProviders()
                   }

                   override fun pluginUnloaded(pluginDescriptor: IdeaPluginDescriptor, isUpdate: Boolean) {
                     recollectAndRearrangeProviders()
                   }
                 })
  }

  private fun subscribeCVSettingsChanged(enableCodeVisionLifetime: Lifetime) {
    project.messageBus.connect(enableCodeVisionLifetime.createNestedDisposable())
      .subscribe(CodeVisionSettings.CODE_LENS_SETTINGS_CHANGED, object : CodeVisionSettings.CodeVisionSettingsListener {
        override fun groupPositionChanged(id: String, position: CodeVisionAnchorKind) {

        }

        override fun providerAvailabilityChanged(id: String, isEnabled: Boolean) {
          PsiManager.getInstance(project).dropPsiCaches()
          for (editor in EditorFactory.getInstance().allEditors) {
            ModificationStampUtil.clearModificationStamp(editor)
          }
          DaemonCodeAnalyzer.getInstance(project).restart("CodeVisionHost.providerAvailabilityChanged $id")
          invalidateProvider(LensInvalidateSignal(null))
        }
      })
  }

  private fun collectPlaceholdersInner(editor: Editor, psiFile: PsiFile?): List<Pair<TextRange, CodeVisionEntry>> {
    if (!lifeSettingModel.isEnabledWithRegistry.value) return emptyList()
    val project = editor.project ?: return emptyList()
    if (psiFile != null && psiFile.virtualFile != null) {
      if (ProjectFileIndex.getInstance(project).isInLibrarySource(psiFile.virtualFile)) return emptyList()
    }
    val bypassBasedCollectors = ArrayList<Pair<BypassBasedPlaceholderCollector, CodeVisionProvider<*>>>()
    val placeholders = ArrayList<Pair<TextRange, CodeVisionEntry>>()
    val settings = CodeVisionSettings.getInstance()
    for (provider in providers) {
      if (!(InlayHintSettingsOverrider.isEnabledByOverriders(CodeVisionInlayHintSettingsKey(provider.groupId))
            ?: settings.isProviderEnabled(provider.groupId))) continue
      if (getAnchorForProvider(provider) != CodeVisionAnchorKind.Top) continue
      val placeholderCollector: CodeVisionPlaceholderCollector = provider.getPlaceholderCollector(editor, psiFile) ?: continue
      if (placeholderCollector is BypassBasedPlaceholderCollector) {
        bypassBasedCollectors.add(placeholderCollector to provider)
      }
      else if (placeholderCollector is GenericPlaceholderCollector) {
        for (placeholderRange in placeholderCollector.collectPlaceholders(editor)) {
          placeholders.add(placeholderRange to PlaceholderCodeVisionEntry(provider.id))
        }
      }
    }

    if (bypassBasedCollectors.isNotEmpty()) {
      val traverser = SyntaxTraverser.psiTraverser(psiFile)
      for (element in traverser) {
        for ((collector, provider) in bypassBasedCollectors) {
          for (placeholderRange in collector.collectPlaceholders(element, editor)) {
            placeholders.add(placeholderRange to PlaceholderCodeVisionEntry(provider.id))
          }
        }
      }
    }

    return placeholders
  }

  private fun getAnchorForProvider(provider: CodeVisionProvider<*>): CodeVisionAnchorKind {
    return lifeSettingModel.codeVisionGroupToPosition[provider.groupId].nullIfDefault()
           ?: CodeVisionProviderAnchorProvider.getDefaultAnchor(project, provider).nullIfDefault()
           ?: lifeSettingModel.defaultPosition.value
  }

  private fun getPriorityForId(id: String): Int {
    return defaultSortedProvidersList.indexOf(id)
  }

  private sealed interface UpdateLensesRequest {
    data object All : UpdateLensesRequest
    data class Specific(val providerIds: Collection<String>) : UpdateLensesRequest

    companion object {
      fun of(providerIds: Collection<String>): UpdateLensesRequest {
        return if (providerIds.isEmpty()) All else Specific(providerIds)
      }
    }
  }

  private fun onEditorCreated(editorLifetime: Lifetime, editor: Editor) {
    val context = editor.lensContext
    if (context == null || editor.document !is DocumentImpl) return

    val calculationLifetimes = SequentialLifetimes(editorLifetime)

    var recalculateWhenVisible = false

    var previousLenses: List<Pair<TextRange, CodeVisionEntry>> = context.zombies
    val editorOpenedMark = TimeSource.Monotonic.markNow()
    editor.putUserData(editorTrackingStart, editorOpenedMark)
    var calcRunning = false

    @RequiresEdt
    fun recalculateLenses(lensesToUpdate: UpdateLensesRequest = UpdateLensesRequest.All) {
      val editorManager = FileEditorManager.getInstance(project)
      if (!isInlaySettingsEditor(editor) && !editorManager.selectedEditors.any {
          isAllowedFileEditor(it) && (it as TextEditor).editor == editor
        }) {
        recalculateWhenVisible = true
        return
      }
      recalculateWhenVisible = false
      if (calcRunning && lensesToUpdate is UpdateLensesRequest.Specific) {
        return recalculateLenses(UpdateLensesRequest.All)
      }
      calcRunning = true
      val lt = calculationLifetimes.next()
      calculateFrontendLenses(lt, editor, lensesToUpdate) { lenses, providersToUpdate ->
        val newLenses = previousLenses.filter { !providersToUpdate.contains(it.second.providerId) } + lenses

        context.setResults(newLenses)
        previousLenses = newLenses
        calcRunning = false
      }
    }

    fun updateProvidersBatch(batch: List<UpdateLensesRequest>) {
      val request = if (batch.any { it is UpdateLensesRequest.All }) {
        UpdateLensesRequest.All
      } else {
        val allProviders = batch.filterIsInstance<UpdateLensesRequest.Specific>().flatMap { it.providerIds }.distinct()
        UpdateLensesRequest.Specific(allProviders)
      }
      recalculateLenses(request)
    }

    val frontLensesUpdateQueue = DebouncedUpdates.forScope<UpdateLensesRequest>(editorLifetime.coroutineScope, CodeVisionHost::class.simpleName!!, 300.milliseconds)
      .withContext(Dispatchers.EDT + ClientId.coroutineContext())
      .withComponentModality(editor.contentComponent)
      .restartTimerOnAdd(true)
      .runBatched { updateProvidersBatch(it) }

    // A provider invalidates itself when its result arrives, not on every keystroke. The short throttle
    // only merges the providers that answer together, so their lenses do not wait for the debounce above.
    val providerResultsUpdateQueue = DebouncedUpdates.forScope<UpdateLensesRequest>(
      editorLifetime.coroutineScope, "${CodeVisionHost::class.simpleName!!}ProviderResults", 50.milliseconds)
      .withContext(Dispatchers.EDT + ClientId.coroutineContext())
      .withComponentModality(editor.contentComponent)
      .runBatched { updateProvidersBatch(it) }

    fun pokeEditor(request: UpdateLensesRequest = UpdateLensesRequest.All) {
      context.notifyPendingLenses()
      when (request) {
        is UpdateLensesRequest.Specific -> providerResultsUpdateQueue.queue(request)
        is UpdateLensesRequest.All -> frontLensesUpdateQueue.queue(request)
      }
    }

    invalidateProviderSignal.advise(editorLifetime) {
      if (it.editor == null || it.editor === editor) {
        pokeEditor(UpdateLensesRequest.of(it.providerIds))
      }
    }

    context.notifyPendingLenses()
    recalculateLenses()

    application.messageBus.connect(editorLifetime.createNestedDisposable()).subscribe(
      FileEditorManagerListener.FILE_EDITOR_MANAGER,
      object : FileEditorManagerListener {
        override fun selectionChanged(event: FileEditorManagerEvent) {
          if (isAllowedFileEditor(event.newEditor) &&
              (event.newEditor as TextEditor).editor == editor &&
              recalculateWhenVisible)
            recalculateLenses()
        }
      }
    )

    subscribeForDocumentChanges(editor, editorLifetime) {
      // Any running recalculateLenses is now obsolete and cannot succeed.
      // `.next` cancels it if it is running.
      calculationLifetimes.next()
      pokeEditor()
    }

    subscribeForContextChanged(editor, editorLifetime) {
      ModificationStampUtil.clearModificationStamp(editor)
      pokeEditor()
    }

    editorLifetime.onTermination {
      context.clearLenses()
    }
  }

  // we are only interested in text editors, and BRFE behaves exceptionally bad so ignore them
  private fun isAllowedFileEditor(fileEditor: FileEditor?) = fileEditor is TextEditor && fileEditor !is BaseRemoteFileEditor

  /** @param consumer Continuation called on EDT with the calculated lenses */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  private fun calculateFrontendLenses(
    calcLifetime: Lifetime,
    editor: Editor,
    lensesToUpdate: UpdateLensesRequest = UpdateLensesRequest.All,
    @RequiresEdt consumer: (newLenses: List<Pair<TextRange, CodeVisionEntry>>, providersToUpdate: List<String>) -> Unit,
  ) {
    val modCount = modificationCount(editor)

    val providers = providers
    val precalculatedUiThings = providers.associate {
      val shouldSkip = lensesToUpdate is UpdateLensesRequest.Specific && !lensesToUpdate.providerIds.contains(it.id)
      it.id to if (shouldSkip) null else it.precomputeOnUiThread(editor)
    }
    val context = editor.lensContext

    // dropping all lenses if CV disabled
    if (context == null
        || !lifeSettingModel.isEnabled.value
        || !CodeVisionProjectSettings.getInstance(project).isEnabledForProject()
        || PowerSaveMode.isEnabled()) {
      consumer(emptyList(), providers.map { it.id } + removedProviderIds)
      return
    }

    executeOnPooledThread(calcLifetime) {
      ProgressManager.checkCanceled()
      val isEditorInsideSettingsPanel = isInlaySettingsEditor(editor)
      val editorOpenedTimeMark = editor.getUserData(editorTrackingStart)

      var results = mutableListOf<Pair<TextRange, CodeVisionEntry>>()

      val providerWhoWantToUpdate = mutableListOf<String>()

      var everyProviderReadyToUpdate = true
      for (p in providers) {
        val provider = p as CodeVisionProvider<Any?>
        val providerId = provider.id
        val isGroupEnabled = InlayHintSettingsOverrider.isEnabledByOverriders(CodeVisionInlayHintSettingsKey(provider.groupId))
                             ?: !lifeSettingModel.disabledCodeVisionProviderIds.contains(provider.groupId)

        if (isGroupEnabled && !isEditorInsideSettingsPanel) {
          val shouldRecompute = shouldRecomputeForEditor(editor, provider, precalculatedUiThings)
          if (!shouldRecompute) {
            everyProviderReadyToUpdate = false
            continue
          }
        }

        if (lensesToUpdate is UpdateLensesRequest.Specific && !lensesToUpdate.providerIds.contains(providerId)){
          continue
        }

        ProgressManager.checkCanceled()
        if (project.isDisposed) {
          return@executeOnPooledThread
        }

        if (!isGroupEnabled && !isEditorInsideSettingsPanel) {
          if (context.hasProviderCodeVision(providerId)) {
            providerWhoWantToUpdate.add(providerId)
          }
          continue
        }

        providerWhoWantToUpdate.add(providerId)
        runSafe("computeCodeVision for $providerId") {
          val state = provider.computeCodeVision(editor, precalculatedUiThings[providerId])
          if (state.isReady) {
            results.addAll(state.result)
          }
          else if (editorOpenedTimeMark == null || shouldConsiderProvider(editorOpenedTimeMark)) {
            everyProviderReadyToUpdate = false
          }
        }

        if (modCount != modificationCount(editor)) {
          // psi or document changed, aborting current run as outdated
          return@executeOnPooledThread
        }
      }

      for (providerId in removedProviderIds) {
        if (context.hasProviderCodeVision(providerId)) {
          providerWhoWantToUpdate.add(providerId)
        }
      }

      if (!everyProviderReadyToUpdate || providerWhoWantToUpdate.isEmpty()) {
        context.discardPending()
        return@executeOnPooledThread
      }

      val previewData = CodeVisionGroupDefaultSettingModel.isEnabledInPreview(editor)
      if (previewData == false) {
        results = enrichTextWithStrikeoutLine(results)
      }

      invokeLater(ModalityState.stateForComponent(editor.component)) {
        calcLifetime.executeIfAlive {
          if (modCount == modificationCount(editor)) {
            consumer(results, providerWhoWantToUpdate)
          }
        }
      }
    }
  }

  private fun executeOnPooledThread(lifetime: Lifetime, runnable: () -> Unit) {
    val indicator = EmptyProgressIndicator()
    indicator.start()

    JobLauncher.getInstance().execute { ProgressManager.getInstance().runProcess(runnable, indicator) }

    lifetime.onTerminationIfAlive {
      if (indicator.isRunning) indicator.cancel()
    }
  }

  private inline fun runSafe(name: String, block: () -> Unit) {
    try {
      block()
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)

      logger.error("Exception during $name", e)
    }
  }

  private fun shouldConsiderProvider(editorOpenedTimeMark: TimeSource.Monotonic.ValueTimeMark): Boolean {
    return editorOpenedTimeMark.elapsedNow() < 1.minutes
  }

  private fun shouldRecomputeForEditor(editor: Editor, provider: CodeVisionProvider<Any?>, uiThings: Map<String, Any?>): Boolean {
    runSafe("shouldRecomputeForEditor for ${provider.id}") {
      return provider.shouldRecomputeForEditor(editor, uiThings[provider.id])
    }
    return true
  }

  private fun enrichTextWithStrikeoutLine(results: List<Pair<TextRange, CodeVisionEntry>>): MutableList<Pair<TextRange, CodeVisionEntry>> {
    return results.map {
      val richText = RichText()
      richText.append(it.second.longPresentation, SimpleTextAttributes(SimpleTextAttributes.STYLE_STRIKEOUT, null))
      val entry = RichTextCodeVisionEntry(it.second.providerId, richText)
      it.first to entry
    }.toMutableList()
  }

  private fun firstProviderWithId(providerId: String): CodeVisionProvider<*>? {
    val provider = providers.firstOrNull { it.id == providerId }
    if (provider == null) {
      logger.trace { "No provider found with id $providerId" }
    }
    return provider
  }

  private fun modificationCount(editor: Editor): Long {
    return PsiModificationTracker.getInstance(editor.project).modificationCount + editor.document.modificationStamp
  }
}
