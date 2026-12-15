// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen.backend.welcomeFiles

import com.intellij.core.CoreBundle
import com.intellij.icons.AllIcons
import com.intellij.ide.actions.WelcomeFilesRootType
import com.intellij.ide.actions.deleteWelcomeFile
import com.intellij.ide.actions.deleteWelcomeFilesOnClose
import com.intellij.ide.actions.saveWelcomeFileAs
import com.intellij.ide.actions.saveWelcomeFilesOnClose
import com.intellij.ide.scratch.ScratchFileCreationHelper
import com.intellij.ide.scratch.ScratchFileCreator
import com.intellij.ide.ui.WindowFocusFrontendService
import com.intellij.ide.ui.icons.rpcIdOrNull
import com.intellij.ide.vfs.VirtualFileId
import com.intellij.ide.vfs.virtualFile
import com.intellij.lang.LanguageUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListenerBackgroundable
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.platform.ide.nonModalWelcomeScreen.NonModalWelcomeScreenBundle
import com.intellij.platform.ide.nonModalWelcomeScreen.welcomeFiles.WelcomeFileLanguage
import com.intellij.platform.ide.nonModalWelcomeScreen.welcomeFiles.WelcomeFilesApi
import com.intellij.platform.ide.nonModalWelcomeScreen.welcomeFiles.WelcomeLanguageItem
import com.intellij.platform.project.ProjectId
import com.intellij.platform.project.findProjectOrNull
import com.intellij.platform.rpc.backend.RemoteApiProvider
import fleet.rpc.remoteApiDescriptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.swing.Icon

private val LOG = logger<BackendWelcomeFilesApi>()

internal class BackendWelcomeFilesApi : WelcomeFilesApi {
  override suspend fun isWelcomeFile(projectId: ProjectId, file: VirtualFileId): Boolean {
    val project = projectId.findProjectOrNull() ?: return false
    return findWelcomeFile(project, file) != null
  }

  override suspend fun saveAs(projectId: ProjectId, file: VirtualFileId): Deferred<Unit> {
    val project = projectId.findProjectOrNull() ?: return CompletableDeferred(Unit)
    return BackendWelcomeFilesService.getInstance(project).saveAs(file)
  }

  override suspend fun discard(projectId: ProjectId, file: VirtualFileId) {
    val project = projectId.findProjectOrNull() ?: return
    withContext(Dispatchers.EDT) {
      val welcomeFile = findWelcomeFile(project, file) ?: return@withContext
      deleteWelcomeFile(project, welcomeFile)
    }
  }

  override suspend fun saveOnClose(projectId: ProjectId, files: List<VirtualFileId>): Deferred<Boolean> {
    val project = projectId.findProjectOrNull() ?: return CompletableDeferred(true)
    return BackendWelcomeFilesService.getInstance(project).saveOnClose(files)
  }

  override suspend fun discardOnClose(projectId: ProjectId, files: List<VirtualFileId>) {
    val project = projectId.findProjectOrNull() ?: return
    withContext(Dispatchers.EDT) {
      val welcomeFiles = files.mapNotNull { findWelcomeFile(project, it) }
      if (welcomeFiles.isNotEmpty()) {
        deleteWelcomeFilesOnClose(project, welcomeFiles)
      }
    }
  }

  override suspend fun fileLanguage(projectId: ProjectId, file: VirtualFileId): Flow<WelcomeFileLanguage> {
    val project = projectId.findProjectOrNull() ?: return emptyFlow()
    val welcomeFile = findWelcomeFile(project, file) ?: return emptyFlow()
    return channelFlow {
      val changes = Channel<Unit>(Channel.CONFLATED)
      changes.send(Unit)
      // A language change also sends a name change event, because it reparses the file.
      ApplicationManager.getApplication().messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES_BG, object : BulkFileListenerBackgroundable {
        override fun after(events: List<VFileEvent>) {
          if (events.any { it is VFilePropertyChangeEvent && it.propertyName == VirtualFile.PROP_NAME && it.file == welcomeFile }) {
            changes.trySend(Unit)
          }
        }
      })
      for (change in changes) {
        val language = if (welcomeFile.isValid) getFileLanguage(welcomeFile) else break
        send(language)
      }
    }
  }

  override suspend fun getLanguages(): List<WelcomeLanguageItem> {
    return WELCOME_LANGUAGE_ITEMS
  }

  override suspend fun changeLanguage(projectId: ProjectId, file: VirtualFileId, languageId: String) {
    val project = projectId.findProjectOrNull() ?: return
    val extension = WELCOME_LANGUAGE_ITEMS.firstOrNull { it.id == languageId }?.extension ?: return
    withContext(Dispatchers.EDT) {
      val welcomeFile = findWelcomeFile(project, file) ?: return@withContext
      changeExtension(project, welcomeFile, extension)
    }
  }
}

