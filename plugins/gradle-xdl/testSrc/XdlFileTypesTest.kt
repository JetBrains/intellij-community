// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * File classification drives three separate decisions: which LSP language id a document is announced under,
 * whether a document needs a synced manifest, and whether an edit stales one. Each distinction is load-bearing.
 */
class XdlFileTypesTest : BasePlatformTestCase() {

  private fun file(path: String, text: String = ""): VirtualFile =
    myFixture.addFileToProject(path, text).virtualFile

  fun `test schema and config files are recognised`() {
    val schema = file("demo.xdls", "root T { t { } }")
    val config = file("demo.xdl", "t { }")

    assertTrue(XdlFileTypes.isSchema(schema))
    assertFalse(XdlFileTypes.isConfig(schema))
    assertTrue(XdlFileTypes.isConfig(config))
    assertFalse(XdlFileTypes.isSchema(config))
    assertTrue(XdlFileTypes.isXdlFile(schema))
    assertTrue(XdlFileTypes.isXdlFile(config))
  }

  fun `test unrelated files are not XDL`() {
    assertFalse(XdlFileTypes.isXdlFile(file("build.gradle.kts", "")))
    assertFalse(XdlFileTypes.isXdlFile(file("notes.txt", "")))
    assertFalse(XdlFileTypes.isXdlFile(file("settings.gradle", "")))
    // The XDCL schema extension is gone; the toolkit writes and scans only `.xdls`.
    assertFalse(XdlFileTypes.isXdlFile(file("legacy.xdsl", "")))
  }

  fun `test language ids follow the toolkit contract`() {
    assertEquals("xdls", XdlFileTypes.languageIdFor(file("a.xdls")))
    assertEquals("xdl", XdlFileTypes.languageIdFor(file("b.xdl")))
    // A Gradle script rides the config language mapping like any other .xdl.
    assertEquals("xdl", XdlFileTypes.languageIdFor(file("sub/build.gradle.xdl")))
  }

  fun `test Gradle scripts are distinguished from standalone configs`() {
    assertTrue(XdlFileTypes.isGradleScript(file("settings.gradle.xdl", "settings { }")))
    assertTrue(XdlFileTypes.isGradleScript(file("app/build.gradle.xdl", "greetingApp { }")))
    // A standalone config resolves in the server's zero-config mode and needs no manifest.
    assertFalse(XdlFileTypes.isGradleScript(file("standalone.xdl", "t { }")))
  }

  fun `test the settings script is identified by name`() {
    assertTrue(XdlFileTypes.isSettingsScript(file("settings.gradle.xdl", "settings { }")))
    assertFalse(XdlFileTypes.isSettingsScript(file("app/build.gradle.xdl", "")))
  }

  fun `test a plugin descriptor is a bare config under an xdl directory`() {
    val descriptor = file("build-logic/src/main/xdl/com.example.greeting.xdl", "plugin { }")
    assertTrue(XdlFileTypes.isPluginDescriptor(descriptor))

    // A routed script in the same directory is not a descriptor.
    assertFalse(XdlFileTypes.isPluginDescriptor(file("build-logic/src/main/xdl/build.gradle.xdl", "")))
    // Nor is a schema.
    assertFalse(XdlFileTypes.isPluginDescriptor(file("build-logic/src/main/xdl/demo.xdls", "")))
    // Nor a config that lives elsewhere.
    assertFalse(XdlFileTypes.isPluginDescriptor(file("elsewhere/com.example.other.xdl", "")))
  }

  fun `test file types bind plain text so no parser is required`() {
    // The plugin contributes no lexer or PSI: language support is entirely server-side.
    assertTrue(XdlConfigFileType.INSTANCE.isSecondary)
    assertTrue(XdlSchemaFileType.INSTANCE.isSecondary)
    assertEquals("xdl", XdlConfigFileType.INSTANCE.defaultExtension)
    assertEquals("xdls", XdlSchemaFileType.INSTANCE.defaultExtension)
  }

  fun `test file types have distinct display names`() {
    assertEquals("XDL configuration", XdlConfigFileType.INSTANCE.displayName)
    assertEquals("XDL schema", XdlSchemaFileType.INSTANCE.displayName)
  }
}
