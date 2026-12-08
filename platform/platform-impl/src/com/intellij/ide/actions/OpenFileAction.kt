// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions

import com.intellij.icons.AllIcons
import com.intellij.ide.GeneralLocalSettings
import com.intellij.ide.IdeBundle
import com.intellij.ide.TrustedFiles
import com.intellij.ide.highlighter.ProjectFileType
import com.intellij.ide.impl.MultipleFileOpener
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.impl.ProjectUtil
import com.intellij.ide.lightEdit.LightEdit
import com.intellij.ide.lightEdit.LightEditCompatible
import com.intellij.ide.lightEdit.LightEditFeatureUsagesUtil
import com.intellij.ide.lightEdit.LightEditService
import com.intellij.ide.lightEdit.LightEditUtil
import com.intellij.ide.util.PsiNavigationSupport
import com.intellij.idea.ActionsBundle
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileChooser.PathChooserDialog
import com.intellij.openapi.fileChooser.impl.FileChooserUtil
import com.intellij.openapi.fileEditor.impl.NonProjectFileWritingAccessProvider
import com.intellij.openapi.fileTypes.FileTypes
import com.intellij.openapi.fileTypes.ex.FileTypeChooser
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.impl.welcomeScreen.FlatWelcomeFrame
import com.intellij.openapi.wm.impl.welcomeScreen.NewWelcomeScreen
import com.intellij.openapi.wm.impl.welcomeScreen.WelcomeScreenActionsUtil
import com.intellij.platform.PlatformProjectOpenProcessor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.ide.CoreUiCoroutineScopeHolder
import com.intellij.platform.ide.navigation.NavigationOptions
import com.intellij.platform.ide.navigation.NavigationService
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.platform.navigateToFile
import com.intellij.project.ProjectStoreOwner
import com.intellij.projectImport.ProjectOpenProcessor.Companion.getImportProvider
import com.intellij.util.SlowOperations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Files
import java.nio.file.Path

open class OpenFileAction : AnAction(), DumbAware, LightEditCompatible, ActionRemoteBehaviorSpecification.BackendOnly {
  @Suppress("CompanionObjectInExtension")
  companion object {
    @JvmStatic
    fun openFile(filePath: String, project: Project) {
      val file = StandardFileSystems.local().refreshAndFindFileByPath(filePath)
      if (file != null && file.isValid) {
        openFile(file, project)
      }
    }

    @JvmStatic
    fun openFile(file: VirtualFile, project: Project) {
      NonProjectFileWritingAccessProvider.allowWriting(listOf(file))
      if (LightEdit.owns(project)) {
        LightEditService.getInstance().openFile(file)
        LightEditFeatureUsagesUtil.logFileOpen(project, file, LightEditFeatureUsagesUtil.OpenPlace.LightEditOpenAction)
      }
      else {
        PsiNavigationSupport.getInstance().createNavigatable(project, file, -1).navigate(true)
      }
    }

    /**
     * Opens [file] in [project] and suspends until the editor opens. The EDT stays free in the meantime.
     *
     * The call goes through [NavigationService], so a newer navigation in [project] can replace it.
     */
    suspend fun openFileAsync(file: VirtualFile, project: Project) {
      if (!prepareFileTypeForOpening(project, file)) {
        return
      }

      if (LightEdit.owns(project)) {
        withContext(Dispatchers.EDT) {
          openFile(file, project)
        }
      }
      else {
        NonProjectFileWritingAccessProvider.allowWriting(listOf(file))
        navigateToFile(project, file, line = -1, column = -1, options = NavigationOptions.requestFocus())
      }
    }

    private suspend fun prepareFileTypeForOpening(project: Project?, virtualFile: VirtualFile): Boolean {
      LightEditUtil.markUnknownFileTypeAsPlainTextIfNeeded(project, virtualFile)
      return (
        readAction { virtualFile.fileType } != FileTypes.UNKNOWN ||
        withContext(Dispatchers.EDT) { FileTypeChooser.associateFileType(virtualFile.name) } != null
      )
    }
  }

