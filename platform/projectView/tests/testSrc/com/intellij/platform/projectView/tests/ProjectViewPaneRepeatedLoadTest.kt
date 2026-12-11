// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.projectView.tests

import com.intellij.platform.projectView.frontend.impl.ChildrenState
import com.intellij.platform.projectView.impl.project.ProjectPaneModel
import com.intellij.platform.projectView.pane.ProjectViewNodeMoved
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * A request to load the children that the backend session has loaded already does not reload them.
 *
 * The frontend sends such a request on each expansion of a node, for example when Select In expands the ancestors of its target.
 * A reload computes the models of all the children again, and it sends a [ProjectViewNodeMoved] for each child.
 */
@TestApplication
internal class ProjectViewPaneRepeatedLoadTest : AbstractProjectViewPaneTest() {
  companion object {
    private const val BLUEPRINT = "platform/projectView/tests/testData/paneTreeExample"
    private val blueprint: Path by lazy { projectViewTestDataPath(ProjectViewPaneRepeatedLoadTest::class.java, BLUEPRINT) }

    private val project = projectFixture(pathFixture = tempPathFixture(subdirName = "pvRepeatedLoad"))
    private val module = project.moduleFixture(name = "pvRepeatedLoad")
    private val srcRoot = module.sourceRootFixture(
      isTestSource = false,
      pathFixture = tempPathFixture(subdirName = "src"),
      blueprintResourcePath = blueprint,
    )
  }

  @Test
  fun `a request for the loaded children does not reload them`() = timeoutRunBlocking(PANE_TEST_TIMEOUT) {
    srcRoot.get()
    withProjectViewPane(project.get(), ProjectPaneModel.ID) { pane ->
      val sub = pane.expand("pvRepeatedLoad", "src", "sub") // loads the children of 'src'
      val src = pane.expand("pvRepeatedLoad", "src")
      val movesBefore = pane.appliedEventCount(ProjectViewNodeMoved::class.java)

      pane.expandNode(src)
      // The backend handles the requests in order. So when the children of 'sub' arrive, the request for 'src' is done.
      pane.expandNode(sub)
      waitUntil("the children of 'sub' should have been loaded", PANE_TEST_WAIT_TIMEOUT) {
        sub.childrenState == ChildrenState.LOADED
      }
      assertEquals(movesBefore, pane.appliedEventCount(ProjectViewNodeMoved::class.java), "the moved nodes after the request for 'src'")
    }
  }
}
