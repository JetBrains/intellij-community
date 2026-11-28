// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.projectView.impl.nodes

import com.intellij.codeInsight.navigation.openFileWithPsiElementAsync
import com.intellij.ide.IdeBundle
import com.intellij.ide.highlighter.ArchiveFileType
import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.projectView.ViewSettings
import com.intellij.ide.projectView.impl.ProjectRootsUtil
import com.intellij.ide.util.PsiNavigationSupport
import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.ide.util.treeView.PathElementIdProvider
import com.intellij.ide.util.treeView.TreeState
import com.intellij.idea.ActionsBundle
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.fileEditor.FileNavigator
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.contextNavigationEditor
import com.intellij.openapi.fileTypes.FileTypeRegistry
import com.intellij.openapi.fileTypes.FileTypes
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.libraries.LibraryUtil
import com.intellij.openapi.roots.ui.configuration.ProjectSettingsService
import com.intellij.openapi.util.Comparing
import com.intellij.openapi.util.Iconable
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.VFileProperty
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.navigation.impl.AsyncNavigatable
import com.intellij.pom.NavigatableWithText
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.PsiElementBase
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.ui.IconManager
import com.intellij.util.ReflectionUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.swing.Icon

/**
 * The Project View node of a file.
 *
 * The node stores the virtual file of the value and no PSI, see [PsiFileSystemItemAnchor].
 * [getValue] finds the file in any code insight context.
 * It returns the root of the language of the original value, or null when the file type or the PSI class changed.
 * A subclass that needs the file of one code insight context must look it up itself.
 * A light file, which has no virtual file, an invalid file, and a file with no containing file keep a smart pointer.
 */
