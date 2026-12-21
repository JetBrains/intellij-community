package com.intellij.driver.sdk.remoteDev

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.client.service
import com.intellij.driver.client.utility
import com.intellij.driver.sdk.FileEditorManager
import com.intellij.driver.sdk.Project
import com.intellij.driver.sdk.VirtualFile
import com.intellij.driver.sdk.findCurrentEditorFile
import com.intellij.driver.sdk.openEditor
import com.intellij.driver.sdk.singleProject
import com.intellij.driver.sdk.waitNotNull
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/**
 * Returns `true` until the process advances from light to frontend mode. Unlike `Project.isRdLightFrontend`, this value
 * becomes `false` after the upgrade.
 */
fun Driver.isLightSession(): Boolean = utility<IdeProductMode>().isLight()

/**
 * Opens [relativePath] directly in a light frontend and waits until it is selected. The regular remote-dev navigation
 * service is unavailable before a backend connects, and [Project.getBasePath] points to a synthetic directory.
 */
internal fun Driver.openFileInLightSession(relativePath: String, project: Project, isTextEditor: Boolean): VirtualFile {
  val fileToOpen = waitNotNull(
    message = "File is in the frontend VFS: $relativePath",
    errorMessage = { "Fail to find file $relativePath" },
    timeout = 10.seconds,
    getter = { lightProjectFile(relativePath, project) }
  )

  openEditor(fileToOpen, project)
  return findCurrentEditorFile(relativePath = relativePath, project = project, isTextEditor = isTextEditor)!!
}

/**
 * Refreshes and finds [relativePath] under the light project directory. Do not call it from an off-EDT read action: the
 * synchronous refresh waits for VFS events applied under an EDT write action.
 */
fun Driver.lightProjectFile(relativePath: String = "", project: Project = singleProject()): VirtualFile? {
  val projectPath = service<UnifiedIdeUpgradeService>().lightProjectPath(project)
                    ?: error("Not an IJ Light project: no light project path on $project")
  val path = if (relativePath.isEmpty()) Path.of(projectPath) else Path.of(projectPath, relativePath)
  return service<VirtualFileManagerRef>().refreshAndFindFileByUrl("$FILE_PROTOCOL_PREFIX$path")
}

@Remote("com.intellij.platform.ide.productMode.IdeProductMode")
private interface IdeProductMode {
  fun isLight(): Boolean
}

@Remote("com.intellij.openapi.vfs.VirtualFileManager")
private interface VirtualFileManagerRef {
  fun refreshAndFindFileByUrl(url: String): VirtualFile?
}

private const val FILE_PROTOCOL_PREFIX = "file://"

@Remote("com.intellij.platform.frontend.split.baseline.light.UnifiedIdeUpgradeService",
        plugin = "com.jetbrains.remoteDevelopment/intellij.platform.frontend.split.baseline")
private interface UnifiedIdeUpgradeService {
  fun lightProjectPath(project: Project): String?
}

/** The files of all currently open editors, in no particular order. */
fun Driver.openEditorFiles(project: Project = singleProject()): List<VirtualFile> =
  service<FileEditorManager>(project).getAllEditors().map { it.getFile() }
