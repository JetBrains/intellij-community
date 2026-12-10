// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.autoimport

import com.intellij.ide.file.BatchFileChangeListener
import com.intellij.lang.ParserDefinition
import com.intellij.openapi.Disposable
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.ComponentManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.externalSystem.ExternalSystemAutoImportAware
import com.intellij.openapi.externalSystem.ExternalSystemManager
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemModificationType.INTERNAL
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings.AutoReloadType
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings.AutoReloadType.ALL
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings.AutoReloadType.NONE
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings.AutoReloadType.SELECTIVE
import com.intellij.openapi.externalSystem.autoimport.MockProjectAware.ReloadCollisionPassType
import com.intellij.openapi.externalSystem.importing.ProjectResolverPolicy
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.service.project.autoimport.ProjectAware
import com.intellij.openapi.externalSystem.service.remote.ExternalSystemProgressNotificationManagerImpl
import com.intellij.openapi.externalSystem.util.AbstractCrcCalculator
import com.intellij.openapi.externalSystem.util.ExternalSystemCrcCalculator
import com.intellij.openapi.progress.util.BackgroundTaskUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.io.getResolvedPath
import com.intellij.openapi.util.io.toCanonicalPath
import com.intellij.openapi.util.use
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.findOrCreateDirectory
import com.intellij.openapi.vfs.findOrCreateFile
import com.intellij.openapi.vfs.readText
import com.intellij.openapi.vfs.writeBytes
import com.intellij.openapi.vfs.writeText
import com.intellij.platform.externalSystem.testFramework.TestExternalSystemManager
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.TokenSet
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.RunAll.Companion.runAll
import com.intellij.testFramework.TestObservation
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.refreshVfs
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.utils.editor.saveToDisk
import com.intellij.testFramework.utils.io.createFile
import com.intellij.testFramework.utils.io.deleteRecursively
import com.intellij.testFramework.utils.vfs.createFile
import com.intellij.testFramework.utils.vfs.deleteRecursively
import com.intellij.testFramework.utils.vfs.getFile
import com.intellij.testFramework.utils.vfs.refreshAndGetVirtualFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.appendText
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.milliseconds

/**
 * Creates an [AutoReloadFixture] on the project of [projectFixture].
 * Each test gets a new project root directory, a new project tracker, and new project tracker settings.
 * When [parallel] is true, [AutoReloadFixture.test] enables the async auto-reload and runs its block [TEST_ATTEMPTS] times.
 */
fun autoReloadFixture(projectFixture: TestFixture<Project>, parallel: Boolean = false): TestFixture<AutoReloadFixture> = testFixture {
  val project = projectFixture.init()
  TestObservation.awaitConfiguration(project)
  val tempDir = tempPathFixture().init()
  val projectRoot = withContext(Dispatchers.IO) {
    val projectDir = tempDir.resolve("project").createDirectories()
    LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectDir)!!
  }
  val fixture = AutoReloadFixture(project, projectRoot, parallel)
  initialized(fixture) {
    fixture.tearDown()
  }
}

/**
 * The project tracker of a test, the files of its project root, and the checks of the auto-reload state.
 * Get it from [autoReloadFixture].
 */
