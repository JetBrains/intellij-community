// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.recentFiles.backend

import com.intellij.ide.plugins.DynamicPluginListener
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.plugins.cl.PluginAwareClassLoader
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.recentFiles.frontend.model.FrontendRecentFilesModel
import com.intellij.platform.recentFiles.shared.FileChangeKind
import com.intellij.platform.recentFiles.shared.LocalRecentFilesEvent
import com.intellij.platform.recentFiles.shared.RecentFileEventsModel
import com.intellij.platform.recentFiles.shared.RecentFileKind
import com.intellij.platform.recentFiles.shared.RecentFilesModel
import com.intellij.platform.recentFiles.shared.forgetFilesOfUnloadingPlugins
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ref.GCUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.lang.ref.WeakReference
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The replayed events of [RecentFileEventsModel] and the lists of the recent files models must keep no file of an unloaded plugin.
 */
@TestApplication
class RecentFileEventsModelPluginUnloadTest {
  private val projectFixture = projectFixture()
  private val project by projectFixture

  @Test
  fun `a removal of a file of an unloading plugin does not stay in the replayed events`() = runBlocking {
    val classLoaderRef = emitRemovalOfPluginFile(project, PluginAwareClassLoader.UNLOAD_IN_PROGRESS) {}

    assertCollected(classLoaderRef)
  }

  @Test
  fun `the reset after a plugin unload drops the replayed events`() = runBlocking {
    val classLoaderRef = emitRemovalOfPluginFile(project, PluginAwareClassLoader.ACTIVE) {
      // RecentFilesPluginUnloadListener does this for each open project after a plugin unload
      RecentFileEventsModel.getInstance(project).resetReplayedEvents()
    }

    assertCollected(classLoaderRef)
  }

  @Test
  fun `a plugin unload removes a file of the plugin from the recent files lists`() = runBlocking {
    val classLoaderRef = coroutineScope {
      val subscriptions = startModelSynchronization(project)
      try {
        addPluginFileAndUnloadPlugin(project)
      }
      finally {
        subscriptions.forEach(Job::cancel)
      }
    }

    assertCollected(classLoaderRef)
  }

  @Test
  fun `an event that adds a file of an unloading plugin after the unload does not put the file back`() = runBlocking {
    val classLoaderRef = coroutineScope {
      val subscriptions = startModelSynchronization(project)
      try {
        addPluginFileAndUnloadPlugin(project, addAgainAfterUnload = true)
      }
      finally {
        subscriptions.forEach(Job::cancel)
      }
    }

    assertCollected(classLoaderRef)
  }
}

/**
 * Emits the removal of a file of a test plugin, waits until the last flow gets the event, and then runs [afterRemoval].
 * The class loader of the plugin stays only in the returned reference, so that the caller can check its collection.
 */
private suspend fun emitRemovalOfPluginFile(
  project: Project,
  classLoaderState: Int,
  afterRemoval: () -> Unit,
): WeakReference<ClassLoader> {
  val classLoader = TestPluginAwareClassLoader(classLoaderState)
  val file = classLoader.loadPluginFileClass().getDeclaredConstructor().newInstance() as VirtualFile
  val model = RecentFileEventsModel.getInstance(project)
  withTimeout(10.seconds) {
    val lastFlowGotEvent = launch(start = CoroutineStart.UNDISPATCHED) {
      model.getRecentFiles(RecentFileKind.entries.last()).first { event ->
        event is LocalRecentFilesEvent.ItemsRemoved && event.batch.contains(file)
      }
    }
    model.scheduleApplyChanges(FileChangeKind.REMOVED, listOf(file))
    lastFlowGotEvent.join()
  }
  afterRemoval()
  return WeakReference(classLoader)
}

/**
 * Opens a file of a test plugin, waits until both recent files models list it, and then unloads the plugin as the listeners do.
 * A recently opened file stays in the lists after its editor closes, so only the unload can remove it.
 * The class loader is active while the models add the file, as the class loader of an open editor is. The unload then
 * changes its state and publishes [DynamicPluginListener.beforePluginUnload], so the type presentation service drops
 * the class of the file from its cache, as it does at a real unload (IJPL-258491).
 *
 * With [addAgainAfterUnload], an event of [RecentFileEventsModel] adds the file again after the unload, as a late event of
 * an editor that the unload closed does. An event of a file of no plugin follows it. The check waits until both models
 * list that file, so both models got the late event before the check.
 */
