// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.codeWithMe.ClientId
import com.intellij.codeWithMe.asContextElement
import com.intellij.diagnostic.PluginException
import com.intellij.ide.IdeBundle
import com.intellij.ide.SaveAndSyncHandler
import com.intellij.ide.impl.runUnderModalProgressIfIsEdt
import com.intellij.idea.AppMode
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.components.ComponentManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.State
import com.intellij.openapi.components.StateStorageChooserEx
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.impl.stores.IComponentStore
import com.intellij.openapi.components.impl.stores.stateStore
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.getOpenedProjects
import com.intellij.openapi.project.impl.shared.SharedConfigFolderUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.ManagingFS
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.util.PlatformUtils
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.system.OS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.CalledInAny
import org.jetbrains.annotations.TestOnly
import java.nio.file.Path
import java.util.concurrent.CancellationException
import kotlin.time.Duration.Companion.nanoseconds

private val LOG: Logger
  get() = Logger.getInstance("#com.intellij.openapi.components.impl.stores.StoreUtil")

/**
 * Only for Java clients; Kotlin clients should use corresponding package-level suspending functions.
 */
@ApiStatus.Obsolete
@Suppress("DEPRECATION")
object StoreUtil {
  /**
   * Don't use this method in tests, instead directly save using state store.
   */
  @JvmOverloads
  @JvmStatic
  @CalledInAny
  fun saveSettings(componentManager: ComponentManager, forceSavingAllSettings: Boolean = false) {
    SaveAndSyncHandler.getInstance().withDisabledAutoSaveBlocking {
      runUnderModalProgressIfIsEdt {
        com.intellij.configurationStore.saveSettings(componentManager, forceSavingAllSettings)
      }
    }
  }

  @JvmStatic
  @CalledInAny
  @Internal
  @TestOnly
  fun reloadChangedSettings(componentManager: ComponentManager, changedFileSpecs: List<String>, deletedFileSpecs: List<String>) {
    if (changedFileSpecs.isEmpty() && deletedFileSpecs.isEmpty()) {
      return
    }

    runBlockingMaybeCancellable {
      SharedConfigFolderUtil.reloadComponents(
        changedFileSpecs = changedFileSpecs.toSet(),
        deletedFileSpecs = deletedFileSpecs.toSet(),
        componentStore = componentManager.stateStore,
      )
    }
  }

  /**
   * Save all unsaved documents and project settings. Must be called from EDT.
   * Use with care because it blocks EDT. Any new usage should be reviewed.
   */
  @RequiresEdt
  @JvmStatic
  fun saveDocumentsAndProjectSettings(project: Project) {
    SaveAndSyncHandler.getInstance().withDisabledAutoSaveBlocking {
      FileDocumentManager.getInstance().saveAllDocuments()
      runWithModalProgressBlocking(project, IdeBundle.message("progress.saving.project", project.name)) {
        com.intellij.configurationStore.saveSettings(project)
      }
    }
  }

  /**
   * Save all unsaved documents, project and application settings. Must be called from EDT.
   * Use with care because it blocks EDT. Any new usage should be reviewed.
   *
   * @param forceSavingAllSettings if `true` [Storage.useSaveThreshold] attribute will be ignored and settings of all components will be saved
   */
  @RequiresEdt
  @JvmStatic
  @Internal
  fun saveDocumentsAndProjectsAndApp(forceSavingAllSettings: Boolean) {
    SaveAndSyncHandler.getInstance().withDisabledAutoSaveBlocking {
      FileDocumentManager.getInstance().saveAllDocuments()
      runWithModalProgressBlocking(ModalTaskOwner.guess(), "") {
        saveProjectsAndApp(forceSavingAllSettings)
      }
    }
  }
}

suspend fun saveSettings(componentManager: ComponentManager, forceSavingAllSettings: Boolean = false): Boolean {
  val storeReloadManager = if (componentManager is Project) componentManager.serviceAsync<StoreReloadManager>() else null
  if (storeReloadManager != null) {
    storeReloadManager.reloadChangedStorageFiles()
    storeReloadManager.blockReloadingProjectOnExternalChanges()
  }
  try {
    // force local ClientId: settings are not saved on disk under a remote ClientId
    withContext(ClientId.localId.asContextElement()) {
      componentManager.stateStore.save(forceSavingAllSettings)
    }
    return true
  }
  catch (e: UnresolvedReadOnlyFilesException) {
    LOG.info(e)
  }
  catch (e: CancellationException) {
    throw e
  }
  catch (e: Throwable) {
    LOG.error("Save settings failed, please restart application", e)
  }
  finally {
    storeReloadManager?.unblockReloadingProjectOnExternalChanges()
  }
  return false
}