/**
 * The languages that the user can select for a Home file. The list does not depend on the installed plugins.
 */
private val WELCOME_LANGUAGE_ITEMS: List<WelcomeLanguageItem> = listOf(
  createItem("txt", CoreBundle.message("filetype.plaintext.description"), AllIcons.FileTypes.Text),
  createItem("md", "Markdown", AllIcons.FileTypes.Markdown),
  createItem("json", "JSON", AllIcons.FileTypes.Json),
  createItem("toml", "TOML", AllIcons.FileTypes.Toml),
  createItem("xml", "XML", AllIcons.FileTypes.Xml),
  createItem("html", "HTML", AllIcons.FileTypes.Html),
  createItem("css", "CSS", AllIcons.FileTypes.Css),
  createItem("js", "JavaScript", AllIcons.FileTypes.JavaScript),
  createItem("ts", "TypeScript", AllIcons.FileTypes.TypeScript),
  createItem("py", "Python", AllIcons.Language.Python),
  createItem("java", "Java", AllIcons.FileTypes.Java),
  createItem("kt", "Kotlin", AllIcons.Language.Kotlin),
  createItem("go", "Go", AllIcons.Language.GO),
  createItem("rs", "Rust", AllIcons.Language.Rust),
  createItem("c", "C", AllIcons.FileTypes.C),
  createItem("cpp", "C++", AllIcons.FileTypes.Cpp),
  createItem("cs", "C#", AllIcons.FileTypes.Csharp),
  createItem("php", "PHP", AllIcons.Language.Php),
  createItem("rb", "Ruby", AllIcons.Language.Ruby),
  createItem("yaml", "YAML", AllIcons.FileTypes.Yaml),
  createItem("scala", "Scala", AllIcons.Language.Scala),
  createItem("sql", "SQL", AllIcons.FileTypes.Sql),
  createItem("h", NonModalWelcomeScreenBundle.message("welcome.file.language.c.header"), AllIcons.FileTypes.H),
  createItem("groovy", "Groovy", AllIcons.FileTypes.Groovy),
  createItem("swift", "Swift", AllIcons.FileTypes.SwiftLang),
  createItem("pl", "Perl", AllIcons.FileTypes.Perl),
  createItem("vue", "Vue", AllIcons.FileTypes.Vue),
  createItem("graphql", "GraphQL", AllIcons.FileTypes.Graphql),
  createItem("csv", "CSV", AllIcons.FileTypes.Csv),
  createItem("properties", NonModalWelcomeScreenBundle.message("welcome.file.language.properties"), AllIcons.FileTypes.Properties),
  createItem("http", NonModalWelcomeScreenBundle.message("welcome.file.language.http.request"), AllIcons.FileTypes.Http),
  createItem("tf", "Terraform", AllIcons.FileTypes.Terraform),
  createItem("rst", "reStructuredText", AllIcons.FileTypes.Rst),
  createItem("xhtml", "XHTML", AllIcons.FileTypes.Xhtml),
  createItem("jsp", "JSP", AllIcons.FileTypes.Jsp),
  createItem("jspx", "JSPX", AllIcons.FileTypes.Jspx),
  createItem("dtd", "DTD", AllIcons.FileTypes.Dtd),
  createItem("xsd", NonModalWelcomeScreenBundle.message("welcome.file.language.xml.schema"), AllIcons.FileTypes.XsdFile),
  createItem("wsdl", "WSDL", AllIcons.FileTypes.WsdlFile),
  createItem("idl", "IDL", AllIcons.FileTypes.Idl),
  createItem("as", "ActionScript", AllIcons.FileTypes.AS),
  createItem("aj", "AspectJ", AllIcons.FileTypes.Aspectj),
  createItem("regexp", "RegExp", AllIcons.FileTypes.Regexp),
)

