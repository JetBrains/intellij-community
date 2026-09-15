// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.open

import com.intellij.gradle.xdl.XdlFileTypes
import com.intellij.gradle.xdl.sync.XdlBuildLayout
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.jetbrains.plugins.gradle.autolink.GradleUnlinkedProjectAware
import org.jetbrains.plugins.gradle.service.project.open.canOpenGradleProject
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class XdlProjectOpenIntegrationTest : BasePlatformTestCase() {

  /** A build that uses XDL only. */
  private lateinit var xdlRoot: Path

  /** The same layout with a Groovy settings script. It is the control for every XDL assertion. */
  private lateinit var groovyRoot: Path

  override fun setUp() {
    super.setUp()
    val tmp = Files.createTempDirectory("xdl-open-test")

    xdlRoot = tmp.resolve("xdl-app").createDirectories()
    xdlRoot.resolve(XdlFileTypes.SETTINGS_SCRIPT_NAME).writeText("settings { include [\"app\"] }")
    xdlRoot.resolve(XdlFileTypes.PROJECT_SCRIPT_NAME).writeText("project { }")
    val subproject = xdlRoot.resolve("app").createDirectories()
    subproject.resolve(XdlFileTypes.PROJECT_SCRIPT_NAME).writeText("project { }")

    groovyRoot = tmp.resolve("groovy-app").createDirectories()
    groovyRoot.resolve("settings.gradle").writeText("rootProject.name = 'groovy-app'")
    groovyRoot.resolve("build.gradle").writeText("plugins { id 'java' }")
  }

  private fun vfs(path: Path): VirtualFile =
    LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path) ?: error("Not in the VFS: $path")

  fun `test IDEA opens a directory that holds only an XDL settings script as a Gradle project`() {
    assertTrue(
      "A Groovy build must open as a Gradle project",
      canOpenGradleProject(vfs(groovyRoot)),
    )

    assertTrue(
      "IDEA must recognise ${XdlFileTypes.SETTINGS_SCRIPT_NAME} as a Gradle build, otherwise the build is never" +
      " linked, Gradle import never runs, and the XDL manifest is never written",
      canOpenGradleProject(vfs(xdlRoot)),
    )
  }

  fun `test a single XDL build script is enough to open the directory`() {
    // A build can declare its subprojects in the settings script alone, so a subproject holds only a build script.
    val subproject = xdlRoot.resolve("app")

    assertTrue(
      "A directory that holds ${XdlFileTypes.PROJECT_SCRIPT_NAME} must open as a Gradle project",
      canOpenGradleProject(vfs(subproject)),
    )
  }

  fun `test an XDL settings script is a Gradle build file for the link offer`() {
    val unlinkedProjectAware = GradleUnlinkedProjectAware()

    // The control first, again.
    assertTrue(
      "A Groovy settings script must raise the link offer",
      unlinkedProjectAware.isBuildFile(project, vfs(groovyRoot.resolve("settings.gradle"))),
    )

    assertTrue(
      "IDEA must offer to link a build found through ${XdlFileTypes.SETTINGS_SCRIPT_NAME}",
      unlinkedProjectAware.isBuildFile(project, vfs(xdlRoot.resolve(XdlFileTypes.SETTINGS_SCRIPT_NAME))),
    )
  }

  fun `test a Gradle build file extension covers an XDL script`() {
    // The autolink scan only watches these extensions, so an absent one hides every XDL script from it.
    val extensions = GradleUnlinkedProjectAware().buildFileExtensions()

    assertTrue(
      "No Gradle build file extension matches ${XdlFileTypes.SETTINGS_SCRIPT_NAME}." +
      " Known extensions: ${extensions.joinToString()}",
      extensions.any { XdlFileTypes.SETTINGS_SCRIPT_NAME.endsWith(it) },
    )
    assertTrue(
      "No Gradle build file extension matches ${XdlFileTypes.PROJECT_SCRIPT_NAME}." +
      " Known extensions: ${extensions.joinToString()}",
      extensions.any { XdlFileTypes.PROJECT_SCRIPT_NAME.endsWith(it) },
    )
  }

  fun `test the plugin recognises the build root that IDEA must detect`() {
    // This passes today. It keeps the failures above pinned to the Gradle detection layer, not to the plugin's
    // own layout reader, and not to the fixture.
    assertTrue(XdlBuildLayout.isXdlBuild(xdlRoot))

    val fromSubproject = XdlBuildLayout.findBuildRoot(vfs(xdlRoot.resolve("app/${XdlFileTypes.PROJECT_SCRIPT_NAME}")))
    assertNotNull("The plugin must walk up to the settings script directory", fromSubproject)
    assertTrue(
      "Expected $xdlRoot but got $fromSubproject",
      Files.isSameFile(xdlRoot, fromSubproject!!),
    )
  }
}
