// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("OVERRIDE_DEPRECATION", "ReplacePutWithAssignment")

package com.intellij.ide.startup.impl

import com.intellij.concurrency.captureThreadContext
import com.intellij.diagnostic.LoadingState
import com.intellij.diagnostic.PerformanceWatcher
import com.intellij.diagnostic.PluginException
import com.intellij.diagnostic.StartUpMeasurer
import com.intellij.diagnostic.StartUpPerformanceService
import com.intellij.ide.IdeEventQueue
import com.intellij.ide.lightEdit.LightEdit
import com.intellij.ide.lightEdit.LightEditCompatible
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.plugins.PluginUtil
import com.intellij.ide.startup.StartupManagerEx
import com.intellij.openapi.application.AccessToken
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.currentThreadContextModality
import com.intellij.openapi.application.impl.TestOnlyThreading
import com.intellij.openapi.application.readActionBlocking
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.getOrLogException
import com.intellij.openapi.diagnostic.logger
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.extensions.ExtensionPointListener
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.LazyExtension
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.extensions.impl.ExtensionsAreaImpl
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareRunnable
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.impl.ProjectImpl
import com.intellij.openapi.project.impl.getOrCreateFrameContentPaintedDeferred
import com.intellij.openapi.project.impl.isCorePlugin
import com.intellij.openapi.startup.InitProjectActivity
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.startup.StartupActivity
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.platform.diagnostic.telemetry.Scope
import com.intellij.platform.diagnostic.telemetry.TelemetryManager
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.platform.util.coroutines.attachAsChildTo
import com.intellij.platform.util.coroutines.childScope
import com.intellij.util.ModalityUiUtil
import com.intellij.util.concurrency.ThreadingAssertions
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.intellij.lang.annotations.MagicConstant
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import java.awt.event.InvocationEvent
import java.util.ArrayDeque
import java.util.Deque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.time.Duration.Companion.seconds

private val LOG = logger<StartupManagerImpl>()
private val tracer by lazy { TelemetryManager.getSimpleTracer(Scope("startup")) }

/**
 * Acts as [StartupActivity.POST_STARTUP_ACTIVITY], but executed with 5-seconds delay after project opening.
 */
private val BACKGROUND_POST_STARTUP_ACTIVITY: ExtensionPointName<Any> = ExtensionPointName("com.intellij.backgroundPostStartupActivity")

private const val DUMB_AWARE_PASSED = 1
private const val ALL_PASSED = 2

private val FRAME_CONTENT_PAINTED_TIMEOUT = 2.seconds

@ApiStatus.Internal
open class StartupManagerImpl(private val project: Project, private val coroutineScope: CoroutineScope) : StartupManagerEx() {
  companion object {
    @VisibleForTesting
    fun addActivityEpListener(project: Project) {
      StartupActivity.POST_STARTUP_ACTIVITY.addExtensionPointListener(object : ExtensionPointListener<Any> {
        override fun extensionAdded(extension: Any, pluginDescriptor: PluginDescriptor) {
          (getInstance(project) as StartupManagerImpl).startAddedActivity(extension)
        }
      }, project)
    }
  }

  /**
   * Starts [extension], a `postStartupActivity` that a plugin load added after the project opened.
   * The activity waits for the end of a hold, see [holdActivities].
   */
  @VisibleForTesting
  fun startAddedActivity(extension: Any) {
    if (project is LightEditCompatible && extension !is LightEditCompatible) {
      return
    }

    createActivityScope(project, extension.javaClass).launch {
      awaitActivityHold()
      @Suppress("UsagesOfObsoleteApi")
      when (extension) {
        is ProjectActivity -> extension.execute(project)
        is DumbAware -> runOldActivity(extension as StartupActivity)
        else -> DumbService.getInstance(project).runWhenSmart { runOldActivity(extension as StartupActivity) }
      }
    }
  }

  private val lock = Any()
  private val initProjectStartupActivities = ArrayDeque<Runnable>()
  private val postStartupActivities = ArrayDeque<Runnable>()
  private val runningProjectActivities = ConcurrentHashMap<Class<*>, Job>()
  private val activityHold = AtomicReference<CompletableDeferred<Unit>?>()

  @Volatile
  private var freezePostStartupActivities = false

  @MagicConstant(intValues = [0, DUMB_AWARE_PASSED.toLong(), ALL_PASSED.toLong()])
  @Volatile
  private var postStartupActivitiesPassed = 0
  private val allActivitiesPassed = CompletableDeferred<Any?>()

  @Volatile
  private var isInitProjectActivitiesPassed = CompletableDeferred<Boolean>(parent = coroutineScope.coroutineContext[Job])

