// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.alsoWin.pyproject

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.pyproject.model.api.ModelRebuiltListener
import com.intellij.python.pyproject.model.api.cleanupPyProjectBasedModules
import com.intellij.python.pyproject.model.internal.MODEL_REBUILD
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraphService
import com.intellij.python.pyproject.model.internal.host.module.ModuleHost
import com.intellij.python.pyproject.model.internal.platformBridge.rebuildPyProjectModelForTest
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.io.write
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Tests that the "model rebuilt" notice comes only after the graph holds the write of the model. */
@TestApplication
@Subsystems.IDE
@Layers.Functional
internal class PyModelRebuiltNoticeTest {
  private val pathFixture = tempPathFixture()
  private val projectFixture = projectFixture(pathFixture)

  @BeforeEach
  fun writeTomls(): Unit = timeoutRunBlocking {
    for (member in listOf("foo", "bar")) {
      pathFixture.get().resolve(member).resolve(PY_PROJECT_TOML).write("""
        [project]
        name = "$member"
      """.trimIndent())
    }
  }

  @Test
  fun `the notice of a rebuild comes when the graph holds the new modules`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val notices = recordNotices(project, disposable)

    rebuildPyProjectModelForTest(project)

    assertThat(notices).describedAs("one notice for one rebuild").hasSize(1)
    val notice = notices.single()
    assertThat(notice.graphIsCurrent).describedAs("the graph at the notice must hold the write").isTrue()
    assertThat(notice.projectNames).contains("foo", "bar")
  }

  @Test
  fun `the cleanup sends one notice when the graph holds the cleanup`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    rebuildPyProjectModelForTest(project)
    val notices = recordNotices(project, disposable)

    cleanupPyProjectBasedModules(project)

    assertThat(notices).describedAs("one notice for one cleanup").hasSize(1)
    assertThat(notices.single().graphIsCurrent).describedAs("the graph at the notice must hold the cleanup").isTrue()
  }

  /** What a listener saw at a notice. */
  private class Notice(val graphIsCurrent: Boolean, val projectNames: List<String>)

  /** Each notice compares the published graph with a fresh read of the host. */
  private fun recordNotices(project: Project, disposable: Disposable): List<Notice> {
    val notices = CopyOnWriteArrayList<Notice>()
    project.messageBus.connect(disposable).subscribe(MODEL_REBUILD, ModelRebuiltListener {
      val published = PyProjectGraphService.getInstance(project).graph.value
      val current = ModuleHost(project).currentSnapshot.read()
      notices += Notice(published != null && published.isSameAs(current), published?.graph?.projects.orEmpty().map { it.name })
    })
    return notices
  }
}
