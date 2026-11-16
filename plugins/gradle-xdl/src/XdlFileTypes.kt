// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl

import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.annotations.Nls
import javax.swing.Icon

/**
 * XDL file types are deliberately *text-only*: they bind [PlainTextLanguage] as a secondary file type, so the IDE
 * gives them a normal text editor without this plugin contributing a lexer, parser, or PSI of its own.
 * Every language feature — highlighting via semantic tokens, diagnostics, completion, navigation, formatting —
 * is served by the `xdl-lsp` language server through the platform LSP client.
 */
sealed class XdlFileTypeBase(
  private val typeName: String,
  private val typeDescription: @Nls String,
  private val extension: String,
) : LanguageFileType(PlainTextLanguage.INSTANCE, /* secondary = */ true) {

  override fun getName(): String = typeName

  override fun getDisplayName(): @Nls String = typeDescription

  override fun getDescription(): @Nls String = typeDescription

  override fun getDefaultExtension(): String = extension

  override fun getIcon(): Icon? = XdlIcons.FileType
}

class XdlConfigFileType private constructor() :
  XdlFileTypeBase("XDL Configuration", XdlBundle.message("xdl.file.type.config.description"), EXTENSION) {
  companion object {
    const val EXTENSION: String = "xdl"

    @JvmStatic
    val INSTANCE: XdlConfigFileType = XdlConfigFileType()
  }
}

class XdlSchemaFileType private constructor() :
  XdlFileTypeBase("XDL Schema", XdlBundle.message("xdl.file.type.schema.description"), EXTENSION) {
  companion object {
    const val EXTENSION: String = "xdls"

    @JvmStatic
    val INSTANCE: XdlSchemaFileType = XdlSchemaFileType()
  }
}

object XdlFileTypes {
  /** LSP language id for a configuration document, per the XDL editor-setup contract. */
  const val CONFIG_LANGUAGE_ID: String = "xdl"

  /** LSP language id for a schema document, per the XDL editor-setup contract. */
  const val SCHEMA_LANGUAGE_ID: String = "xdls"

  const val SETTINGS_SCRIPT_NAME: String = "settings.gradle.xdl"
  const val PROJECT_SCRIPT_NAME: String = "build.gradle.xdl"

  fun isXdlFile(file: VirtualFile): Boolean = isConfig(file) || isSchema(file)

  fun isConfig(file: VirtualFile): Boolean =
    !file.isDirectory && XdlConfigFileType.EXTENSION.equals(file.extension, ignoreCase = true)

  fun isSchema(file: VirtualFile): Boolean =
    !file.isDirectory && XdlSchemaFileType.EXTENSION.equals(file.extension, ignoreCase = true)

  /** `settings.gradle.xdl` / `build.gradle.xdl` — a config that Gradle routes, as opposed to a standalone `.xdl`. */
  fun isGradleScript(file: VirtualFile): Boolean =
    isConfig(file) && file.name.endsWith(".gradle.xdl", ignoreCase = true)

  fun isSettingsScript(file: VirtualFile): Boolean =
    SETTINGS_SCRIPT_NAME.equals(file.name, ignoreCase = true)

  /** A plugin descriptor is `src/main/xdl/<plugin-id>.xdl`; its edits stale a consuming build's manifest. */
  fun isPluginDescriptor(file: VirtualFile): Boolean =
    isConfig(file) && !isGradleScript(file) && file.parent?.name == "xdl"

  fun languageIdFor(file: VirtualFile): String =
    if (isSchema(file)) SCHEMA_LANGUAGE_ID else CONFIG_LANGUAGE_ID
}
