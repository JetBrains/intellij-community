package org.jetbrains.intellij.build.impl

import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.NativeLibraryOverlay
import org.jetbrains.intellij.build.io.ZipEntryProcessorResult
import org.jetbrains.intellij.build.io.readZipFile
import java.nio.file.Path
import java.util.function.BiConsumer

/**
 * Copies the entries under [prefix] of the module library [libraryName] into the output of [targetModuleName].
 *
 * The copied entries skip the native handling of a library jar, so the patcher signs a macOS native itself,
 * as [NativeFileHandlerImpl] does for a library jar.
 */
@ApiStatus.Internal
class LibraryEntriesLayoutPatcher(
  @JvmField val libraryName: String,
  @JvmField val libraryModuleName: String,
  @JvmField val prefix: String,
  @JvmField val targetModuleName: String,
) : LayoutPatcher {
  override fun invoke(patcher: ModuleOutputPatcher, platformLayout: PlatformLayout, context: BuildContext) {
    val jars = context.outputProvider.findLibraryRoots(libraryName, moduleLibraryModuleName = libraryModuleName)
    if (jars.size != 1) {
      throw IllegalStateException("$libraryName is expected to have only one jar")
    }

    val nativeFileHandler = NativeFileHandlerImpl(context)
    val nativeOverlay = NativeLibraryOverlay(jars[0], nativeFileHandler)
    consumeDataByPrefix(jars[0], prefix) { name, data ->
      val content = if (nativeFileHandler.isNative(name)) {
        nativeOverlay.signedContent(name) ?: data
      }
      else {
        data
      }
      patcher.patchModuleOutput(moduleName = targetModuleName, path = name, content = content)
    }
  }
}

private fun consumeDataByPrefix(file: Path, prefixWithEndingSlash: String, consumer: BiConsumer<String, ByteArray>) {
  readZipFile(file) { name, dataSupplier ->
    if (name.startsWith(prefixWithEndingSlash)) {
      val buffer = dataSupplier()
      val array = ByteArray(buffer.remaining())
      buffer.get(array)
      consumer.accept(name, array)
    }
    ZipEntryProcessorResult.CONTINUE
  }
}
