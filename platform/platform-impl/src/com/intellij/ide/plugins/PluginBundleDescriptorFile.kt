// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
/** A downloaded descriptor and its original bytes. */
internal class PluginBundleDescriptorFile private constructor(
  val descriptor: PluginBundleDescriptor,
  private val content: ByteArray,
) {
  fun writeTo(path: Path) {
    Files.write(path, content)
  }

  companion object {
    fun read(input: InputStream): PluginBundleDescriptorFile {
      val content = input.readAllBytes()
      val descriptor = PluginBundleDescriptorReader.read(content.inputStream())
      return PluginBundleDescriptorFile(descriptor, content)
    }
  }
}