private fun createItem(id: String, name: @NlsSafe String, icon: Icon): WelcomeLanguageItem {
  return WelcomeLanguageItem(id, name, id, icon.rpcIdOrNull())
}

/**
 * Changes the language of the Home [file] to the language of [extension]. The language of a Home file comes only from the file name.
 * The function compares the extensions, not the file types, because one file type can have many extensions.
 */
private fun changeExtension(project: Project, file: VirtualFile, extension: String) {
  val parent = file.parent ?: return
  if (ScratchFileCreator.hasExtension(file.name, extension, file.isCaseSensitive)) {
    return
  }
  if (ReadonlyStatusHandler.getInstance(project).ensureFilesWritable(listOf(file)).hasReadonlyFiles()) {
    return
  }
  val fileTypeManager = FileTypeManager.getInstance()
  val commandName = NonModalWelcomeScreenBundle.message("welcome.file.language.popup.title")
  WriteCommandAction.writeCommandAction(project).withName(commandName).run<RuntimeException> {
    val name = ScratchFileCreator.getNameWithoutExtension(file, fileTypeManager)
    try {
      file.rename(BackendWelcomeFilesApi::class.java, VfsUtil.getNextAvailableName(parent, name, extension))
    }
    catch (e: IOException) {
      LOG.warn(e)
      return@run
    }
    val language = LanguageUtil.getFileTypeLanguage(fileTypeManager.getFileTypeByExtension(extension)) ?: return@run
    ScratchFileCreationHelper.EXTENSION.forLanguage(language).afterLanguageChange(project, setOf(file))
  }
}

/**
 * Returns the language of the Home [file] from its extension and [WELCOME_LANGUAGE_ITEMS].
 * A file without an extension shows the `txt` item.
 * An extension outside the list shows the extension itself with the unknown icon.
 */
private fun getFileLanguage(file: VirtualFile): WelcomeFileLanguage {
  val extension = file.extension ?: "txt"
  val item = WELCOME_LANGUAGE_ITEMS.firstOrNull { it.extension.equals(extension, ignoreCase = !file.isCaseSensitive) }
  if (item == null) {
    return WelcomeFileLanguage(extension, AllIcons.FileTypes.Unknown.rpcIdOrNull())
  }
  return WelcomeFileLanguage(item.displayName, item.icon)
}

/**
 * Runs the save dialogs of the Home files of [project]. A dialog outlives the RPC call that starts it.
 */
@Service(Service.Level.PROJECT)
private class BackendWelcomeFilesService(private val project: Project, private val scope: CoroutineScope) {
  fun saveAs(fileId: VirtualFileId): Deferred<Unit> {
    return scope.async(Dispatchers.EDT) {
      val file = findWelcomeFile(project, fileId) ?: return@async
      // The dialog gets the last focused frontend window as its parent.
      WindowFocusFrontendService.getInstance().performActionWithFocus(true) {
        saveWelcomeFileAs(project, file, closeCurrentTab = true)
      }
    }
  }

  fun saveOnClose(fileIds: List<VirtualFileId>): Deferred<Boolean> {
    return scope.async(Dispatchers.EDT) {
      val files = fileIds.mapNotNull { findWelcomeFile(project, it) }
      if (files.isEmpty()) {
        return@async true
      }
      // The dialog gets the last focused frontend window as its parent.
      WindowFocusFrontendService.getInstance().performActionWithFocus(true) {
        saveWelcomeFilesOnClose(project, files)
      } == true
    }
  }

  companion object {
    fun getInstance(project: Project): BackendWelcomeFilesService = project.service()
  }
}

/**
 * Returns the file only for a valid Home file of the welcome [project].
 * For an action, call it on the EDT right before the action, because an earlier action can delete the file.
 */
private fun findWelcomeFile(project: Project, fileId: VirtualFileId): VirtualFile? {
  val file = fileId.virtualFile()?.takeIf { it.isValid } ?: return null
  return file.takeIf { WelcomeFilesRootType.Util.isWelcomeFile(project, it) }
}

internal class BackendWelcomeFilesApiProvider : RemoteApiProvider {
  override fun RemoteApiProvider.Sink.remoteApis() {
    remoteApi(remoteApiDescriptor<WelcomeFilesApi>()) {
      BackendWelcomeFilesApi()
    }
  }
}