open class PsiFileNode(project: Project?, value: PsiFile, viewSettings: ViewSettings?)
  : BasePsiNode<PsiFile>(project, value, viewSettings), NavigatableWithText, PathElementIdProvider, AsyncNavigatable {
  override fun createAnchor(value: PsiFile): Any {
    if (!value.isValid || value.virtualFile == null || value.containingFile == null) {
      return super.createAnchor(value)
    }
    return PsiFileSystemItemAnchor.of(value)
  }

  public override fun getChildrenImpl(): Collection<AbstractTreeNode<*>>? {
    val project = project
    val jarRoot = jarRoot
    if (project != null && jarRoot != null) {
      val psiDirectory = PsiManager.getInstance(project).findDirectory(jarRoot)
      if (psiDirectory != null) {
        return ProjectViewDirectoryHelper.getInstance(project).getDirectoryChildren(psiDirectory, settings, true)
      }
    }

    return emptyList()
  }

  private val isArchive: Boolean
    get() {
      val file = virtualFile
      return file != null && file.isValid && FileTypeRegistry.getInstance().isFileOfType(file, ArchiveFileType.INSTANCE)
    }

  override fun updateImpl(data: PresentationData) {
    val value = value ?: return
    val file = virtualFile
    data.presentableText = file?.name ?: value.name
    data.setIcon(computeIcon(value))

    if (file != null && file.`is`(VFileProperty.SYMLINK)) {
      val target: @NlsSafe String? = file.canonicalPath
      if (target == null) {
        data.setAttributesKey(CodeInsightColors.WRONG_REFERENCES_ATTRIBUTES)
        data.tooltip = IdeBundle.message("node.project.view.bad.link")
      }
      else {
        data.tooltip = FileUtil.toSystemDependentName(target)
      }
    }
  }

  private fun computeIcon(value: PsiFile): Icon? {
    val flags = Iconable.ICON_FLAG_READ_STATUS
    val file = virtualFile
    val project = project
    if (file != null && project != null && ProjectFileIndex.getInstance(project).isExcluded(file)) {
      val baseIcon = value.fileType.icon
      if (baseIcon != null) {
        return IconManager.getInstance().createLayeredIcon(value, baseIcon, flags)
      }
    }
    return value.getIcon(flags)
  }

  override fun canNavigate(): Boolean = isNavigatableLibraryRoot || super<BasePsiNode>.canNavigate()

  private val isNavigatableLibraryRoot: Boolean
    get() {
      val jarRoot = jarRoot
      val project = project
      if (jarRoot != null && project != null && ProjectRootsUtil.isLibraryRoot(jarRoot, project)) {
        val libraryEntity = ProjectFileIndex.getInstance(project).findContainingLibraries(jarRoot).firstOrNull()
        return libraryEntity != null && ProjectSettingsService.getInstance(project).canOpenLibrarySettings(libraryEntity)
      }
      return false
    }

  private val jarRoot: VirtualFile?
    get() {
      val file = virtualFile
      if (file == null || !file.isValid || file.fileType !is ArchiveFileType) {
        return null
      }
      return JarFileSystem.getInstance().getJarRootForLocalFile(file)
    }

  final override fun navigate(requestFocus: Boolean) {
    val jarRoot = jarRoot
    val project = project
    if (requestFocus && jarRoot != null && project != null && ProjectRootsUtil.isLibraryRoot(jarRoot, project)) {
      val orderEntry = LibraryUtil.findLibraryEntry(jarRoot, project)
      if (orderEntry != null) {
        ProjectSettingsService.getInstance(project).openLibraryOrSdkSettings(orderEntry)
        return
      }
    }

    super<BasePsiNode>.navigate(requestFocus)
  }

  override suspend fun navigateAsync(requestFocus: Boolean) {
    val jarRoot = jarRoot
    val project = project
    if (requestFocus && jarRoot != null && project != null) {
      val orderEntry = readAction {
        if (ProjectRootsUtil.isLibraryRoot(jarRoot, project)) {
          LibraryUtil.findLibraryEntry(jarRoot, project)
        }
        else {
          null
        }
      }
      if (orderEntry != null) {
        val projectSettingsService = project.serviceAsync<ProjectSettingsService>()
        withContext(Dispatchers.EDT) {
          projectSettingsService.openLibraryOrSdkSettings(orderEntry)
        }
        return
      }
    }

    if (navigatesAsBaseNode()) {
      navigateToFileAsync(requestFocus)
    }
    else {
      withContext(Dispatchers.EDT) {
        navigate(requestFocus, false)
      }
    }
  }

  /**
   * Navigates to the file of this node in non-blocking manner.
   * A subclass that overrides `navigate(requestFocus, preserveState)` calls this function from its [navigateAsync].
   */
  protected suspend fun navigateToFileAsync(requestFocus: Boolean) {
    val element = readAction {
      if (canNavigate()) extractPsiFromValue() else null
    }
    if (element == null) {
      return
    }
    if (requestFocus) {
      openFileWithPsiElementAsync(element = element, searchForOpen = true, requestFocus = true)
    }
    else {
      navigateWithoutFocus()
    }
  }

  /**
   * @return `true` when this node navigates as [AbstractPsiBasedNode] does;
   * `false` for a subclass that overrides `navigate(requestFocus, preserveState)`
   */
  private fun navigatesAsBaseNode(): Boolean {
    val booleanType = Boolean::class.javaPrimitiveType
    return ReflectionUtil.getMethodDeclaringClass(javaClass, "navigate", booleanType, booleanType) == AbstractPsiBasedNode::class.java
  }

  /**
   * The same as `navigationItem.navigate(false)`.
   * A PSI element that navigates through its file descriptor does not wait for the editors on the EDT.
   */
  private suspend fun navigateWithoutFocus() {
    val (item, descriptor) = readAction {
      val item = navigationItem
      item to if (item is PsiElement && item.isValid && navigatesThroughDescriptor(item)) {
        PsiNavigationSupport.getInstance().getDescriptor(item)
      }
      else {
        null
      }
    }
    if (item == null) {
      return
    }
    if (descriptor is OpenFileDescriptor && descriptor.keepsBaseNavigation()) {
      val editor = withContext(Dispatchers.EDT) {
        contextNavigationEditor()
      }
      serviceAsync<FileNavigator>().navigate(descriptor, requestFocus = false, requestedEditor = editor)
    }
    else {
      withContext(Dispatchers.EDT) {
        item.navigate(/* requestFocus = */ false)
      }
    }
  }

  override fun getNavigateActionText(focusEditor: Boolean): String? {
    return if (isNavigatableLibraryRoot) ActionsBundle.message("action.LibrarySettings.navigate") else null
  }

  override fun getWeight(): Int = 20

  override fun getTitle(): String? {
    val file = virtualFile
    return if (file == null) super.getTitle() else FileUtil.getLocationRelativeToUserHome(file.presentableUrl)
  }

  final override fun isMarkReadOnly(): Boolean = true

  override fun getTypeSortKey(): Comparable<ExtensionSortKey?>? {
    return ExtensionSortKey(extension(virtualFile) ?: return null)
  }

  class ExtensionSortKey(private val ext: String) : Comparable<ExtensionSortKey?> {
    override fun compareTo(other: ExtensionSortKey?): Int = if (other == null) 0 else ext.compareTo(other.ext)
  }

  override fun shouldDrillDownOnEmptyElement(): Boolean {
    @Suppress("DEPRECATION")
    return virtualFile?.fileType === com.intellij.openapi.fileTypes.StdFileTypes.JAVA
  }

  override fun canRepresent(element: Any?): Boolean {
    if (super.canRepresent(element)) {
      return true
    }

    val file = virtualFile
    return file != null && file.isValid && element == file
  }

  override fun contains(file: VirtualFile): Boolean {
    return super.contains(file) || isArchive && Comparing.equal(VfsUtil.getLocalFile(file), virtualFile)
  }

  override fun getPathElementId(): String {
    if (shouldUseSimplifiedProjectTreeState()) {
      return name ?: "<noname>"
    }
    else {
      return TreeState.defaultPathElementId(this)
    }
  }

  override fun getPathElementType(): String? {
    if (shouldUseSimplifiedProjectTreeState()) {
      return GENERIC_PROJECT_VIEW_NODE_TYPE
    }
    else {
      return null
    }
  }
}

private fun extension(vFile: VirtualFile?): String? {
  if (vFile == null) {
    return null
  }
  val type = vFile.fileType
  val defaultExtension = type.defaultExtension
  when {
    !defaultExtension.isEmpty() -> {
      // If the type defines a default extension, use it to group files of the same type together,
      // regardless of their actual extension (e.g. *.htm, *.html...).
      return defaultExtension
    }
    type !== FileTypes.UNKNOWN -> {
      // Otherwise, fall back to the type name, again, to group files of the same type together.
      return type.name
    }
    else -> {
      // If the type is unknown, fall back to the actual extension, convert it to a lower case, again, to group things together.
      val extension = vFile.extension
      return if (extension.isNullOrEmpty()) defaultExtension else extension.lowercase()
    }
  }
}

/**
 * @return `true` when [element] keeps the `navigate` of the platform, which navigates through the descriptor of the element;
 * `false` for a PSI class that overrides `navigate`
 */
private fun navigatesThroughDescriptor(element: PsiElement): Boolean {
  val declaringClass = ReflectionUtil.getMethodDeclaringClass(element.javaClass, "navigate", Boolean::class.javaPrimitiveType)
  return declaringClass == PsiFileImpl::class.java || declaringClass == PsiElementBase::class.java
}
