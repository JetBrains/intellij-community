// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.shelf

import com.intellij.ide.impl.TrustedPaths
import com.intellij.ide.impl.TrustedPathsSettings
import com.intellij.ide.startup.impl.StartupManagerImpl
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.SystemProperty
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.replaceService
import com.intellij.util.io.createDirectories
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.joinAll
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

/**
 * The shelf XML is in the project directory, so the shelf manager must not load it before the project is trusted.
 */
@TestApplication
@SystemProperty(TrustedProjects.TRUST_HEADLESS_DISABLED_PROPERTY, "false")
class ShelveChangesManagerUntrustedProjectTest {
  @TempDir
  lateinit var tempDir: Path

  private lateinit var projectFile: Path
  private var project: Project? = null

  @BeforeEach
  fun setUp(@TestDisposable disposable: Disposable) {
    val application = ApplicationManager.getApplication()
    application.replaceService(TrustedPaths::class.java, TrustedPaths(), disposable)
    application.replaceService(TrustedPathsSettings::class.java, TrustedPathsSettings(), disposable)
    TrustedProjects.setProjectTrusted(tempDir, false)

    val baseDir = tempDir.resolve("project").createDirectories()
    projectFile = baseDir.resolve("p.ipr")
    val shelfDir = baseDir.resolve(".shelf").createDirectories()
    val patch = shelfDir.resolve("probe").createDirectories().resolve("shelved.patch")
    patch.writeText("content")
    shelfDir.resolve("probe.xml").writeText(
      """
      |<changelist name="probe" date="1000000000000">
      |  <option name="PATH" value="${FileUtil.toSystemIndependentName(patch.toString())}" />
      |  <option name="DESCRIPTION" value="probe" />
      |</changelist>
      """.trimMargin()
    )
  }

  @AfterEach
  fun closeProject() {
    project?.let { if (!it.isDisposed) PlatformTestUtil.forceCloseProjectWithoutSaving(it) }
  }

  @Test
  fun `the startup activity does not wait for the trust`() {
    val project = openProject()
    val activities = (StartupManager.getInstance(project) as StartupManagerImpl).getRunningProjectActivities()
      .filterKeys { it.simpleName == "ShelveChangeManagerProjectActivity" }

    timeoutRunBlocking(10.seconds) { activities.values.joinAll() }
    assertThat(ShelveChangesManager.getInstance(project).shelvedChangeLists).isEmpty()
  }

  @Test
  fun `init loads the shelf when the project becomes trusted`() {
    val project = openProject()
    val manager = ShelveChangesManager.getInstance(project)

    timeoutRunBlocking {
      val init = async(start = CoroutineStart.UNDISPATCHED) { manager.init() }

      TrustedProjects.setProjectTrusted(tempDir.resolve("other"), true)
      assertThat(init.isActive).describedAs("init after the trust of another path").isTrue()
      assertThat(manager.shelvedChangeLists).isEmpty()

      TrustedProjects.setProjectTrusted(project, true)
      init.await()
    }
    assertThat(manager.shelvedChangeLists).extracting<String> { it.description }.containsExactly("probe")
  }

  private fun openProject(): Project {
    val project = ProjectManagerEx.getInstanceEx().openProject(projectFile, createTestOpenProjectOptions())!!
    this.project = project
    assertThat(TrustedProjects.isProjectTrusted(project)).describedAs("the opened project").isFalse()
    return project
  }
}
