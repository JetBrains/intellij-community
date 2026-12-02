// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions

import com.intellij.ide.IdeBundle
import com.intellij.internal.statistic.collectors.fus.ui.SettingsOpeningTracker
import com.intellij.internal.statistic.collectors.fus.ui.SettingsOpeningTracker.Opening
import com.intellij.internal.statistic.collectors.fus.ui.SettingsOpeningTracker.OpeningEntry
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.service
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableEP
import com.intellij.openapi.options.ConfigurableGroup
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.options.ex.ConfigurableWrapper
import com.intellij.openapi.options.newEditor.SETTINGS_TOOL_WINDOW_ID
import com.intellij.openapi.options.newEditor.SettingsDialogFactory
import com.intellij.openapi.options.newEditor.SettingsLoadingWindow
import com.intellij.openapi.options.newEditor.SettingsNonModalDialog
import com.intellij.openapi.options.newEditor.SettingsNonModalDialogFactory
import com.intellij.openapi.options.newEditor.SettingsToolWindowManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.platform.ide.progress.BackgroundTaskOwner
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.ProjectBackgroundTaskOwner
import com.intellij.platform.ide.progress.TaskCancellation
import com.intellij.platform.ide.progress.TaskSupport
import com.intellij.platform.ide.progress.suspender.TaskSuspender
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.ListResourceBundle
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@TestApplication
@Timeout(30)
internal class ShowSettingsUtilImplTest {
  private val project by projectFixture(openAfterCreation = true)
  private var previousNonModalSetting: String? = null

  @BeforeEach
  fun enableNonModalSettings() {
    previousNonModalSetting = System.getProperty(NON_MODAL_SETTINGS_PROPERTY)
    System.setProperty(NON_MODAL_SETTINGS_PROPERTY, "true")
  }

  @AfterEach
  fun restoreNonModalSettings() {
    timeoutRunBlocking(context = Dispatchers.EDT) {
      SettingsNonModalDialog.closeOpenDialog(project, "test cleanup")
    }
    val previous = previousNonModalSetting
    if (previous == null) {
      System.clearProperty(NON_MODAL_SETTINGS_PROPERTY)
    }
    else {
      System.setProperty(NON_MODAL_SETTINGS_PROPERTY, previous)
    }
  }

  @Test
  fun `non-modal open builds groups in background and continues the opening`(@TestDisposable disposable: Disposable): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val page = TestPage()
      val group = TestGroup(page)
      val groupBuildThread = AtomicReference<Thread>()
      val taskSupport = recordSettingsProgress(disposable)
      val factoryResult = CompletableDeferred<RecordedOpen>()
      val factory = object : SettingsNonModalDialogFactory() {
        override fun show(
          project: Project,
          groups: () -> List<ConfigurableGroup>,
          configurable: (List<ConfigurableGroup>) -> Configurable?,
          filter: String?,
        ) {
          val builtGroups = groups()
          factoryResult.complete(
            RecordedOpen(
              groups = builtGroups,
              configurable = configurable(builtGroups),
              opening = SettingsOpeningTracker.pendingOpening.get(),
              shownOnEdt = SwingUtilities.isEventDispatchThread(),
            ),
          )
        }
      }
      ApplicationManager.getApplication().replaceService(SettingsNonModalDialogFactory::class.java, factory, disposable)

      val showSettings = TestShowSettingsUtilImpl()
      val expectedOpening = AtomicReference<Opening>()
      val callerThread = Thread.currentThread()
      SettingsOpeningTracker.trackOpening(project, OpeningEntry.BY_CLASS) {
        expectedOpening.set(SettingsOpeningTracker.pendingOpening.get())
        showSettings.show(project, {
          groupBuildThread.set(Thread.currentThread())
          assertThat(taskSupport.isProgressActive.get()).isTrue()
          listOf(group)
        }) { groups ->
          assertThat(SwingUtilities.isEventDispatchThread()).isTrue()
          groups.single().configurables.single()
        }
      }