  private fun checkNonDefaultProject() {
    LOG.assertTrue(!project.isDefault, "Please don't register startup activities for the default project: they won't ever be run")
  }

  override fun registerStartupActivity(runnable: Runnable) {
    checkNonDefaultProject()
    LOG.assertTrue(isInitProjectActivitiesPassed.isActive, "Registering startup activity that will never be run")
    synchronized(lock) {
      initProjectStartupActivities.add(runnable)
    }
  }

  override fun registerPostStartupActivity(runnable: Runnable) {
    Span.current().addEvent("register startup activity", Attributes.of(AttributeKey.stringKey("runnable"), runnable.toString()))

    @Suppress("SSBasedInspection")
    if (runnable is DumbAware) {
      runAfterOpened(runnable)
    }
    else {
      LOG.error("Activities registered via registerPostStartupActivity must be dumb-aware: $runnable")
    }
  }

  /**
   * Holds the start of the post-startup activities of this project until the returned token is finished.
   * The hold covers the `postStartupActivity` and the `backgroundPostStartupActivity` extensions.
   * An activity that starts while the hold is active waits for the end of the hold, and then runs.
   * An activity that runs already is not affected.
   * A legacy `StartupActivity` waits too. The initial pass of the post-startup activities then waits at it,
   * and the activities that [runAfterOpened] queued wait with it.
   *
   * A plugin load runs the activities that it adds at once. A caller that loads the project model after the plugin load
   * takes the hold before the load, so these activities see the loaded model.
   *
   * Only one hold can be active at a time. The caller must finish the token in a `finally` block.
   * Otherwise, the held activities never run.
   */
  @ApiStatus.Internal
  fun holdActivities(): AccessToken {
    val hold = CompletableDeferred<Unit>()
    check(activityHold.compareAndSet(null, hold)) { "The activities of '${project.name}' are held already" }
    return object : AccessToken() {
      override fun finish() {
        activityHold.compareAndSet(hold, null)
        hold.complete(Unit)
      }
    }
  }

  internal suspend fun awaitActivityHold() {
    while (true) {
      val hold = activityHold.get() ?: return
      hold.await()
    }
  }

  override fun startupActivityPassed(): Boolean = isInitProjectActivitiesPassed.isCompleted

  override suspend fun waitForInitProjectActivities(@NlsContexts.ProgressTitle progressTitle: String?) {
    if (isInitProjectActivitiesPassed.isCompleted) {
      return
    }

    if (progressTitle == null) {
      isInitProjectActivitiesPassed.join()
    }
    else {
      withBackgroundProgress(project, progressTitle) {
        isInitProjectActivitiesPassed.join()
      }
    }
  }

  override fun postStartupActivityPassed(): Boolean {
    return when (postStartupActivitiesPassed) {
      ALL_PASSED -> true
      -1 -> throw RuntimeException("Aborted; check the log for a reason")
      else -> false
    }
  }

  override fun getAllActivitiesPassedFuture(): CompletableDeferred<Any?> = allActivitiesPassed

  suspend fun initProject() {
    LOG.assertTrue(isInitProjectActivitiesPassed.isActive)
    runInitProjectActivities()
    isInitProjectActivitiesPassed.complete(true)
  }

  suspend fun runPostStartupActivities() {
    LoadingState.setCurrentStateIfAtLeast(LoadingState.COMPONENTS_LOADED, LoadingState.PROJECT_OPENED)

    coroutineContext.ensureActive()

    val app = ApplicationManager.getApplication()
    if (app.isUnitTestMode) {
      LOG.debug { "Running startup activities" }
      if (app.isDispatchThread) {
        // doesn't block project opening
        coroutineScope.launch {
          doRunPostStartupActivities()
        }
        waitAndProcessInvocationEventsInIdeEventQueue(this)
      }
      else {
        doRunPostStartupActivities()
      }
    }
    else {
      coroutineScope.async(tracer.span("project post-startup activities running")) {
        if (System.getProperty("idea.delayed.project.post.startup.activities", "true").toBoolean()) {
          withContext(tracer.span("fully opened editors waiting")) {
            (project.serviceAsync<FileEditorManager>() as? FileEditorManagerEx)?.waitForTextEditors()
          }
        }

        if (!app.isHeadlessEnvironment) {
          awaitFrameContentPainted()
        }

        withContext(tracer.span("runPostStartupActivities")) {
          doRunPostStartupActivities()
        }
      }
    }
  }