  init {
    templatePresentation.isApplicationScope = true
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project
    chooseFiles(project) { files ->
      service<CoreUiCoroutineScopeHolder>().coroutineScope.launch {
        if (!MultipleFileOpener.openFiles(files, project)) {
          for (file in files) {
            doOpenFile(project, file)
          }
        }
      }
    }
  }

  /**
   * Shows the file chooser of this action for [project] and gives the selected files to [onChosen]. The chooser starts
   * in the default project directory of the settings, see [GeneralLocalSettings.defaultProjectDirectory]. When one
   * selected file is not selectable, the user gets a message and [onChosen] does not run.
   */
  @ApiStatus.Internal
  protected fun chooseFiles(project: Project?, onChosen: (List<VirtualFile>) -> Unit) {
    var toSelect: VirtualFile? = null
    val defaultProjectDirectory = GeneralLocalSettings.getInstance().defaultProjectDirectory
    if (defaultProjectDirectory.isNotEmpty()) {
      toSelect = VfsUtil.findFile(Path.of(defaultProjectDirectory), true)
    }
    val descriptor = createFileChooserDescriptor(project, toSelect)
    val files = FileChooser.chooseFiles(descriptor, project, toSelect ?: getPathToSelect(project))
    if (files.isNotEmpty()) {
      for (file in files) {
        if (!descriptor.isFileSelectable(file)) {
          val message = IdeBundle.message("error.dir.contains.no.project", file.presentableUrl)
          Messages.showInfoMessage(project, message, IdeBundle.message("title.cannot.open.project"))
          return
        }
      }
      onChosen(files.toList())
    }
  }

  protected open fun createFileChooserDescriptor(
    project: Project?,
    fileToSelect: VirtualFile?
  ): FileChooserDescriptor {
    val showFiles = project != null || PlatformProjectOpenProcessor.getInstanceIfItExists() != null
    val descriptor =
      if (showFiles) ProjectOrFileChooserDescriptor()
      else OpenProjectFileChooserDescriptor(true).withTitle(IdeBundle.message("title.open.project"))
    descriptor.putUserData(PathChooserDialog.PREFER_LAST_OVER_EXPLICIT, fileToSelect == null && showFiles)

    return descriptor
  }

  @Suppress("unused")
  internal class OnWelcomeScreen : OpenFileAction() {
    override fun update(e: AnActionEvent) {
      val presentation = e.presentation
      if (!NewWelcomeScreen.isNewWelcomeScreen(e)) {
        presentation.isEnabledAndVisible = false
        return
      }

      if (e.getData(WelcomeScreenActionsUtil.NON_MODAL_WELCOME_SCREEN) == true) {
        presentation.icon = AllIcons.Nodes.Folder
      }
      else if (FlatWelcomeFrame.USE_TABBED_WELCOME_SCREEN) {
        presentation.icon = AllIcons.Welcome.Open
        presentation.selectedIcon = AllIcons.Welcome.OpenSelected
        presentation.text = ActionsBundle.message("action.Tabbed.WelcomeScreen.OpenProject.text")
      }
      else {
        presentation.icon = AllIcons.Actions.MenuOpen
      }
    }
  }

  private fun getPathToSelect(project: Project?): VirtualFile? {
    val projectFilePath = project?.projectFile?.toNioPath() ?: return VfsUtil.getUserHomeDir()
    val descriptor = projectFilePath.getEelDescriptor()
    return if (descriptor is LocalEelDescriptor) {
      VfsUtil.getUserHomeDir()
    }
    else {
      runWithModalProgressBlocking(
        owner = ModalTaskOwner.project(project),
        title = IdeBundle.message("title.open.file.or.project"),
      ) {
        val userHome = descriptor.toEelApi().userInfo.home
        VfsUtil.findFile(userHome.asNioPath(), true)
      }
    }
  }