fun <T> getStateSpec(persistentStateComponent: PersistentStateComponent<T>): State {
  return getStateSpecOrError(persistentStateComponent.javaClass)
}

fun getStateSpecOrError(componentClass: Class<out PersistentStateComponent<*>>): State {
  return getStateSpec(componentClass)
         ?: throw PluginException.createByClass("No @State annotation found in $componentClass", null, componentClass)
}

fun getStateSpec(originalClass: Class<*>): State? {
  var aClass = originalClass
  while (true) {
    aClass.getAnnotation(State::class.java)?.let {
      return it
    }

    aClass = aClass.superclass ?: break
  }
  return null
}

/**
 * @param os the OS of the machine that holds the settings files
 */
@Internal
fun getStorageSpecGenericImpl(stateSpec: State, componentClass: Class<*>, os: OS = OS.CURRENT): List<Storage> {
  val storages = mutableListOf<Storage>()
  for (storage in stateSpec.storages) {
    if (storage.roamingType == RoamingType.PER_OS) {
      storages.add(StorageImpl.copyWithNewValue(storage, getOsDependentStorage(storage.value, os)))
      storages.add(StorageImpl.deprecatedCopy(storage))
    }
    else {
      storages.add(storage)
    }
  }

  if (storages.size == 1 || StateStorageChooserEx::class.java.isAssignableFrom(componentClass)) {
    return storages
  }

  if (storages.isEmpty()) {
    if (stateSpec.defaultStateAsResource) {
      return emptyList()
    }
    throw AssertionError("No storage specified for ${componentClass.name}")
  }

  return sortStoragesByDeprecated(storages)
}

/**
 * Returns the path to the storage file for the given [PersistentStateComponent].
 * The storage file is defined by [Storage.value] of the [State] annotation, and is located under the APP_CONFIG directory.
 *
 * Returns `null` if there is no [State] or [Storage] annotation on the given class.
 *
 * *NB*: Don't use this method without a strict reason: the storage location is an implementation detail.
 */
@Internal
fun getPersistentStateComponentStorageLocation(clazz: Class<*>): Path? {
  return getDefaultStoragePathSpec(clazz)?.let { fileSpec ->
    ApplicationManager.getApplication().getService(IComponentStore::class.java).storageManager.expandMacro(fileSpec)
  }
}

/**
 * Returns the default storage file specification for the given [PersistentStateComponent] as defined by [Storage.value]
 */
fun getDefaultStoragePathSpec(clazz: Class<*>): String? = getStateSpec(clazz)?.let { getDefaultStoragePathSpec(it) }

fun getDefaultStoragePathSpec(state: State): String? {
  val storage = state.storages.find { !it.deprecated }
  return storage?.let { getStoragePathSpec(storage) }
}

private fun getStoragePathSpec(storage: Storage): String {
  @Suppress("DEPRECATION", "removal")
  val pathSpec = storage.value.ifEmpty { storage.file }
  return if (storage.roamingType == RoamingType.PER_OS) getOsDependentStorage(pathSpec) else pathSpec
}

@Internal
@JvmOverloads
fun getOsDependentStorage(storagePathSpec: String, os: OS = OS.CURRENT): String = "${getPerOsSettingsStorageFolderName(os)}/${storagePathSpec}"

/**
 * Returns the name of the per-OS settings folder that an IDE uses on a machine with [os].
 */
@Internal
@JvmOverloads
fun getPerOsSettingsStorageFolderName(os: OS = OS.CURRENT): String = when (os) {
  OS.macOS -> "mac"
  OS.Windows -> "windows"
  OS.Linux -> "linux"
  OS.FreeBSD -> "freebsd"
  OS.OHOS, OS.Other -> "unix"
}

