// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.projectView.tests

import com.intellij.openapi.application.edtWriteAction
import com.intellij.platform.projectView.frontend.impl.ChildrenState
import com.intellij.platform.projectView.impl.project.ProjectPaneModel
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The expansion of a directory that appears in a parent with loaded children (IJPL-263191).
 *
 * The pane adds such a directory to the parent as one new node.
 * An expansion of that node must end with its children, also when it has no children.
 *
 * A local empty directory is a leaf, so a user cannot expand it.
 * A remote empty directory is not a leaf (see `PsiDirectoryNode.isAlwaysShowPlus`), so a user can expand it in Light or in WSL.
 * The test sends the request of an expansion directly, so it needs no remote file system.
 *
 * Kept apart from [ProjectViewPaneTest] because the test changes its project.
 */
@TestApplication
internal class ProjectViewPaneNewDirectoryTest : AbstractProjectViewPaneTest() {
  companion object {
    private const val BLUEPRINT = "platform/projectView/tests/testData/paneTreeExample"
  }

  private val project = projectFixture(pathFixture = tempPathFixture(subdirName = "pvNewDirectory"))
  private val srcRoot = project.moduleFixture(name = "pvNewDirectory").sourceRootFixture(
    isTestSource = false,
    pathFixture = tempPathFixture(subdirName = "src"),
    blueprintResourcePath = projectViewTestDataPath(ProjectViewPaneNewDirectoryTest::class.java, BLUEPRINT),
  )

  @Test
  fun `expanding a new empty directory loads its children`() = timeoutRunBlocking(PANE_TEST_TIMEOUT) {
    val src = srcRoot.get().virtualFile // materialize the project + module + source root
    withProjectViewPane(project.get(), ProjectPaneModel.ID) { pane ->
      // Load the children of 'src' first. Only a parent with loaded children gets the new directory as one new node.
      pane.assertTree(
        """
        pvNewDirectory
         src
          sub
           World.txt
          Hello.txt
         External Libraries
        """
      )

      edtWriteAction { src.createChildDirectory(this@ProjectViewPaneNewDirectoryTest, "empty") }
      waitUntil("the new directory should have appeared in the tree", PANE_TEST_WAIT_TIMEOUT) {
        pane.findLoadedNode("empty") != null
      }

      pane.expandNode(pane.findLoadedNode("empty")!!)
      waitUntil("the children of the new directory should have loaded", PANE_TEST_WAIT_TIMEOUT) {
        pane.findLoadedNode("empty")?.childrenState == ChildrenState.LOADED
      }
      assertEquals(0, pane.findLoadedNode("empty")!!.childCount, "the child nodes of the new directory, a loading node included")
    }
  }
}