      val recorded = factoryResult.await()
      assertThat(groupBuildThread.get()).isNotSameAs(callerThread)
      assertThat(recorded.shownOnEdt).isTrue()
      assertThat(recorded.groups).containsExactly(group)
      assertThat(recorded.configurable).isSameAs(page)
      assertThat(recorded.opening).isSameAs(expectedOpening.get())
      assertThat(recorded.opening?.entry).isEqualTo(OpeningEntry.BY_CLASS)
      assertThat(taskSupport.progresses).hasSize(1)
      assertSettingsProgress(taskSupport.progresses.single(), project, recorded.groups)
    }

  @Test
  fun `non-modal tree reads declared names before showing the window`(@TestDisposable disposable: Disposable): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val ep = SettingsNameConfigurableEP()
      val configurable = ConfigurableWrapper.wrapConfigurable(ep, true) as ConfigurableWrapper
      val group = TestGroup(SettingsNameCompositePage(configurable))
      val factoryResult = CompletableDeferred<String>()
      val factory = object : SettingsNonModalDialogFactory() {
        override fun show(
          project: Project,
          groups: () -> List<ConfigurableGroup>,
          configurable: (List<ConfigurableGroup>) -> Configurable?,
          filter: String?,
        ) {
          val parent = groups().single().configurables.single() as Configurable.Composite
          val wrapper = parent.configurables.single() as ConfigurableWrapper
          assertThat(SwingUtilities.isEventDispatchThread()).isTrue()
          factoryResult.complete(wrapper.displayName)
        }
      }
      ApplicationManager.getApplication().replaceService(SettingsNonModalDialogFactory::class.java, factory, disposable)

      val callerThread = Thread.currentThread()
      TestShowSettingsUtilImpl().show(project, { listOf(group) })

      assertThat(factoryResult.await()).isEqualTo("Bundle page name")
      assertThat(ep.bundleReadCount.get()).isEqualTo(1)
      assertThat(ep.bundleReadThread.get()).isNotSameAs(callerThread)
    }

  @Test
  fun `settings action builds groups in background progress`(@TestDisposable disposable: Disposable): Unit =
    timeoutRunBlocking {
      val taskSupport = recordSettingsProgress(disposable)
      val factoryResult = CompletableDeferred<List<ConfigurableGroup>>()
      val factory = object : SettingsNonModalDialogFactory() {
        override fun show(
          project: Project,
          groups: () -> List<ConfigurableGroup>,
          configurable: (List<ConfigurableGroup>) -> Configurable?,
          filter: String?,
        ) {
          factoryResult.complete(groups())
        }
      }
      ApplicationManager.getApplication().replaceService(SettingsNonModalDialogFactory::class.java, factory, disposable)

      TestShowSettingsUtilImpl().showSettingsDialog(project)

      val builtGroups = factoryResult.await()
      assertThat(builtGroups).isNotEmpty()
      assertThat(taskSupport.progresses).hasSize(1)
      assertSettingsProgress(taskSupport.progresses.single(), project, builtGroups)
    }

  @Test
  fun `slow non-modal open shows loading window after the default delay`(@TestDisposable disposable: Disposable): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val page = TestPage()
      val group = TestGroup(page)
      val buildStarted = CompletableDeferred<Unit>()
      val releaseBuild = CountDownLatch(1)
      val loadingShown = CompletableDeferred<Thread>()
      val contentShown = CompletableDeferred<RecordedOpen>()
      val taskSupport = recordSettingsProgress(disposable)
      val loadingWindow = RecordingSettingsLoadingWindow(onContent = { contentShown.complete(it) })
      val factory = TestSettingsLoadingWindowFactory(
        createLoadingWindow = {
          loadingShown.complete(Thread.currentThread())
          loadingWindow
        },
        onShow = { error("The loading window should receive the built tree") },
      )
      ApplicationManager.getApplication().replaceService(SettingsNonModalDialogFactory::class.java, factory, disposable)

      try {
        SettingsOpeningTracker.trackOpening(project, OpeningEntry.BY_CLASS) {
          TestShowSettingsUtilImpl().show(project, {
            buildStarted.complete(Unit)
            check(releaseBuild.await(5, TimeUnit.SECONDS))
            listOf(group)
          }) { groups ->
            assertThat(SwingUtilities.isEventDispatchThread()).isTrue()
            assertThat(groups).containsExactly(group)
            page
          }
        }

        withTimeout(5.seconds) {
          buildStarted.await()
          assertThat(loadingShown.await()).isSameAs(Thread.currentThread())
        }
        releaseBuild.countDown()

        val recorded = contentShown.await()
        assertThat(recorded.groups).containsExactly(group)
        assertThat(recorded.configurable).isSameAs(page)
        assertThat(recorded.opening?.entry).isEqualTo(OpeningEntry.BY_CLASS)
        assertThat(recorded.shownOnEdt).isTrue()
        assertThat(taskSupport.progresses).isEmpty()
      }
      finally {
        releaseBuild.countDown()
      }
    }

  @Test
  fun `fast non-modal open skips loading window`(@TestDisposable disposable: Disposable): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val group = TestGroup(TestPage())
      val opened = CompletableDeferred<RecordedOpen>()
      val loadingCalls = AtomicInteger()
      val taskSupport = recordSettingsProgress(disposable)
      val factory = TestSettingsLoadingWindowFactory(
        createLoadingWindow = {
          loadingCalls.incrementAndGet()
          null
        },
        onShow = { opened.complete(it) },
      )
      ApplicationManager.getApplication().replaceService(SettingsNonModalDialogFactory::class.java, factory, disposable)

      TestShowSettingsUtilImpl().show(project, { listOf(group) })

      val recorded = opened.await()
      assertThat(recorded.groups).containsExactly(group)
      assertThat(recorded.shownOnEdt).isTrue()
      assertThat(loadingCalls.get()).isZero()
      assertThat(taskSupport.progresses).isEmpty()
    }

  @Test
  fun `synchronous modal open joins the pending settings action tree build`(@TestDisposable disposable: Disposable): Unit =
    timeoutRunBlocking {
      System.setProperty(NON_MODAL_SETTINGS_PROPERTY, "false")
      val releaseBuild = CompletableDeferred<Unit>()
      val taskSupport = recordSettingsProgress(disposable) { releaseBuild.await() }
      val opened = CopyOnWriteArrayList<RecordedModalOpen>()
      val factory = object : SettingsDialogFactory() {
        override fun create(
          project: Project,
          groups: List<ConfigurableGroup>,
          configurable: Configurable?,
          filter: String?,
        ): DialogWrapper {
          opened.add(RecordedModalOpen(groups, configurable, filter))
          return RecordingDialogWrapper(project) {}
        }
      }
      ApplicationManager.getApplication().replaceService(SettingsDialogFactory::class.java, factory, disposable)
      val showSettings = TestShowSettingsUtilImpl()
      val modalityState = ModalityState.nonModal()
      val actionOpen = async(Dispatchers.Default + modalityState.asContextElement()) {
        showSettings.showSettingsDialog(project)
      }

      try {
        withTimeout(5.seconds) { taskSupport.progressStarted.await() }
        val selectedBySecondOpen = AtomicReference<Configurable?>()
        SwingUtilities.invokeAndWait {
          showSettings.showSettingsDialogLazily(project, "second open filter", OpeningEntry.BY_ID) { groups ->
            groups.asSequence().flatMap { it.getConfigurables().asSequence() }.firstOrNull().also(selectedBySecondOpen::set)
          }
        }

        assertThat(taskSupport.modalProgressCount.get()).isEqualTo(0)
        assertThat(taskSupport.progresses).hasSize(1)
        releaseBuild.complete(Unit)
        actionOpen.await()

        assertThat(opened).hasSize(1)
        assertThat(opened.single().filter).isEqualTo("second open filter")
        assertThat(opened.single().configurable).isSameAs(selectedBySecondOpen.get())
        assertThat(selectedBySecondOpen.get()).isNotNull()
      }
      finally {
        releaseBuild.complete(Unit)
        actionOpen.cancel()
      }
    }

  @Test
  fun `modal open under write-intent lock builds groups off EDT`(@TestDisposable disposable: Disposable) {
    val group = TestGroup(TestPage())
    val groupBuildThread = AtomicReference<Thread>()
    val selectionThread = AtomicReference<Thread>()
    val dialogShowThread = AtomicReference<Thread>()
    installRecordingDialogFactory(disposable, group, dialogShowThread)

    var callerThread: Thread? = null
    val accessState = AtomicReference<Pair<Boolean, Boolean>>()
    SwingUtilities.invokeAndWait {
      callerThread = Thread.currentThread()
      WriteIntentReadAction.run {
        val application = ApplicationManager.getApplication()
        accessState.set(application.isReadAccessAllowed to application.holdsReadLock())
        TestShowSettingsUtilImpl().show(null, {
          groupBuildThread.set(Thread.currentThread())
          listOf(group)
        }) {
          selectionThread.set(Thread.currentThread())
          null
        }
      }
    }

    val edtThread = checkNotNull(callerThread)
    assertThat(accessState.get()).isEqualTo(true to false)
    assertThat(groupBuildThread.get()).isNotSameAs(edtThread)
    assertThat(selectionThread.get()).isSameAs(edtThread)
    assertThat(dialogShowThread.get()).isSameAs(edtThread)
  }

  @Suppress("DEPRECATION")
  @Test
  fun `two fast non-modal opens build one tree`(@TestDisposable disposable: Disposable): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val taskSupport = recordSettingsProgress(disposable)
      val registryValue = RegistryManager.getInstance().get("ide.settings.tool.window.enabled")
      val previousRegistryValue = registryValue.asBoolean()
      registryValue.setValue(true)
      val toolWindowManager = ToolWindowManager.getInstance(project)
      toolWindowManager.registerToolWindow(SETTINGS_TOOL_WINDOW_ID, JPanel(), ToolWindowAnchor.LEFT)
      Disposer.register(disposable) {
        toolWindowManager.unregisterToolWindow(SETTINGS_TOOL_WINDOW_ID)
        registryValue.setValue(previousRegistryValue)
      }

      val group = TestGroup(TestPage())
      val buildCount = AtomicInteger()
      val firstBuildStarted = CompletableDeferred<Unit>()
      val releaseFirstBuild = CountDownLatch(1)
      val showSettings = TestShowSettingsUtilImpl()
      val groups = {
        if (buildCount.incrementAndGet() == 1) {
          firstBuildStarted.complete(Unit)
          check(releaseFirstBuild.await(5, TimeUnit.SECONDS))
        }
        listOf(group)
      }

      showSettings.show(project, groups)
      withTimeout(5.seconds) { firstBuildStarted.await() }
      showSettings.show(project, groups)
      releaseFirstBuild.countDown()

      withTimeout(10.seconds) {
        while (!SettingsToolWindowManager.hasTree(project)) {
          delay(10.milliseconds)
        }
      }
      assertThat(buildCount.get()).isEqualTo(1)
      assertThat(taskSupport.progresses).hasSize(1)
      assertSettingsProgress(taskSupport.progresses.single(), project, listOf(group))
    }
}

