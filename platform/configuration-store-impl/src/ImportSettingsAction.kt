// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.icons.AllIcons
import com.intellij.ide.IdeBundle
import com.intellij.ide.actions.ImportSettingsFilenameFilter
import com.intellij.ide.startup.StartupActionScriptManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.openapi.application.ConfigBackup
import com.intellij.openapi.application.ConfigImportHelper
import com.intellij.openapi.application.CustomConfigMigrationOption
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.fileChooser.NioFileChooserBuilder
import com.intellij.openapi.fileChooser.PathValidationException
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.showOkCancelDialog
import com.intellij.openapi.util.NlsContexts
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.util.PathUtilRt
import com.intellij.util.ui.IoErrorText
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.jetbrains.annotations.ApiStatus
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipOutputStream
import kotlin.io.path.isDirectory
import kotlin.io.path.pathString

@ApiStatus.Internal
open class ImportSettingsAction : AnAction(), ActionRemoteBehaviorSpecification.Frontend, DumbAware {
  override fun update(e: AnActionEvent) {
    e.presentation.isEnabled = true
    if (e.place == ActionPlaces.WELCOME_SCREEN) {
      e.presentation.icon = AllIcons.ToolbarDecorator.Import
    }
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun actionPerformed(e: AnActionEvent) {
    val component = PlatformCoreDataKeys.CONTEXT_COMPONENT.getData(e.dataContext)

    val chooser = NioFileChooserBuilder()
      .withChooseFolders(true)
      .withTitle(ConfigurationStoreBundle.message("title.import.file.location"))
      .withDescription(ConfigurationStoreBundle.message("prompt.choose.import.file.path"))
      .withPathValidator { paths ->
        val path = paths.firstOrNull() ?: return@withPathValidator
        if (path.isDirectory() && !ConfigImportHelper.isConfigDirectory(path)) {
          throw PathValidationException(ConfigurationStoreBundle.message("import.settings.message.invalid.settings.directory", path))
        }
      }

    val saveFile = chooseSettingsFile(chooser, PathManager.getOriginalConfigDir().pathString, component) ?: return
    try {
      doImport(saveFile)
    }
    catch (ex: ZipException) {
      Messages.showErrorDialog(
        ConfigurationStoreBundle.message("error.reading.settings.file", saveFile, ex.message),
        ConfigurationStoreBundle.message("title.invalid.file")
      )
    }
    catch (ex: IOException) {
      Messages.showErrorDialog(
        ConfigurationStoreBundle.message("error.reading.settings.file.2", saveFile, IoErrorText.message(ex)),
        IdeBundle.message("title.error.reading.file")
      )
    }
  }

  protected open fun getExportableComponents(relativePaths: Set<String>): Map<FileSpec, List<ExportableItem>> {
    return getExportableComponentsMap(isComputePresentableNames = true, withDeprecated = true)
      .filterKeys { relativePaths.contains(it.relativePath) }
  }

  protected open fun getMarkedComponents(components: Set<ExportableItem>): Set<ExportableItem> = components

  protected open fun doImport(saveFile: Path) {
    val [isDirectory, relativePaths] = runWithModalProgressBlocking(ModalTaskOwner.guess(), ConfigurationStoreBundle.message("message.settings.preparing")) {
      getPaths(saveFile)
    }
    if (isDirectory) {
      doImportFromDirectory(saveFile)
      return
    }
    if (relativePaths == null) {
      Messages.showErrorDialog(
        ConfigurationStoreBundle.message("error.cannot.find.file", saveFile),
        ConfigurationStoreBundle.message("title.file.not.found")
      )
      return
    }
    if (!relativePaths.contains(ImportSettingsFilenameFilter.SETTINGS_JAR_MARKER)) {
      Messages.showErrorDialog(
        ConfigurationStoreBundle.message("error.no.settings.to.import", saveFile),
        ConfigurationStoreBundle.message("title.invalid.file")
      )
      return
    }

    val dialog = ChooseComponentsToExportDialog(
      getExportableComponents(relativePaths),
      isShowFilePath = false,
      ConfigurationStoreBundle.message("title.select.components.to.import"),
      ConfigurationStoreBundle.message("prompt.check.components.to.import")
    )
    if (!dialog.showAndGet()) {
      return
    }

    runWithModalProgressBlocking(ModalTaskOwner.guess(), ConfigurationStoreBundle.message("message.settings.preparing")) {
      val tempFile = Files.createTempFile(PathManager.getStartupScriptDir(), "settings-import-", ".zip")
      val filenameFilter = ImportSettingsFilenameFilter(getRelativeNamesToExtract(getMarkedComponents(dialog.exportableComponents)))

      ZipArchiveInputStream(Files.newInputStream(saveFile)).use { zipIn ->
        ZipOutputStream(Files.newOutputStream(tempFile)).use { zipOut ->
          while (true) {
            val entry = zipIn.nextEntry ?: break
            if (filenameFilter.test(entry.name)) {
              zipOut.putNextEntry(ZipEntry(entry.name))
              if (!entry.isDirectory) {
                zipIn.copyTo(zipOut)
              }
              zipOut.closeEntry()
            }
          }
        }
      }

      StartupActionScriptManager.addActionCommands(listOf(
        StartupActionScriptManager.UnzipCommand(tempFile, PathManager.getOriginalConfigDir()),
        StartupActionScriptManager.DeleteCommand(tempFile)
      ))
    }

    val message = ConfigurationStoreBundle.message("message.settings.imported.successfully", getRestartActionName(), ApplicationNamesInfo.getInstance().fullProductName)
    if (confirmRestart(message)) {
      restart()
    }
  }

  private fun restart() {
    val app = ApplicationManagerEx.getApplicationEx()
    app.invokeLater {
      app.restart(true)
    }
  }

  private fun confirmRestart(message: @NlsContexts.DialogMessage String): Boolean = Messages.OK == showOkCancelDialog(
    title = ConfigurationStoreBundle.message("import.settings.confirmation.title"),
    message = message,
    okText = getRestartActionName(),
    icon = Messages.getQuestionIcon()
  )

  private fun getRestartActionName(): @NlsContexts.Button String = when {
    ApplicationManager.getApplication().isRestartCapable -> ConfigurationStoreBundle.message("import.settings.confirmation.button.restart")
    else -> ConfigurationStoreBundle.message("import.default.settings.confirmation.button.shutdown")
  }

  private fun doImportFromDirectory(saveFile: Path) {
    val confirmationMessage = ConfigurationStoreBundle.message("restore.default.settings.confirmation.message", ConfigBackup.getNextBackupPath(PathManager.getOriginalConfigDir()))
    if (confirmRestart(confirmationMessage)) {
      CustomConfigMigrationOption.MigrateFromCustomPlace(saveFile).writeConfigMarkerFile()
      restart()
    }
  }

  private fun getRelativeNamesToExtract(chosenComponents: Set<ExportableItem>): Set<String> {
    val result = HashSet<String>()
    for (item in chosenComponents) {
      result.add(item.fileSpec.relativePath)
    }
    return result
  }

  private fun getPaths(saveFile: Path): Pair<Boolean, Set<String>?> {
    if (saveFile.isDirectory()) {
      return true to null
    }

    try {
      val result = mutableSetOf<String>()
      val entryNames = mutableSetOf<String>()
      ZipArchiveInputStream(Files.newInputStream(saveFile)).use { zip ->
        while (true) {
          val entry = zip.nextEntry ?: break
          var path = entry.name.trimEnd('/')
          if (entry.isUnixSymlink) throw ZipException("Illegal symlink: ${entry.name}")
          if (path.contains("..") && path.split('/', '\\').contains("..")) throw ZipException("Illegal entry: ${entry.name}")
          if (!entryNames.add(path)) throw ZipException("Duplicate entry: ${entry.name}")
          result.add(path)
          while (true) {
            path = PathUtilRt.getParentPath(path).takeIf { it.isNotEmpty() } ?: break
            result.add(path)
          }
        }
      }
      return false to result
    }
    catch (_: NoSuchFileException) {
      return false to null
    }
    catch (e: IOException) {
      thisLogger().info(e)
      return false to emptySet()
    }
  }
}
