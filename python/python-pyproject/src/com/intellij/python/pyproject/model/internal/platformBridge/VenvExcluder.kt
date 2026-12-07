package com.intellij.python.pyproject.model.internal.platformBridge

import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.FileIndexFacade
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.AsyncFileListener
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ExcludeUrlEntity
import com.intellij.platform.workspace.jps.entities.contentRoot
import com.intellij.platform.workspace.storage.entities
import com.intellij.python.pyproject.model.evolution.interpreterEnvironmentHomeOf
import com.intellij.python.pyproject.model.internal.PyProjectScopeService
import com.intellij.python.sdk.backend.interpreterOwnerProjectDir
import com.intellij.workspaceModel.ide.toPath
import com.jetbrains.python.venvReader.VirtualEnvReader.Companion.DEFAULT_VIRTUALENV_DIRNAME
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Excludes each virtual environment from [project] as soon as it appears in the index: a [DEFAULT_VIRTUALENV_DIRNAME]
 * directory at any depth, and a direct child of a content root that has a [PYVENV_CFG] file. A content root itself stays
 * included. When such a directory is deleted, its exclusion goes too, see [dropDeletedEnvExclusions]. Call it only once.
 */
internal suspend fun startVenvExclusion(project: Project) {
  VirtualFileManager.getInstance().addAsyncFileListener(project.service<PyProjectScopeService>().scope) { events ->
    val created = events.any { it is VFileCreateEvent || it is VFileMoveEvent }
    // Read before the deletion: after it, the directory has no children to tell an environment by.
    val deletedEnvUrls = events.mapNotNull { event -> (event as? VFileDeleteEvent)?.file?.takeIf { it.isEnvironmentDir() }?.url }
    if (!created && deletedEnvUrls.isEmpty()) {
      null
    }
    else {
      object : AsyncFileListener.ChangeApplier {
        override fun afterVfsChange() {
          if (created) excludeEnvs(project)
          if (deletedEnvUrls.isNotEmpty()) dropDeletedEnvExclusions(project, deletedEnvUrls.toSet())
        }
      }
    }
  }
  excludeEnvs(project).join()
}

/** Whether this is a directory that [excludeEnvs] excludes by its name or by its [PYVENV_CFG] file. */
private fun VirtualFile.isEnvironmentDir(): Boolean =
  isDirectory && (name == DEFAULT_VIRTUALENV_DIRNAME || findChild(PYVENV_CFG)?.isDirectory == false)

/**
 * Removes the exclusions of the deleted environment directories at [urls]. The environment of the interpreter of a
 * module keeps its exclusion: the interpreter names that directory, and a recreate of the environment makes it again
 * there. A directory that the user excluded and that is no environment is not in [urls].
 */
private fun dropDeletedEnvExclusions(project: Project, urls: Set<String>): Job =
  project.service<PyProjectScopeService>().scope.launch(Dispatchers.Default) {
    val projectDir = project.interpreterOwnerProjectDir
    project.workspaceModel.update("Remove the exclusions of deleted Python environments") { storage ->
      storage.entities<ExcludeUrlEntity>()
        .filter { it.url.url in urls }
        .filterNot { exclusion ->
          val module = exclusion.contentRoot?.module ?: return@filterNot false
          projectDir != null && interpreterEnvironmentHomeOf(module, projectDir) == exclusion.url.toPath()
        }
        .toList()
        .forEach(storage::removeEntity)
    }
  }

private fun excludeEnvs(project: Project): Job =
  project.service<PyProjectScopeService>().scope.launch(Dispatchers.Default) {
    mutex.withLock {
      val (namedVenvs, markedVenvs) = readAction {
        val scope = GlobalSearchScope.allScope(project)
        val named = FilenameIndex.getVirtualFilesByName(DEFAULT_VIRTUALENV_DIRNAME, scope).toSet()
        val marked = FilenameIndex.getVirtualFilesByName(PYVENV_CFG, scope).filter { !it.isDirectory }.mapNotNull { it.parent }.toSet()
        named to marked - named
      }
      for (venvToExclude in namedVenvs + markedVenvs) {
        val module = readAction { FileIndexFacade.getInstance(project).getModuleForFile(venvToExclude) } ?: continue
        val rootManager = ModuleRootManager.getInstance(module)
        if (venvToExclude !in rootManager.excludeRoots) {
          edtWriteAction {
            val model = rootManager.modifiableModel
            val currentRoot = model.contentEntries.firstOrNull { entry ->
              val root = entry.file ?: return@firstOrNull false
              if (venvToExclude in namedVenvs) VfsUtilCore.isAncestor(root, venvToExclude, true) else venvToExclude.parent == root
            }
            if (currentRoot != null) {
              currentRoot.addExcludeFolder(venvToExclude)
              model.commit()
            }else {
              model.dispose()
            }
          }
        }
      }
    }
  }

private val mutex = Mutex()

/** The marker file of a virtual environment, see PEP 405. */
private const val PYVENV_CFG = "pyvenv.cfg"