private fun recordSettingsProgress(disposable: Disposable, beforeBackgroundProgress: suspend () -> Unit = {}): RecordingTaskSupport {
  val application = ApplicationManager.getApplication()
  val taskSupport = RecordingTaskSupport(application.service(), beforeBackgroundProgress)
  application.replaceService(TaskSupport::class.java, taskSupport, disposable)
  return taskSupport
}

private fun assertSettingsProgress(progress: RecordedProgress, project: Project, groups: List<ConfigurableGroup>) {
  assertThat(progress.owner).isInstanceOf(ProjectBackgroundTaskOwner::class.java)
  assertThat((progress.owner as ProjectBackgroundTaskOwner).project).isSameAs(project)
  assertThat(progress.title).isEqualTo(IdeBundle.message("settings.loading.message"))
  assertThat(progress.cancellation).isInstanceOf(TaskCancellation.NonCancellable::class.java)
  assertThat(progress.visibleInStatusBar).isTrue()
  assertThat(progress.result).isEqualTo(groups)
}

private fun installRecordingDialogFactory(
  disposable: Disposable,
  group: ConfigurableGroup,
  dialogShowThread: AtomicReference<Thread>,
) {
  val factory = object : SettingsDialogFactory() {
    override fun create(
      project: Project,
      groups: List<ConfigurableGroup>,
      configurable: Configurable?,
      filter: String?,
    ): DialogWrapper {
      assertThat(groups).containsExactly(group)
      return RecordingDialogWrapper(project) {
        dialogShowThread.set(Thread.currentThread())
      }
    }
  }
  ApplicationManager.getApplication().replaceService(SettingsDialogFactory::class.java, factory, disposable)
}