  /**
   * Waits until the frame content of a project with [ProjectFrameCapability.SUPPRESS_BACKGROUND_ACTIVITIES] first paints,
   * and the tool windows that its frame registers after the paint are registered.
   * The wait stops after [FRAME_CONTENT_PAINTED_TIMEOUT].
   * A project without the capability does not wait.
   */
  private suspend fun awaitFrameContentPainted() {
    if (!serviceAsync<ProjectFrameCapabilitiesService>().has(project, ProjectFrameCapability.SUPPRESS_BACKGROUND_ACTIVITIES)) {
      return
    }

    withContext(tracer.span("post-startup activities waiting for the frame content")) {
      withTimeoutOrNull(FRAME_CONTENT_PAINTED_TIMEOUT) {
        project.getOrCreateFrameContentPaintedDeferred().join()
        (project.serviceIfCreated<ToolWindowManager>() as? ToolWindowManagerImpl)?.awaitToolWindowsRegistered()
      }
    }
  }

  private suspend fun runInitProjectActivities() {
    val extensionPoint = (ApplicationManager.getApplication().extensionArea as ExtensionsAreaImpl)
      .getExtensionPoint<InitProjectActivity>("com.intellij.initProjectActivity")
    coroutineScope {
      // do not create an extension if not allow-listed
      for (adapter in extensionPoint.sortedAdapters) {
        val idString = adapter.pluginDescriptor.pluginId.idString
        if (!isCorePlugin(adapter.pluginDescriptor) &&
            idString != "com.jetbrains.performancePlugin" &&
            idString != "com.jetbrains.performancePlugin.yourkit" &&
            idString != "com.intellij.clion-swift" &&
            idString != "com.intellij.clion.performanceTesting" &&
            idString != "com.intellij.appcode" &&
            idString != "com.jetbrains.kmm" &&
            idString != "com.jetbrains.remoteDevelopment" &&
            idString != "intellij.rider.plugins.remoteDevelopment" &&
            idString != "org.jetbrains.plugins.clion.radler") {
          if (!(idString == "com.intellij.ml.llm" && adapter.assignableToClassName.endsWith("XNextRootPaneCustomizer"))) {
            LOG.error("Only bundled plugin can define ${extensionPoint.name}: ${adapter.pluginDescriptor}")
            continue
          }
        }

        val activity = adapter.createInstance<InitProjectActivity>(project) ?: continue
        if (project is LightEditCompatible && activity !is LightEditCompatible) {
          continue
        }

        val fqn = activity.javaClass.name
        val context = tracer.span("run init activity ${fqn.substringAfterLast('.')}", arrayOf("class", fqn, "plugin", idString))
        if (activity.isParallelExecution) {
          launch(context) {
            activity.run(project)
          }
        }
        else {
          withContext(context) {
            activity.run(project)
          }
        }
      }
    }

    // execute programmatically registered init activities after declarative ones
    runActivities(initProjectStartupActivities)
  }

  /**
   * Returns the `postStartupActivity` extensions for the initial pass. With [listenForAdded], [startAddedActivity] starts
   * each extension that a plugin load adds after this call.
   * A plugin load runs in a write action, so each extension is either in the result or reaches the listener.
   */
  @VisibleForTesting
  suspend fun takePostStartupActivities(listenForAdded: Boolean): Sequence<LazyExtension<Any>> {
    return readActionBlocking {
      if (listenForAdded) {
        addActivityEpListener(project)
      }
      StartupActivity.POST_STARTUP_ACTIVITY.filterableLazySequence()
    }
  }

