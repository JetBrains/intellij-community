// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.java.decompiler

import com.intellij.execution.filters.LineNumbersMapping
import com.intellij.ide.highlighter.JavaClassFileType
import com.intellij.ide.plugins.DynamicPlugins
import com.intellij.ide.plugins.PluginMainDescriptor
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileTypes.BinaryFileTypeDecompilers
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.UserDataHolder
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.util.text.Strings
import com.intellij.openapi.vfs.DiskQueryRelay
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.CoreUiCoroutineScopeHolder
import com.intellij.psi.compiled.ClassFileDecompilers
import com.intellij.psi.impl.compiled.ClsFileImpl
import com.intellij.ui.components.LegalNoticeDialog
import com.intellij.util.FileContentUtilCore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.java.decompiler.main.CancellationManager
import org.jetbrains.java.decompiler.main.decompiler.BaseDecompiler
import org.jetbrains.java.decompiler.main.extern.ClassFormatException
import org.jetbrains.java.decompiler.main.extern.IBytecodeProvider
import org.jetbrains.java.decompiler.main.extern.IFernflowerPreferences
import org.jetbrains.java.decompiler.main.extern.IResultSaver
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Future
import java.util.jar.Manifest

const val IDEA_DECOMPILER_BANNER: String = "//\n// Source code recreated from a .class file by IntelliJ IDEA\n// (powered by Fernflower decompiler)\n//\n\n"

private const val LEGAL_NOTICE_ACCEPTED_KEY = "decompiler.legal.notice.accepted"
private const val POSTPONE_EXIT_CODE = DialogWrapper.CANCEL_EXIT_CODE
private const val DECLINE_EXIT_CODE = DialogWrapper.NEXT_USER_EXIT_CODE

private val TASK_KEY: Key<Future<CharSequence>> = Key.create("java.decompiler.optimistic.task")

// the relay throws the IOException of the function as is
private val BYTECODE_RELAY: DiskQueryRelay<VirtualFile, ByteArray> = DiskQueryRelay { file -> file.contentsToByteArray(false) }

@Suppress("IO_FILE_USAGE", "SplitModeApiUsage")
class IdeaDecompiler : ClassFileDecompilers.Light() {
  internal class LegalBurden : FileEditorManagerListener.Before {
    private var showNotice: Boolean = true

    override fun beforeFileOpened(source: FileEditorManager, file: VirtualFile) {
      if (!showNotice || file.fileType !== JavaClassFileType.INSTANCE) {
        return
      }

      if (PropertiesComponent.getInstance().isValueSet(LEGAL_NOTICE_ACCEPTED_KEY)) {
        showNotice = false
        return
      }

      val decompiler = ClassFileDecompilers.getInstance().find(file, ClassFileDecompilers.Light::class.java)
      if (decompiler !is IdeaDecompiler) {
        return
      }

      TASK_KEY.set(file, ApplicationManager.getApplication().executeOnPooledThread(Callable { decompiler.decompile(file) }))

      val title = IdeaDecompilerBundle.message("legal.notice.title", StringUtil.last(file.path, 40, true))
      val message = IdeaDecompilerBundle.message("legal.notice.text")
      val result = LegalNoticeDialog.build(title, message)
        .withCancelText(IdeaDecompilerBundle.message("legal.notice.action.postpone"))
        .withCustomAction(IdeaDecompilerBundle.message("legal.notice.action.reject"), DECLINE_EXIT_CODE)
        .show()
      when (result) {
        DialogWrapper.OK_EXIT_CODE -> {
          showNotice = false
          PropertiesComponent.getInstance().setValue(LEGAL_NOTICE_ACCEPTED_KEY, true)
          ApplicationManager.getApplication().invokeLater { FileContentUtilCore.reparseFiles(file) }
        }

        DECLINE_EXIT_CODE -> {
          showNotice = false
          TASK_KEY.set(file, null)

          val id = PluginId.getId("org.jetbrains.java.decompiler")
          PluginManagerCore.disablePlugin(id)

          (PluginManagerCore.getPlugin(id) as? PluginMainDescriptor)?.let { plugin ->
            service<CoreUiCoroutineScopeHolder>().coroutineScope.launch {
              if (DynamicPlugins.checkCanUnloadWithoutRestart(plugin)) {
                withContext(Dispatchers.EDT) {
                  DynamicPlugins.unloadPlugin(plugin)
                }
              }
            }
          }
        }

        POSTPONE_EXIT_CODE -> {
          TASK_KEY.set(file, null)
        }
      }
    }
  }

  override fun accepts(file: VirtualFile): Boolean = true

  override fun getText(file: VirtualFile): CharSequence =
    if (ApplicationManager.getApplication().isUnitTestMode || PropertiesComponent.getInstance().isValueSet(LEGAL_NOTICE_ACCEPTED_KEY)) {
      TASK_KEY.pop(file)?.get() ?: decompile(file)
    }
    else {
      ClsFileImpl.decompile(file)
    }