private class RecordingTaskSupport(
  private val delegate: TaskSupport,
  private val beforeBackgroundProgress: suspend () -> Unit = {},
) : TaskSupport by delegate {
  val progresses = CopyOnWriteArrayList<RecordedProgress>()
  val modalProgressCount = AtomicInteger()
  val isProgressActive = AtomicBoolean()
  val progressStarted = CompletableDeferred<RecordedProgress>()
  val progressStartedLatch = CountDownLatch(1)

  override suspend fun <T> withBackgroundProgressInternal(
    owner: BackgroundTaskOwner,
    title: @NlsContexts.ProgressTitle String,
    cancellation: TaskCancellation,
    suspender: TaskSuspender?,
    visibleInStatusBar: Boolean,
    action: suspend CoroutineScope.() -> T,
  ): T {
    if (title != IdeBundle.message("settings.loading.message")) {
      return delegate.withBackgroundProgressInternal(owner, title, cancellation, suspender, visibleInStatusBar, action)
    }

    val progress = RecordedProgress(owner, title, cancellation, visibleInStatusBar)
    progresses.add(progress)
    progressStarted.complete(progress)
    progressStartedLatch.countDown()
    isProgressActive.set(true)
    return try {
      coroutineScope {
        beforeBackgroundProgress()
        action().also { progress.result = it }
      }
    }
    finally {
      isProgressActive.set(false)
    }
  }

  override fun <T> runWithModalProgressBlockingInternal(
    owner: ModalTaskOwner,
    title: String,
    cancellation: TaskCancellation,
    action: suspend CoroutineScope.() -> T,
  ): T {
    modalProgressCount.incrementAndGet()
    return delegate.runWithModalProgressBlockingInternal(owner, title, cancellation, action)
  }
}