  override fun update(e: AnActionEvent) {
    if (NewWelcomeScreen.isNewWelcomeScreen(e)) {
      e.presentation.icon = AllIcons.Actions.MenuOpen
    }
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  // vanilla `OpenProjectFileChooserDescriptor` only accepts project files; this one is overridden to accept any files
  private class ProjectOrFileChooserDescriptor : OpenProjectFileChooserDescriptor(true) {
    private val myStandardDescriptor = FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor().withHideIgnored(false)

    init {
      title = IdeBundle.message("title.open.file.or.project")
    }

    override fun isFileSelectable(file: VirtualFile?): Boolean = when {
      file == null -> false
      file.isDirectory -> SlowOperations.knownIssue("IJPL-162827").use {
        super.isFileSelectable(file)
      }
      else -> myStandardDescriptor.isFileSelectable(file)
    }

    override fun isChooseMultiple() = true
  }

  protected open suspend fun doOpenFile(project: Project?, virtualFile: VirtualFile) {
    val file = virtualFile.toNioPath()
    if (Files.isDirectory(file)) {
      @Suppress("TestOnlyProblems")
      ProjectUtil.openExistingDir(file, ProjectUtil.FolderOpeningMode.AS_PROJECT, project)
      return
    }

    // try to open as a project - unless the file is an .ipr of the current one
    if ((project == null || !isFileEqualToProjectFile(file, project)) && OpenProjectFileChooserDescriptor.isProjectFile(virtualFile)) {
      val answer = shouldOpenNewProject(project, virtualFile)
      if (answer == Messages.CANCEL) {
        return
      }
      else if (answer == Messages.YES) {
        val openedProject = ProjectUtil.openOrImportAsync(file, OpenProjectTask { projectToClose = project })
        openedProject?.let {
          FileChooserUtil.setLastOpenedFile(it, file)
        }
        return
      }
    }

    if (!prepareFileTypeForOpening(project, virtualFile)) {
      return
    }

    if (project == null || project.isDefault) {
      openFileWithoutProject(virtualFile, project)
    }
    else {
      NonProjectFileWritingAccessProvider.allowWriting(listOf(virtualFile))
      TrustedFiles.markExternallyOpened(virtualFile)
      if (LightEdit.owns(project)) {
        LightEditService.getInstance().openFile(virtualFile)
        LightEditFeatureUsagesUtil.logFileOpen(project, virtualFile, LightEditFeatureUsagesUtil.OpenPlace.LightEditOpenAction)
      }
      else {
        navigateToFile(project, virtualFile, line = -1, column = -1, options = NavigationOptions.requestFocus())
      }
    }
  }

  /**
   * Opens [virtualFile] as a file when the action has no project of the user. [project] is `null` or the default project.
   * [doOpenFile] calls this for a file that is no project file, and for a project file that the user opens as a file.
   * The default makes a temporary project for the file.
   */
  @ApiStatus.Internal
  protected open suspend fun openFileWithoutProject(virtualFile: VirtualFile, project: Project?) {
    PlatformProjectOpenProcessor.createTempProjectAndOpenFileAsync(virtualFile.toNioPath(), OpenProjectTask { projectToClose = project })
  }

  private fun isFileEqualToProjectFile(file: Path, project: Project): Boolean {
    if (project !is ProjectStoreOwner) {
      return false
    }
    val storeDescriptor = project.componentStore.storeDescriptor
    return file == storeDescriptor.presentableUrl
  }

  @Messages.YesNoCancelResult
  private suspend fun shouldOpenNewProject(project: Project?, file: VirtualFile): Int {
    if (file.fileType is ProjectFileType) {
      return Messages.YES
    }

    val provider = getImportProvider(file) ?: return Messages.CANCEL
    return withContext(Dispatchers.EDT) { provider.askConfirmationForOpeningProject(file, project) }
  }
}