/**
 * File names that are stored inside the options directory but may arrive with an environment-specific
 * subdirectory prefix (e.g. "WSL-Ubuntu/jdk.table.xml"). Despite containing a path separator, they
 * still need the "options/" prefix — unlike schema files which already carry their full relative path.
 *
 * Note: an identical set exists privately in OptionsDirectoryProcessor (intellij.java.compiler.impl),
 * kept separate to avoid a cross-module dependency.
 */
private val ENVIRONMENT_SPECIFIC_OPTIONS_FILENAMES = setOf("jdk.table.xml", "applicationLibraries.xml")

/**
 * Converts fileSpec passed to [StreamProvider]'s methods to a relative path from the root config directory.
 */
@Internal
fun getFileRelativeToRootConfig(fileSpecPassedToProvider: String): String =
// For PersistentStateComponents the fileSpec is passed without the 'options' folder, e.g. 'editor.xml' or 'mac/keymaps.xml'
  // OTOH for schemas it is passed together with the containing folder, e.g. 'keymaps/my_keymap.xml'
  if (!fileSpecPassedToProvider.contains("/")
      || fileSpecPassedToProvider.startsWith(getPerOsSettingsStorageFolderName() + "/")
      || ENVIRONMENT_SPECIFIC_OPTIONS_FILENAMES.any { fileSpecPassedToProvider.endsWith("/$it") }) {
    "${PathManager.OPTIONS_DIRECTORY}/${fileSpecPassedToProvider}"
  }
  else fileSpecPassedToProvider

/**
 * @param forceSavingAllSettings Whether to force save non-roamable component configuration.
 */
suspend fun saveProjectsAndApp(forceSavingAllSettings: Boolean, onlyProject: Project? = null) {
  val start = System.nanoTime()

  coroutineScope {
    val saveAppJob = launch {
      saveSettings(ApplicationManager.getApplication(), forceSavingAllSettings)
    }
    val projects = if (onlyProject != null) sequenceOf(onlyProject) else getOpenedProjects()
    for (project in projects) {
      launch {
        withBackgroundProgress(project, IdeBundle.message("progress.saving.project", project.name)) {
          saveSettings(project, forceSavingAllSettings)
          saveAppJob.join()
        }
      }
    }
  }
  //flush pending IO tasks, if any:
  ManagingFS.getInstance().flushPendingUpdates()

  val duration = (System.nanoTime() - start).nanoseconds.inWholeMilliseconds
  if (duration > 1000 || LOG.isDebugEnabled) {
    LOG.info("saveProjectsAndApp took ${duration} ms")
  }
}

inline fun runInAllowSaveMode(isSaveAllowed: Boolean = true, task: () -> Unit) {
  val app = ApplicationManagerEx.getApplicationEx()
  if (isSaveAllowed == app.isSaveAllowed) {
    task()
    return
  }

  app.isSaveAllowed = isSaveAllowed
  try {
    task()
  }
  finally {
    app.isSaveAllowed = !isSaveAllowed
  }
}

@RequiresEdt
@Internal
fun forPoorJavaClientOnlySaveProjectIndEdtDoNotUseThisMethod(project: Project, forceSavingAllSettings: Boolean = false) {
  SaveAndSyncHandler.getInstance().withDisabledAutoSaveBlocking {
    runWithModalProgressBlocking(project, IdeBundle.message("progress.saving.project", project.name)) {
      saveSettings(project, forceSavingAllSettings = forceSavingAllSettings)
    }
  }
}

/**
 * This is a temporary workaround for non-reactive settings in RD/CWM.
 * If you modify settings from an action (not from the settings dialog),
 * you can call this method to synchronize changed settings in Remote Development
 * and CodeWithMe.
 */
@Internal
fun saveSettingsForRemoteDevelopment(scope: CoroutineScope, componentManager: ComponentManager) {
  if (!AppMode.isRemoteDevHost() && !PlatformUtils.isJetBrainsClient())
    return

  scope.launch {
    // Don't replace with `saveSettings()`, it can't save under a remote clientId
    componentManager.stateStore.save(forceSavingAllSettings = true)
  }
}

@Internal
class UnresolvedReadOnlyFilesException(val files: List<VirtualFile>) : RuntimeException()