private class RecordedProgress(
  val owner: BackgroundTaskOwner,
  val title: String,
  val cancellation: TaskCancellation,
  val visibleInStatusBar: Boolean,
) {
  var result: Any? = null
}

private data class RecordedOpen(
  val groups: List<ConfigurableGroup>,
  val configurable: Configurable?,
  val opening: Opening?,
  val shownOnEdt: Boolean,
)

private data class RecordedModalOpen(
  val groups: List<ConfigurableGroup>,
  val configurable: Configurable?,
  val filter: String?,
)

private class TestSettingsLoadingWindowFactory(
  private val createLoadingWindow: (Project) -> SettingsLoadingWindow?,
  private val onShow: (RecordedOpen) -> Unit,
) : SettingsNonModalDialogFactory() {
  override val isLoadingWindowSupported: Boolean
    get() = true

  override fun showLoading(project: Project): SettingsLoadingWindow? = createLoadingWindow(project)

  override fun show(
    project: Project,
    groups: () -> List<ConfigurableGroup>,
    configurable: (List<ConfigurableGroup>) -> Configurable?,
    filter: String?,
  ) {
    val builtGroups = groups()
    onShow(
      RecordedOpen(
        groups = builtGroups,
        configurable = configurable(builtGroups),
        opening = SettingsOpeningTracker.pendingOpening.get(),
        shownOnEdt = SwingUtilities.isEventDispatchThread(),
      ),
    )
  }
}