private suspend fun addPluginFileAndUnloadPlugin(project: Project, addAgainAfterUnload: Boolean = false): WeakReference<ClassLoader> {
  val classLoader = TestPluginAwareClassLoader(PluginAwareClassLoader.ACTIVE)
  val file = classLoader.loadPluginFileClass().getDeclaredConstructor().newInstance() as VirtualFile
  val frontendModel = FrontendRecentFilesModel.getInstance(project)
  val backendModel = RecentFilesModel.getInstance(project)
  frontendModel.applyFrontendChanges(RecentFileKind.RECENTLY_OPENED, listOf(file), FileChangeKind.ADDED)
  frontendModel.applyFrontendChanges(RecentFileKind.RECENTLY_OPENED_UNPINNED, listOf(file), FileChangeKind.ADDED)
  val openedKinds = listOf(RecentFileKind.RECENTLY_OPENED, RecentFileKind.RECENTLY_OPENED_UNPINNED)
  waitUntil {
    openedKinds.all { kind -> frontendFiles(project, kind).contains(file) && backendModel.getFilesByKind(kind).contains(file) }
  }

  classLoader.classLoaderState = PluginAwareClassLoader.UNLOAD_IN_PROGRESS
  withContext(Dispatchers.EDT) {
    ApplicationManager.getApplication().messageBus.syncPublisher(DynamicPluginListener.TOPIC)
      .beforePluginUnload(classLoader.ideaPluginDescriptor(), false)
  }
  // RecentFilesPluginUnloadListener and FrontendRecentFilesPluginUnloadListener do this for each open project
  forgetFilesOfUnloadingPlugins(project)
  frontendModel.removeFilesOfUnloadingPlugins()

  if (addAgainAfterUnload) {
    val laterFile = LightVirtualFile("later.txt", "content")
    val eventsModel = RecentFileEventsModel.getInstance(project)
    eventsModel.scheduleApplyChanges(FileChangeKind.ADDED, listOf(file))
    eventsModel.scheduleApplyChanges(FileChangeKind.ADDED, listOf(laterFile))
    waitUntil {
      openedKinds.all { kind -> frontendFiles(project, kind).contains(laterFile) && backendModel.getFilesByKind(kind).contains(laterFile) }
    }
  }

  for (kind in RecentFileKind.entries) {
    assertFalse(frontendFiles(project, kind).contains(file), "The frontend list $kind keeps the file")
    assertFalse(backendModel.getFilesByKind(kind).contains(file), "The backend list $kind keeps the file")
  }
  return WeakReference(classLoader)
}

private fun CoroutineScope.startModelSynchronization(project: Project): List<Job> {
  val backendModel = RecentFilesModel.getInstance(project)
  val frontendModel = FrontendRecentFilesModel.getInstance(project)
  return RecentFileKind.entries.flatMap { kind ->
    listOf(
      launch { backendModel.subscribeToRecentFileEvents(kind) },
      launch { frontendModel.subscribeToBackendRecentFilesUpdates(kind) },
    )
  }
}

private suspend fun frontendFiles(project: Project, kind: RecentFileKind): List<VirtualFile> {
  return withContext(Dispatchers.EDT) {
    FrontendRecentFilesModel.getInstance(project).getRecentFiles(kind).mapNotNull { it.virtualFile }
  }
}

private suspend fun waitUntil(condition: suspend () -> Boolean) {
  withTimeout(10.seconds) {
    while (!condition()) {
      delay(50.milliseconds)
    }
  }
}

/**
 * Another collector of the model, for example the synchronizer of the recent files list, can get the event later.
 * So the check collects the garbage until the class loader is gone or the timeout ends.
 */
private suspend fun assertCollected(classLoaderRef: WeakReference<ClassLoader>) {
  val deadline = System.nanoTime() + 10.seconds.inWholeNanoseconds
  while (classLoaderRef.get() != null && System.nanoTime() < deadline) {
    GCUtil.tryGcSoftlyReachableObjects { classLoaderRef.get() == null }
    delay(10.milliseconds)
  }
  assertNull(classLoaderRef.get(), "The recent files models keep a file of an unloaded plugin")
}

internal class PluginVirtualFile : LightVirtualFile("plugin.txt", "content")

private class TestPluginAwareClassLoader(@Volatile var classLoaderState: Int) :
  ClassLoader(RecentFileEventsModelPluginUnloadTest::class.java.classLoader), PluginAwareClassLoader {

  private val pluginId = PluginId.getId("test.recent.files.plugin")
  private val descriptor = DefaultPluginDescriptor(pluginId, this)

  @Suppress("RAW_SCOPE_CREATION")
  private val coroutineScope = CoroutineScope(Job())

  /** A descriptor of the test plugin for a [DynamicPluginListener]: the id and the class loader of this plugin. */
  fun ideaPluginDescriptor(): IdeaPluginDescriptor {
    val core = PluginManagerCore.getPlugin(PluginManagerCore.CORE_ID)!!
    val classLoader = this
    val id = pluginId
    return object : IdeaPluginDescriptor by core {
      override fun getPluginId(): PluginId = id
      override fun getPluginClassLoader(): ClassLoader = classLoader
    }
  }

  fun loadPluginFileClass(): Class<*> {
    return loadClassInsideSelf(PluginVirtualFile::class.java.name) ?: error("Cannot load ${PluginVirtualFile::class.java.name}")
  }

  override fun getPluginDescriptor(): PluginDescriptor = descriptor
  override fun getPluginId(): PluginId = pluginId
  override fun getModuleId(): String? = null
  override fun getEdtTime(): Long = 0
  override fun getBackgroundTime(): Long = 0
  override fun getLoadedClassCount(): Long = 1
  override fun getFiles(): Collection<Path> = emptyList()
  override fun getState(): Int = classLoaderState
  override fun getPackagePrefix(): String? = null
  override fun getPluginCoroutineScope(): CoroutineScope = coroutineScope
  override fun tryLoadingClass(name: String, forceLoadFromSubPluginClassloader: Boolean): Class<*>? = loadClassInsideSelf(name)

  override fun loadClassInsideSelf(name: String): Class<*>? {
    findLoadedClass(name)?.let { return it }
    if (name != PluginVirtualFile::class.java.name) return null

    val resourceName = name.replace('.', '/') + ".class"
    val bytes = requireNotNull(parent.getResourceAsStream(resourceName)) { "Cannot find $resourceName" }.use { it.readBytes() }
    return defineClass(name, bytes, 0, bytes.size)
  }
}