  // Must be executed in a pooled thread outside a project loading modal task. The only exclusion - test mode.
  private suspend fun doRunPostStartupActivities() {
    try {
      LOG.assertTrue(isInitProjectActivitiesPassed.isCompleted)
      val snapshot = PerformanceWatcher.takeSnapshot()
      // strictly speaking, the activity is not sequential, because sub-activities are performed in different threads
      // (depending on dumb-awareness), but because there is no other concurrent phase, we measure it as a sequential activity
      // to put it on the timeline and make clear what's going at the end (avoiding the last "unknown" phase)
      val dumbAwareActivity = StartUpMeasurer.startActivity(StartUpMeasurer.Activities.PROJECT_DUMB_POST_START_UP_ACTIVITIES)
      val counter = AtomicInteger()
      val dumbService = project.serviceAsync<DumbService>()
      val isProjectLightEditCompatible = project is LightEditCompatible
      val activities = takePostStartupActivities(listenForAdded = !ApplicationManager.getApplication().isUnitTestMode)
      for (item in activities) {
        val activity = item.instance ?: continue
        if (isProjectLightEditCompatible && activity !is LightEditCompatible) {
          continue
        }

        val pluginDescriptor = item.pluginDescriptor

        if (activity is ProjectActivity) {
          if (ApplicationManager.getApplication().isUnitTestMode) {
            // We propagate modality only in unit tests
            // because in unit tests, activities are often started in a modal context (see TestProjectManager).
            // Thus, any "invokeAndWait" will hang without modality propagation.
            // In the future, we aim to avoid .joinAll in runPostStartupActivities altogether.
            @Suppress("DEPRECATION")
            val modalityContext = currentThreadContextModality()?.asContextElement() ?: EmptyCoroutineContext
            val job = launchActivity(
              activity = activity,
              project = project,
              pluginId = pluginDescriptor.pluginId,
              additionalContext = modalityContext,
            )
            runningProjectActivities.put(activity.javaClass, job)
            job.invokeOnCompletion { runningProjectActivities.remove(activity.javaClass) }
          }
          else {
            launchActivity(activity = activity, project = project, pluginId = pluginDescriptor.pluginId)
          }

          continue
        }

        awaitActivityHold()
        @Suppress("SSBasedInspection", "UsagesOfObsoleteApi")
        if (activity is DumbAware) {
          if (pluginDescriptor.pluginId == PluginManagerCore.CORE_ID) {
            LOG.warn(PluginException("Migrate ${item.implementationClassName} to ProjectActivity", pluginDescriptor.pluginId))
          }
          dumbService.runWithWaitForSmartModeDisabled().use {
            runOldActivity(activity as StartupActivity)
          }
        }
        else if (!isProjectLightEditCompatible) {
          LOG.warn(PluginException("Migrate ${item.implementationClassName} to ProjectActivity", pluginDescriptor.pluginId))
          // DumbService.unsafeRunWhenSmart throws an assertion in LightEdit mode, see LightEditDumbService.unsafeRunWhenSmart
          counter.incrementAndGet()
          dumbService.runWhenSmart {
            runOldActivity(activity as StartupActivity)
          }
        }
      }

      awaitActivityHold()
      withContext(tracer.span("run post-startup dynamically registered activities")) {
        freezePostStartupActivities = true
        runActivities(postStartupActivities)
      }
      postStartupActivitiesPassed = DUMB_AWARE_PASSED
      postStartupActivitiesPassed = ALL_PASSED
      allActivitiesPassed.complete(value = null)
      dumbAwareActivity.end()

      coroutineContext.ensureActive()

      serviceAsync<StartUpPerformanceService>().projectDumbAwareActivitiesFinished()

      if (!ApplicationManager.getApplication().isUnitTestMode) {
        coroutineContext.ensureActive()

        snapshot.logResponsivenessSinceCreation("Post-startup activities under progress")

        scheduleBackgroundPostStartupActivities(project, coroutineScope)
      }
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Throwable) {
      throw e
    }
  }

  private fun runOldActivity(@Suppress("UsagesOfObsoleteApi") activity: StartupActivity) {
    try {
      if (project !is LightEditCompatible || activity is LightEditCompatible) {
        activity.runActivity(project)
      }
    }
    catch (e: Throwable) {
      if (e is ControlFlowException || e is CancellationException) {
        throw e
      }
      LOG.error(e)
    }
  }

  private suspend fun runActivities(activities: Deque<Runnable>) {
    synchronized(lock) {
      if (activities.isEmpty()) {
        return
      }
    }

    coroutineScope {
      while (true) {
        coroutineContext.ensureActive()

        val runnable = synchronized(lock, activities::pollFirst) ?: break
        val runnableClass = runnable.javaClass
        val pluginId = PluginUtil.getPluginId(runnableClass.classLoader)
        launch(tracer.span("run activity", arrayOf("class", runnableClass.name, "plugin", pluginId.idString))) {
          runCatching {
            runnable.run()
          }.getOrLogException(LOG)
        }
      }
    }
  }

  override fun runWhenProjectIsInitialized(action: Runnable) {
    if (DumbService.isDumbAware(action)) {
      runAfterOpened { ModalityUiUtil.invokeLaterIfNeeded(ModalityState.nonModal(), project.disposed, action) }
    }
    else if (!LightEdit.owns(project)) {
      runAfterOpened { DumbService.getInstance(project).runWhenSmart(action) }
    }
  }

  override fun runAfterOpened(runnable: Runnable) {
    checkNonDefaultProject()
    if (!freezePostStartupActivities) {
      synchronized(lock) {
        if (!freezePostStartupActivities) {
          postStartupActivities.add(captureThreadContext(runnable))
          return
        }
      }
    }
    runnable.run()
  }