private class RecordingSettingsLoadingWindow(
  private val onContent: (RecordedOpen) -> Unit,
  private val onClose: () -> Unit = {},
  private val onClosedCheck: () -> Unit = {},
) : SettingsLoadingWindow {
  private val closed = AtomicBoolean()
  val closeCount = AtomicInteger()

  override val isClosed: Boolean
    get() {
      onClosedCheck()
      return closed.get()
    }

  override fun showContent(groups: List<ConfigurableGroup>, configurable: Configurable?, filter: String?) {
    onContent(
      RecordedOpen(
        groups = groups,
        configurable = configurable,
        opening = SettingsOpeningTracker.pendingOpening.get(),
        shownOnEdt = SwingUtilities.isEventDispatchThread(),
      ),
    )
  }

  override fun close() {
    closed.set(true)
    closeCount.incrementAndGet()
    onClose()
  }
}

private class TestShowSettingsUtilImpl : ShowSettingsUtilImpl() {
  fun show(
    project: Project?,
    groups: () -> List<ConfigurableGroup>,
    toSelect: (List<ConfigurableGroup>) -> Configurable? = { null },
  ) {
    doShow(project, groups, toSelect, filter = null)
  }
}

private class TestGroup(private val page: Configurable) : ConfigurableGroup {
  override fun getDisplayName(): String = "Test group"

  override fun getConfigurables(): Array<Configurable> = arrayOf(page)
}

private class TestPage : SearchableConfigurable {
  override fun getId(): String = "test.settings.page"

  override fun getDisplayName(): String = "Test page"

  override fun createComponent(): JComponent = JPanel()

  override fun isModified(): Boolean = false

  override fun apply() = Unit

  override fun reset() = Unit
}

private class SettingsNameConfigurableEP : ConfigurableEP<Configurable>() {
  val bundleReadCount = AtomicInteger()
  val bundleReadThread = AtomicReference<Thread>()

  init {
    key = BUNDLE_KEY
    instanceClass = TestPage::class.java.name
  }

  override fun findBundle(): ListResourceBundle {
    bundleReadCount.incrementAndGet()
    bundleReadThread.set(Thread.currentThread())
    return object : ListResourceBundle() {
      override fun getContents(): Array<Array<Any>> = arrayOf(arrayOf<Any>(BUNDLE_KEY, "Bundle page name"))
    }
  }

  private companion object {
    const val BUNDLE_KEY = "settings.page.name"
  }
}

private class SettingsNameCompositePage(private val child: Configurable) : Configurable, Configurable.Composite {
  override fun getDisplayName(): String = "Parent page"

  override fun getConfigurables(): Array<Configurable> = arrayOf(child)

  override fun createComponent(): JComponent = JPanel()

  override fun isModified(): Boolean = false

  override fun apply() = Unit

  override fun reset() = Unit
}

private class RecordingDialogWrapper(project: Project, private val onShow: () -> Unit) : DialogWrapper(project) {
  override fun createCenterPanel(): JComponent = JPanel()

  override fun show() {
    onShow()
    Disposer.dispose(myDisposable)
  }
}

private const val NON_MODAL_SETTINGS_PROPERTY = "ide.ui.non.modal.settings.window"