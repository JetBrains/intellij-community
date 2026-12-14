// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileChooser.impl.FileChooserUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesProvider
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.ProjectFrameUiPolicy
import com.intellij.openapi.wm.ex.guessProjectDirForUser
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.SystemProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.time.Duration.Companion.seconds

/**
 * A project with [ProjectFrameCapability.SUPPRESS_OWN_LOCATION] shows its directory in no text of the UI and offers it as
 * no location. A project below [INTERNAL_DIR] has the capability here, as the host of a JetBrains Light workspace has it.
 */
@TestApplication
internal class ProjectOwnLocationSuppressedTest {
  private val directoryFixture = tempPathFixture()
  private val disposable by disposableFixture()
  private val openedProjects = mutableListOf<Project>()

  @BeforeEach
  fun suppressLocationOfInternalProjects() {
    ExtensionTestUtil.maskExtensions(
      ProjectFrameCapabilitiesService.EP_NAME,
      listOf(object : ProjectFrameCapabilitiesProvider {
        override fun getCapabilities(project: Project): Set<ProjectFrameCapability> {
          val isInternal = project.basePath?.contains("/$INTERNAL_DIR/") == true
          return if (isInternal) setOf(ProjectFrameCapability.SUPPRESS_OWN_LOCATION) else emptySet()
        }

        override fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy? = null
      }),
      disposable,
    )
  }

  @AfterEach
  fun closeProjects() {
    for (project in openedProjects.asReversed()) {
      PlatformTestUtil.forceCloseProjectWithoutSaving(project)
    }
    openedProjects.clear()
  }

  @Test
  fun `the frame title of a project with no location has no path when another window has its name`(): Unit = timeoutRunBlocking(TEST_TIMEOUT) {
    val internal = open("$INTERNAL_DIR/same")
    val plain = open("plain/same")
    val titles = PlatformFrameTitleBuilder()

    assertThat(titles.getProjectTitle(internal)).isEqualTo("same")
    // the control: the same clash gives a plain project its path
    assertThat(titles.getProjectTitle(plain)).startsWith("same [").contains("plain")
  }

  @Test
  fun `the Window menu entry of a project with no location keeps its name when another entry has it`(): Unit = timeoutRunBlocking(TEST_TIMEOUT) {
    val internal = open("$INTERNAL_DIR/same")
    val otherInternal = open("$INTERNAL_DIR/other/same")
    val plain = open("plain/same")
    val group = ProjectWindowActionGroup()
    group.addProject(internal)
    group.addProject(otherInternal)
    group.addProject(plain)

    val texts = group.getChildren(ActionManager.getInstance()).filterIsInstance<ProjectWindowAction>()
      .associate { it.projectLocation.fileName.toString() + "@" + it.projectLocation.parent.fileName to it.templatePresentation.text }
    assertThat(texts["same@$INTERNAL_DIR"]).isEqualTo("same")
    assertThat(texts["same@other"]).isEqualTo("same")
    // the control: the plain entry tells itself apart by its location
    assertThat(texts["same@plain"]).isNotEqualTo("same").contains("plain")
  }

  @Test
  fun `a file chooser does not start in the directory of a project with no location`(): Unit = timeoutRunBlocking(TEST_TIMEOUT) {
    val internal = open("$INTERNAL_DIR/chooser")
    val plain = open("plain/chooser")
    val descriptor = FileChooserDescriptorFactory.createSingleFolderDescriptor()

    withContext(Dispatchers.EDT) {
      assertThat(FileChooserUtil.getProjectDir(internal)).isNull()
      assertThat(FileChooserUtil.hasProjectDirShortcut(internal)).isFalse()
      assertThat(guessProjectDirForUser(internal)).isNull()
      assertThat(FileChooserUtil.getFileToSelect(descriptor, internal, null)?.path)
        .isEqualTo(Path.of(SystemProperties.getUserHome()).invariantSeparatorsPathString)

      // the control
      assertThat(FileChooserUtil.getProjectDir(plain)?.path).isEqualTo(plain.basePath)
      assertThat(FileChooserUtil.hasProjectDirShortcut(plain)).isTrue()
      assertThat(FileChooserUtil.getFileToSelect(descriptor, plain, null)?.path).isEqualTo(plain.basePath)
    }
  }

  @Test
  fun `the project directory of a data context has no value for a project with no location`(): Unit = timeoutRunBlocking(TEST_TIMEOUT) {
    val internal = open("$INTERNAL_DIR/context")
    val plain = open("plain/context")

    withContext(Dispatchers.EDT) {
      assertThat(PlatformCoreDataKeys.PROJECT_FILE_DIRECTORY.getData(contextOf(internal))).isNull()
      // the control
      assertThat(PlatformCoreDataKeys.PROJECT_FILE_DIRECTORY.getData(contextOf(plain))?.path).isEqualTo(plain.basePath)
    }
  }

  @Test
  fun `a base path in another letter case is still the own directory of a project with no location`(): Unit = timeoutRunBlocking(TEST_TIMEOUT) {
    assumeFalse(SystemInfo.isFileSystemCaseSensitive, "A case-sensitive file system has a directory for each letter case")
    val directory = directory("$INTERNAL_DIR/chooser")
    val internal = openAt(directory.resolveSibling("CHOOSER"))

    withContext(Dispatchers.EDT) {
      // the file of the directory has the letter case of the file system, and the base path has the letter case of the open
      assertThat(internal.guessProjectDir()?.path).isNotEqualTo(internal.basePath).isEqualToIgnoringCase(internal.basePath)
      assertThat(guessProjectDirForUser(internal)).isNull()
      assertThat(FileChooserUtil.getProjectDir(internal)).isNull()
    }
  }

  private fun contextOf(project: Project) = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).build()

  private suspend fun open(relativePath: String): Project = openAt(directory(relativePath))

  private suspend fun directory(relativePath: String): Path = withContext(Dispatchers.IO) {
    directoryFixture.get().resolve(relativePath).createDirectories()
  }

  private suspend fun openAt(directory: Path): Project {
    val options = OpenProjectTask(createTestOpenProjectOptions()) { isNewProject = true }
    val project = checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(directory, options)) { "No project opened at $directory" }
    openedProjects.add(project)
    return project
  }
}

private const val INTERNAL_DIR = "internal"

// each test opens up to three projects
private val TEST_TIMEOUT = 120.seconds