  @TestOnly
  @Synchronized
  fun prepareForNextTest() {
    synchronized(lock) {
      initProjectStartupActivities.clear()
      postStartupActivities.clear()
      runningProjectActivities.clear()
    }
  }

  @TestOnly
  @Synchronized
  fun checkCleared() {
    try {
      synchronized(lock) {
        assert(initProjectStartupActivities.isEmpty()) { "InitProject Activities: $initProjectStartupActivities" }
        assert(postStartupActivities.isEmpty()) { "DumbAware Post Activities: $postStartupActivities" }
        assert(runningProjectActivities.isEmpty()) { "ProjectActivities: $runningProjectActivities" }
      }
    }
    finally {
      prepareForNextTest()
    }
  }

  @TestOnly
  fun getRunningProjectActivities(): Map<Class<*>, Job> = runningProjectActivities.toImmutableMap()
}

private fun scheduleBackgroundPostStartupActivities(project: Project, coroutineScope: CoroutineScope) {
  coroutineScope.launch {
    delay(Registry.intValue("ide.background.post.startup.activity.delay", 5_000).toLong())
    // read action - dynamic plugin loading executed as a write action
    // readActionBlocking because maybe called several times, but addExtensionPointListener must be added only once
    val activities = readActionBlocking {
      BACKGROUND_POST_STARTUP_ACTIVITY.addExtensionPointListener(object : ExtensionPointListener<Any> {
        override fun extensionAdded(extension: Any, pluginDescriptor: PluginDescriptor) {
          launchBackgroundPostStartupActivity(activity = extension,
                                              pluginId = pluginDescriptor.pluginId,
                                              project = project)
        }
      }, project)
      BACKGROUND_POST_STARTUP_ACTIVITY.filterableLazySequence()
    }

    if (!isActive) {
      return@launch
    }

    for (extension in activities) {
      launchBackgroundPostStartupActivity(activity = extension.instance ?: continue,
                                          pluginId = extension.pluginDescriptor.pluginId,
                                          project = project)
    }
  }
}

private fun launchBackgroundPostStartupActivity(activity: Any, pluginId: PluginId, project: Project) {
  if (project is LightEditCompatible && activity !is LightEditCompatible) {
    return
  }

  if (activity is ProjectActivity) {
    launchActivity(activity = activity, project = project, pluginId = pluginId)
    return
  }

  createActivityScope(project, activity.javaClass).launch {
    awaitActivityHold(project)
    try {
      @Suppress("UsagesOfObsoleteApi")
      (activity as StartupActivity).runActivity(project)
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.error(e)
    }
  }
}

private fun launchActivity(
  activity: ProjectActivity,
  project: Project,
  pluginId: PluginId,
  additionalContext: CoroutineContext = EmptyCoroutineContext,
): Job {
  return createActivityScope(project, activity.javaClass).launch(additionalContext) {
    awaitActivityHold(project)
    withContext(tracer.rootSpan(name = "run activity", arrayOf("class", activity.javaClass.name, "plugin", pluginId.idString))) {
      try {
        activity.execute(project = project)
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        LOG.error(PluginException(e, pluginId))
      }
    }
  }
}

private suspend fun awaitActivityHold(project: Project) {
  (project.serviceAsync<StartupManager>() as? StartupManagerImpl)?.awaitActivityHold()
}

private fun createActivityScope(project: Project, aClass: Class<*>): CoroutineScope {
  val scope = (project as ProjectImpl).activityScope.childScope(name = aClass.name, supervisor = false)
  scope.attachAsChildTo(project.pluginCoroutineScope(aClass.classLoader))
  return scope
}

@TestOnly
// allow `invokeAndWait` inside startup activities
private suspend fun waitAndProcessInvocationEventsInIdeEventQueue(startupManager: StartupManagerImpl) {
  ThreadingAssertions.assertEventDispatchThread()
  val eventQueue = IdeEventQueue.getInstance()
  if (startupManager.postStartupActivityPassed()) {
    withContext(Dispatchers.EDT) {
    }
  }
  else {
    // make sure eventQueue.nextEvent will unblock
    startupManager.runAfterOpened(DumbAwareRunnable { ApplicationManager.getApplication().invokeLater { } })
  }

  TestOnlyThreading.releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack {
    while (true) {
      val event = eventQueue.nextEvent
      if (event is InvocationEvent) {
        eventQueue.dispatchEvent(event)
      }
      if (startupManager.postStartupActivityPassed() && eventQueue.peekEvent() == null) {
        break
      }
    }
  }
}