@Suppress("unused", "MemberVisibilityCanBePrivate", "SameParameterValue")
class AutoReloadFixture internal constructor(
  val project: Project,
  val projectRoot: VirtualFile,
  private val parallel: Boolean,
) {

  val testDisposable: Disposable = Disposer.newDisposable()

  private val notificationAware get() = AutoImportProjectNotificationAware.getInstance(project)
  private val projectTracker get() = AutoImportProjectTracker.getInstance(project)
  private val projectTrackerSettings get() = AutoImportProjectTrackerSettings.getInstance(project)

  val projectPath: String get() = projectRoot.path

  val projectNioPath: Path get() = projectRoot.toNioPath()

  private fun <R> runWriteAction(update: () -> R): R =
    WriteCommandAction.runWriteCommandAction(project, Computable { update() })

  fun pathsOf(vararg files: VirtualFile): Set<String> =
    files.mapTo(LinkedHashSet()) { it.path }

  fun createFile(relativePath: String): VirtualFile =
    runWriteAction { projectRoot.createFile(relativePath) }

  fun findOrCreateFile(relativePath: String): VirtualFile =
    runWriteAction { projectRoot.findOrCreateFile(relativePath) }

  fun findOrCreateDirectory(relativePath: String): VirtualFile =
    runWriteAction { projectRoot.findOrCreateDirectory(relativePath) }

  fun getFile(relativePath: String): VirtualFile =
    runWriteAction { projectRoot.getFile(relativePath) }

  fun createIoFileUnsafe(relativePath: String): Path =
    projectNioPath.createFile(relativePath)

  fun createIoFile(relativePath: String): VirtualFile {
    projectNioPath.refreshVfs(relativePath) // ensure that file is removed from VFS
    projectNioPath.createFile(relativePath)
    return projectNioPath.getResolvedPath(relativePath).refreshAndGetVirtualFile()
  }

  private fun VirtualFile.updateIoFile(action: (Path) -> Unit) {
    val path = toNioPath()
    action(path)
    path.refreshVfs() // ensure that file is updated in VFS
  }

  fun VirtualFile.appendLineInIoFile(line: String) =
    appendStringInIoFile(line + "\n")

  fun VirtualFile.appendStringInIoFile(string: String) =
    updateIoFile { it.appendText(string) }

  fun VirtualFile.replaceContentInIoFile(content: String) =
    updateIoFile { it.writeText(content) }

  fun VirtualFile.replaceStringInIoFile(old: String, new: String) =
    updateIoFile { it.writeText(it.readText().replace(old, new)) }

  fun VirtualFile.deleteIoFile() =
    updateIoFile { it.deleteRecursively() }

  fun VirtualFile.rename(name: String) =
    runWriteAction { rename(null, name) }

  fun VirtualFile.copy(name: String, parentRelativePath: String = "."): VirtualFile =
    runWriteAction {
      val parent = projectRoot.findOrCreateDirectory(parentRelativePath)
      copy(null, parent, name)
    }

  fun VirtualFile.move(parent: VirtualFile) =
    runWriteAction { move(null, parent) }

  fun VirtualFile.removeContent() =
    runWriteAction { getOutputStream(null).close() }

  fun VirtualFile.replaceContent(content: ByteArray) =
    runWriteAction { writeBytes(content) }

  fun VirtualFile.replaceContent(content: String) =
    runWriteAction { writeText(content) }

  fun VirtualFile.insertString(offset: Int, string: String) =
    runWriteAction {
      val text = readText()
      val before = text.substring(0, offset)
      val after = text.substring(offset, text.length)
      writeText(before + string + after)
    }

  fun VirtualFile.insertStringAfter(prefix: String, string: String) =
    runWriteAction {
      val text = readText()
      val offset = text.indexOf(prefix)
      val before = text.substring(0, offset)
      val after = text.substring(offset + prefix.length, text.length)
      writeText(before + prefix + string + after)
    }

  fun VirtualFile.appendLine(line: String) =
    appendString(line + "\n")

  fun VirtualFile.appendString(string: String) =
    runWriteAction { writeText(readText() + string) }

  fun VirtualFile.replaceString(old: String, new: String) =
    runWriteAction { writeText(readText().replaceFirst(old, new)) }

  fun VirtualFile.delete() =
    runWriteAction { deleteRecursively() }

  fun VirtualFile.modify(modificationType: ExternalSystemModificationType = INTERNAL) {
    when (modificationType) {
      INTERNAL -> appendLine(SAMPLE_TEXT)
      ExternalSystemModificationType.EXTERNAL -> appendLineInIoFile(SAMPLE_TEXT)
      ExternalSystemModificationType.HIDDEN -> throw UnsupportedOperationException()
      ExternalSystemModificationType.UNKNOWN -> throw UnsupportedOperationException()
    }
  }

  fun VirtualFile.revert() =
    replaceString("$SAMPLE_TEXT\n", "")

  fun Document.save() =
    runWriteAction { saveToDisk() }

  fun Document.replaceContent(content: String) =
    runWriteAction { setText(content) }

  fun Document.replaceString(old: String, new: String) =
    runWriteAction {
      val startOffset = text.indexOf(old)
      val endOffset = startOffset + old.length
      replaceString(startOffset, endOffset, new)
    }

  fun Document.appendLine(line: String) =
    appendString(line + "\n")

  fun Document.appendString(string: String) =
    runWriteAction { setText(text + string) }

  fun Document.modify() =
    appendLine(SAMPLE_TEXT)

  fun registerSettingsFile(projectAware: MockProjectAware, relativePath: String) {
    projectAware.registerSettingsFile(projectNioPath.getResolvedPath(relativePath))
  }

  fun register(projectAware: ExternalSystemProjectAware, activate: Boolean = true, parentDisposable: Disposable? = null) {
    if (parentDisposable != null) {
      projectTracker.register(projectAware, parentDisposable)
    }
    else {
      projectTracker.register(projectAware)
    }
    if (activate) activate(projectAware.projectId)
  }

  fun activate(projectId: ExternalSystemProjectId) {
    projectTracker.activate(projectId)
  }

  fun remove(projectId: ExternalSystemProjectId) = projectTracker.remove(projectId)

  fun scheduleProjectReload() = projectTracker.scheduleProjectRefresh()

  fun scheduleChangeProcessing() = projectTracker.scheduleChangeProcessing()

  fun markDirty(projectId: ExternalSystemProjectId) = projectTracker.markDirty(projectId)

  fun setAutoReloadType(type: AutoReloadType) {
    @Suppress("DEPRECATION")
    projectTrackerSettings.autoReloadType = type
  }

  fun setAutoReloadType(systemId: ProjectSystemId, type: AutoReloadType) {
    projectTrackerSettings.setAutoReloadType(systemId, type)
  }

  fun initialize() = projectTracker.initializeComponent()

  fun getState() = projectTracker.state to projectTrackerSettings.state

  private fun loadState(state: Pair<AutoImportProjectTracker.State, AutoImportProjectTrackerSettings.State>) {
    projectTracker.loadState(state.first)
    projectTrackerSettings.loadState(state.second)
  }

  fun assertStateAndReset(
    projectAware: MockProjectAware,
    autoReloadType: AutoReloadType? = null,
    numReload: Int,
    numSettingsAccess: Int? = null,
    numSubscribing: Int? = null,
    numUnsubscribing: Int? = null,
    notified: Boolean,
    activated: Boolean? = null,
    event: String,
  ) {
    assertProjectTrackerSettings(projectAware.projectId, autoReloadType, event)

    assertCountEventAndReset(projectAware.projectId, numReload, projectAware.reloadCounter, "project reload", event)
    assertCountEventAndReset(projectAware.projectId, numSettingsAccess, projectAware.settingsAccessCounter, "access to settings", event)
    assertCountEventAndReset(projectAware.projectId, numSubscribing, projectAware.subscribeCounter, "subscribe", event)
    assertCountEventAndReset(projectAware.projectId, numUnsubscribing, projectAware.unsubscribeCounter, "unsubscribe", event)

    assertNotificationAware(projectAware.projectId, notified, event)

    assertActivationStatus(projectAware.projectId, activated, event)
  }

  fun assertCountEventAndReset(
    projectId: ExternalSystemProjectId,
    expected: Int?,
    counter: AtomicInteger,
    countEvent: String,
    event: String,
  ) {
    if (expected != null) {
      val actual = counter.getAndSet(0)
      if (actual > expected) {
        assertEquals(expected, actual, "$projectId: Unexpected $countEvent event when $event")
      }
      if (actual < expected) {
        assertEquals(expected, actual, "$projectId: Expected $countEvent event when $event")
      }
    }
  }

  fun assertProjectTrackerSettings(projectId: ExternalSystemProjectId, autoReloadType: AutoReloadType?, event: String) {
    if (autoReloadType != null) {
      val message = when (autoReloadType) {
        ALL -> "Auto reload must be enabled"
        SELECTIVE -> "Auto reload must be enabled"
        NONE -> "Auto reload must be disabled"
      }
      assertEquals(autoReloadType, projectTrackerSettings.getAutoReloadType(projectId.systemId), "$message when $event")
    }
  }

  fun assertActivationStatus(projectId: ExternalSystemProjectId, activated: Boolean?, event: String) {
    if (activated != null) {
      val activatedProjects = projectTracker.getActivatedProjects()
      when (activated) {
        true -> assertThat(activatedProjects).describedAs("Notification must be notified when $event").contains(projectId)
        else -> assertThat(activatedProjects).describedAs("Auto reload must be deactivated when $event").doesNotContain(projectId)
      }
    }
  }

  fun assertNotificationAware(projectId: ExternalSystemProjectId, notified: Boolean, event: String) {
    val projectsWithNotification = notificationAware.getProjectsWithNotification()
    when (notified) {
      true -> assertThat(projectsWithNotification).describedAs("Notification must be notified when $event").contains(projectId)
      else -> assertThat(projectsWithNotification).describedAs("Notification must be expired when $event").doesNotContain(projectId)
    }
  }

  fun modification(action: () -> Unit) {
    BackgroundTaskUtil.syncPublisher(BatchFileChangeListener.TOPIC).batchChangeStarted(project, "modification")
    action()
    BackgroundTaskUtil.syncPublisher(BatchFileChangeListener.TOPIC).batchChangeCompleted(project)
  }

  private fun <S : Any, R> ComponentManager.replaceService(aClass: Class<S>, service: S, action: () -> R): R {
    Disposer.newDisposable().use {
      replaceService(aClass, service, it)
      return action()
    }
  }

  init {
    AutoImportProjectTracker.enableAutoReloadInTests(testDisposable)
    project.replaceService(ExternalSystemProjectTrackerSettings::class.java, AutoImportProjectTrackerSettings(), testDisposable)
    project.replaceService(ExternalSystemProjectTracker::class.java, AutoImportProjectTracker(project), testDisposable)
  }

  internal fun tearDown() {
    runAll(
      { Disposer.dispose(testDisposable) },
      { ExternalSystemProgressNotificationManagerImpl.assertListenersReleased() },
      { ExternalSystemProgressNotificationManagerImpl.cleanupListeners() },
    )
  }

  fun withProjectTracker(
    state: Pair<AutoImportProjectTracker.State, AutoImportProjectTrackerSettings.State> =
      AutoImportProjectTracker.State() to AutoImportProjectTrackerSettings.State(),
    test: (Disposable) -> Unit,
  ): Pair<AutoImportProjectTracker.State, AutoImportProjectTrackerSettings.State> {
    return project.replaceService(ExternalSystemProjectTrackerSettings::class.java, AutoImportProjectTrackerSettings()) {
      project.replaceService(ExternalSystemProjectTracker::class.java, AutoImportProjectTracker(project)) {
        loadState(state)
        initialize()
        Disposer.newDisposable().use {
          test(it)
          getState()
        }
      }
    }
  }

  fun testProjectTrackerState(
    projectAware: MockProjectAware,
    state: Pair<AutoImportProjectTracker.State, AutoImportProjectTrackerSettings.State> =
      AutoImportProjectTracker.State() to AutoImportProjectTrackerSettings.State(),
    test: SimpleTestBench.() -> Unit,
  ): Pair<AutoImportProjectTracker.State, AutoImportProjectTrackerSettings.State> {
    return withProjectTracker(state) {
      register(projectAware, parentDisposable = it)
      SimpleTestBench(projectAware).test()
    }
  }

  fun test(relativePath: String = SETTINGS_FILE, test: SimpleTestBench.(VirtualFile) -> Unit) {
    if (parallel) {
      testInParallel(relativePath, test)
    }
    else {
      testOnce(relativePath, test)
    }
  }

  private fun testInParallel(relativePath: String, test: SimpleTestBench.(VirtualFile) -> Unit) = testOnce(relativePath) { settingsFile ->
    Disposer.newDisposable().use { disposable ->

      AutoImportProjectTracker.enableAsyncAutoReloadInTests(disposable)
      AutoImportProjectTracker.setMergingTimeSpan(MERING_SPAN.milliseconds, disposable)
      AutoImportProjectTracker.setAutoReloadDelay(AUTO_RELOAD_DELAY.milliseconds, disposable)

      repeat(TEST_ATTEMPTS) {
        test(settingsFile)
      }
    }
  }

  private fun testOnce(relativePath: String, test: SimpleTestBench.(VirtualFile) -> Unit) {
    withProjectTracker {
      val projectAware = mockProjectAware()

      register(projectAware, parentDisposable = it)

      SimpleTestBench(projectAware).apply {
        assertStateAndReset(
          numReload = 1,
          numSettingsAccess = 2,
          notified = false,
          numSubscribing = 2,
          numUnsubscribing = 0,
          autoReloadType = SELECTIVE,
          event = "project is registered without cache"
        )

        val settingsFile = createSettingsVirtualFile(relativePath)
        assertStateAndReset(numReload = 0, numSettingsAccess = 1, notified = false, event = "empty settings files registered")

        test(settingsFile)
      }
    }
  }

  fun createCustomCrcCalculator(additionalIsIgnoredTokenCheck: (CharSequence) -> Boolean) {
    val crcCalculator = object: AbstractCrcCalculator() {
      override fun isApplicable(systemId: ProjectSystemId, file: VirtualFile): Boolean = true
      override fun isIgnoredToken(tokenType: IElementType, tokenText: CharSequence, parserDefinition: ParserDefinition): Boolean {
        val ignoredTokens = TokenSet.orSet(parserDefinition.commentTokens, parserDefinition.whitespaceTokens)
        return ignoredTokens.contains(tokenType) || additionalIsIgnoredTokenCheck(tokenText)
      }
    }
    ExtensionTestUtil.maskExtensions(ExternalSystemCrcCalculator.EP_NAME, listOf(crcCalculator), testDisposable)
  }

  fun mockProjectAware(projectId: ExternalSystemProjectId = ExternalSystemProjectId(ProjectSystemId("External System"), projectPath)) =
    MockProjectAware(projectId, project, testDisposable)

  inner class SimpleTestBench(val projectAware: MockProjectAware) {

    fun markDirty() = markDirty(projectAware.projectId)

    fun forceReloadProject() = projectAware.forceReloadProject()

    fun registerProjectAware() = register(projectAware)

    fun removeProjectAware() = remove(projectAware.projectId)

    fun registerSettingsFile(file: VirtualFile) = projectAware.registerSettingsFile(file)

    fun registerSettingsFile(relativePath: String) = projectAware.registerSettingsFile(projectNioPath.getResolvedPath(relativePath))

    fun ignoreSettingsFileWhen(file: VirtualFile, condition: (ExternalSystemSettingsFilesModificationContext) -> Boolean) =
      projectAware.ignoreSettingsFileWhen(file, condition)

    fun ignoreSettingsFileWhen(relativePath: String, condition: (ExternalSystemSettingsFilesModificationContext) -> Boolean) =
      projectAware.ignoreSettingsFileWhen(projectNioPath.getResolvedPath(relativePath), condition)

    fun whenReloadStarted(parentDisposable: Disposable, action: () -> Unit) =
      projectAware.startReloadEventDispatcher.whenEventHappened(parentDisposable, action)

    fun whenReloadStarted(times: Int, action: () -> Unit) =
      projectAware.startReloadEventDispatcher.whenEventHappened(times, action)

    fun onceWhenReloadStarted(action: () -> Unit) =
      projectAware.startReloadEventDispatcher.onceWhenEventHappened(action)

    fun whenReloading(parentDisposable: Disposable, action: (ExternalSystemProjectReloadContext) -> Unit) =
      projectAware.reloadEventDispatcher.whenEventHappened(parentDisposable, action)

    fun whenReloading(times: Int, action: (ExternalSystemProjectReloadContext) -> Unit) =
      projectAware.reloadEventDispatcher.whenEventHappened(times, action)

    fun onceWhenReloading(action: (ExternalSystemProjectReloadContext) -> Unit) =
      projectAware.reloadEventDispatcher.onceWhenEventHappened(action)

    fun whenReloadFinished(parentDisposable: Disposable, action: (ExternalSystemRefreshStatus) -> Unit) =
      projectAware.finishReloadEventDispatcher.whenEventHappened(parentDisposable, action)

    fun whenReloadFinished(times: Int, action: (ExternalSystemRefreshStatus) -> Unit) =
      projectAware.finishReloadEventDispatcher.whenEventHappened(times, action)

    fun onceWhenReloadFinished(action: (ExternalSystemRefreshStatus) -> Unit) =
      projectAware.finishReloadEventDispatcher.onceWhenEventHappened(action)

    fun setReloadStatus(status: ExternalSystemRefreshStatus) = projectAware.reloadStatus.set(status)

    fun setReloadCollisionPassType(type: ReloadCollisionPassType) = projectAware.reloadCollisionPassType.set(type)

    fun setModificationTypeAdjustingRule(rule: (path: String, type: ExternalSystemModificationType) -> ExternalSystemModificationType) =
      projectAware.modificationTypeAdjustingRule.set(rule)

    fun createSettingsVirtualFile(relativePath: String): VirtualFile {
      registerSettingsFile(relativePath)
      return createFile(relativePath)
    }

    fun withLinkedProject(name: String, relativePath: String, test: SimpleTestBench.(VirtualFile) -> Unit) {
      val projectId = ExternalSystemProjectId(projectAware.projectId.systemId, "$projectPath/$name")
      val projectAware = mockProjectAware(projectId)
      Disposer.newDisposable().use {
        val file = findOrCreateFile("$name/$relativePath")
        projectAware.registerSettingsFile(file)
        register(projectAware, parentDisposable = it)
        SimpleTestBench(projectAware).test(file)
      }
    }

    fun assertStateAndReset(
      autoReloadType: AutoReloadType? = null,
      numReload: Int,
      numSettingsAccess: Int? = null,
      numSubscribing: Int? = null,
      numUnsubscribing: Int? = null,
      notified: Boolean,
      event: String,
    ) {
      assertStateAndReset(
        projectAware,
        autoReloadType,
        numReload, numSettingsAccess, numSubscribing, numUnsubscribing,
        notified,
        activated = null,
        event
      )
    }

    fun waitForAllProjectActivities(action: () -> Unit) {
      projectAware.waitForAllProjectActivities(action)
    }
  }

  fun testWithDummyExternalSystem(
    autoImportAwareCondition: Ref<Boolean>? = null,
    test: DummyExternalSystemTestBench.(VirtualFile) -> Unit,
  ) {
    val externalSystemManagers = ExternalSystemManager.EP_NAME.extensionList + TestExternalSystemManager(project)
    ExtensionTestUtil.maskExtensions(ExternalSystemManager.EP_NAME, externalSystemManagers, testDisposable)
    withProjectTracker {
      val systemId = ProjectSystemId("External System")
      val projectId = ExternalSystemProjectId(systemId, projectPath)
      val autoImportAware = object : ExternalSystemAutoImportAware {
        override fun getAffectedExternalProjectPath(changedFileOrDirPath: String, project: Project): String {
          return projectNioPath.getResolvedPath(SETTINGS_FILE).toCanonicalPath()
        }

        override fun isApplicable(resolverPolicy: ProjectResolverPolicy?): Boolean {
          return autoImportAwareCondition == null || autoImportAwareCondition.get()
        }
      }
      val file = findOrCreateFile(SETTINGS_FILE)
      val projectAware = ProjectAwareWrapper(ProjectAware(project, projectId, autoImportAware), it)
      register(projectAware, parentDisposable = it)
      DummyExternalSystemTestBench(projectAware).apply {
        assertStateAndReset(
          numReload = 1,
          numReloadStarted = 1,
          numReloadFinished = 1,
          event = "register project without cache"
        )

        test(file)
      }
    }
  }

  inner class DummyExternalSystemTestBench(
    private val projectAware: ProjectAwareWrapper,
  ) {

    fun assertStateAndReset(
      numReload: Int,
      numReloadStarted: Int? = null,
      numReloadFinished: Int? = null,
      numSubscribing: Int? = null,
      numUnsubscribing: Int? = null,
      autoReloadType: AutoReloadType? = null,
      event: String,
    ) {
      assertProjectTrackerSettings(projectAware.projectId, autoReloadType, event)

      assertCountEventAndReset(projectAware.projectId, numReload, projectAware.reloadCounter, "project reload", event)
      assertCountEventAndReset(projectAware.projectId, numReloadStarted, projectAware.startReloadCounter, "project before reload", event)
      assertCountEventAndReset(projectAware.projectId, numReloadFinished, projectAware.finishReloadCounter, "project after reload", event)
      assertCountEventAndReset(projectAware.projectId, numSubscribing, projectAware.subscribeCounter, "subscribe", event)
      assertCountEventAndReset(projectAware.projectId, numUnsubscribing, projectAware.unsubscribeCounter, "unsubscribe", event)
    }
  }

}

const val SAMPLE_TEXT = "println 'hello'"

const val SETTINGS_FILE = "settings.groovy"

const val MERING_SPAN = 10L //ms
const val AUTO_RELOAD_DELAY = 100L //ms
const val TEST_ATTEMPTS = 10