  private fun decompile(file: VirtualFile): CharSequence {
    val app = ApplicationManager.getApplication()
    if (app.isEAP && app.isInternal && Registry.`is`("decompiler.assert.thread")) {
      if ((app.isDispatchThread || app.isWriteAccessAllowed) && !BinaryFileTypeDecompilers.getInstance().isAllowedDecompilerSlowOperation) {
        thisLogger().error("Decompiler must not be called with write access (file=${file.path})")
      }
    }

    ProgressManager.getInstance().progressIndicator?.let { indicator ->
      indicator.text = IdeaDecompilerBundle.message("decompiling.progress", file.name)
    }

    try {
      val mask = "${file.nameWithoutExtension}$"
      val files = listOf(file) + file.parent.children.filter { it.name.startsWith(mask) && it.fileType === JavaClassFileType.INSTANCE }

      val options: MutableMap<String, Any> = IdeaDecompilerSettings.getInstance().state.preset.options.toMutableMap()
      if (Registry.`is`("decompiler.use.line.mapping")) {
        options[IFernflowerPreferences.BYTECODE_SOURCE_MAPPING] = "1"
      }
      if (Registry.`is`("decompiler.dump.original.lines")) {
        options[IFernflowerPreferences.DUMP_ORIGINAL_LINES] = "1"
      }
      options[IFernflowerPreferences.MAX_DIRECT_NODES_COUNT] = AdvancedSettings.getInt("decompiler.max.direct.nodes.count")
      options[IFernflowerPreferences.MAX_DIRECT_VARIABLE_NODE_COUNT] = AdvancedSettings.getInt("decompiler.max.variable.nodes.count")

      val provider = MyBytecodeProvider(files)
      val saver = MyResultSaver()

      val maxSecProcessingMethod = options[IFernflowerPreferences.MAX_PROCESSING_METHOD]?.toString()?.toIntOrNull() ?: 0
      val decompiler = BaseDecompiler(provider, saver, options, IdeaLogger(), IdeaCancellationManager(maxSecProcessingMethod))
      files.forEach { decompiler.addSourceFile(java.io.File(it.path)) }
      try {
        decompiler.decompileContext()
      }
      catch (e: CancellationManager.CanceledException) {
        val cause = e.cause
        if (cause != null) {
          throw cause
        }
        throw e
      }

      val mapping = saver.mapping
      if (mapping != null) {
        file.putUserData(LineNumbersMapping.LINE_NUMBERS_MAPPING_KEY, LineNumbersMapping.ArrayBasedMapping(mapping))
      }
      file.putUserData(ORIGINAL_METHOD_NAMES_KEY, saver.originalMethodNames.ifEmpty { null })

      return saver.result
    }
    catch (e: ProcessCanceledException) {
      throw e
    }
    catch (e: Exception) {
      when {
        e is IdeaLogger.InternalException && e.cause is IOException -> {
          thisLogger().warn(file.url, e)
          return Strings.EMPTY_CHAR_SEQUENCE
        }
        ApplicationManager.getApplication().isUnitTestMode && e !is ClassFormatException -> throw AssertionError(file.url, e)
        else -> throw CannotDecompileException(file.url, e)
      }
    }
  }

  private class MyBytecodeProvider(files: List<VirtualFile>) : IBytecodeProvider {
    private val pathMap = files.associateBy { java.io.File(it.path).absolutePath }
    private val bytecodeCache = ConcurrentHashMap<String, ByteArray>()

    override fun getBytecode(externalPath: String, internalPath: String?): ByteArray {
      val file = pathMap[externalPath] ?: throw AssertionError(externalPath + " not in " + pathMap.keys)
      return bytecodeCache.getOrPut(externalPath) {
        BYTECODE_RELAY.accessDiskWithCheckCanceled(file)
      }
    }
  }

  private class MyResultSaver : IResultSaver {
    var result = ""
    var mapping: IntArray? = null
    var originalMethodNames: Map<String, Map<String, String>> = emptyMap()

    override fun saveClassFile(path: String, qualifiedName: String, entryName: String, content: String, mapping: IntArray?) {
      saveClassFile(path, qualifiedName, entryName, content, mapping, emptyMap())
    }

    override fun saveClassFile(
      path: String,
      qualifiedName: String,
      entryName: String,
      content: String,
      mapping: IntArray?,
      originalMethodNames: Map<String, Map<String, String>>,
    ) {
      if (result.isEmpty()) {
        result = content
        this.mapping = mapping
        this.originalMethodNames = originalMethodNames
      }
    }

    override fun saveFolder(path: String) {}

    override fun copyFile(source: String, path: String, entryName: String) {}

    override fun createArchive(path: String, archiveName: String, manifest: Manifest) {}

    override fun saveDirEntry(path: String, archiveName: String, entryName: String) {}

    override fun copyEntry(source: String, path: String, archiveName: String, entry: String) {}

    override fun saveClassEntry(path: String, archiveName: String, qualifiedName: String, entryName: String, content: String) {}

    override fun closeArchive(path: String, archiveName: String) {}
  }

  private fun <T> Key<T>.pop(holder: UserDataHolder): T? {
    val value = get(holder)
    if (value != null) set(holder, null)
    return value
  }
}
