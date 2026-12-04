// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.projectView.tests

import com.intellij.ide.FileSelectInContext
import com.intellij.ide.projectView.impl.ProjectViewState
import com.intellij.ide.scopeView.NamedScopeFilter
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.packageDependencies.DependencyValidationManager
import com.intellij.platform.projectView.backend.impl.scope.ScopePaneModel
import com.intellij.platform.projectView.frontend.pane.FrontendProjectViewPaneAggregator
import com.intellij.platform.projectView.pane.ProjectViewPaneId
import com.intellij.platform.projectView.pane.SelectInRequestDTO
import com.intellij.platform.projectView.pane.serialize
import com.intellij.psi.search.scope.ProjectFilesScope
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Compact Directories in a scope pane, with `org/example/Hello.txt` under a source root.
 *
 * The directories under a source root are packages, so the compacted node is `org.example`.
 * The tests need the Java plugin for the package icons, the same as [ProjectViewPaneCompactPackagesTest].
 */
@TestApplication
internal class ProjectViewScopePaneCompactDirectoriesTest : AbstractProjectViewPaneTest() {
  companion object {
    private const val COMPACTED_TREE = """
      pvScopeCompact
       <content root>
        org.example
         Hello.txt
    """

    private const val SPLIT_TREE = """
      pvScopeCompact
       <content root>
        org
         example
          Hello.txt
         pack
          World.txt
    """
  }

  // Instance-level fixtures, because a test changes the files of its project.
  // Opened, because Select In works only in an initialized project.
  private val project = projectFixture(pathFixture = tempPathFixture(subdirName = "pvScopeCompact"), openAfterCreation = true)
  private val srcRoot = project.moduleFixture(name = "pvScopeCompact").sourceRootFixture(
    isTestSource = false,
    pathFixture = tempPathFixture(subdirName = "src"),
    blueprintResourcePath = projectViewTestDataPath(
      ProjectViewScopePaneCompactDirectoriesTest::class.java,
      "platform/projectView/tests/testData/paneTreeCompactPackages",
    ),
  )

  @BeforeEach
  fun setUpOptions() {
    val state = ProjectViewState.getInstance(project.get())
    state.showModules = false
    state.compactDirectories = true
  }

  @Test
  fun `a scope pane shows a chain of single directories as one node`() = timeoutRunBlocking(PANE_TEST_TIMEOUT) {
    srcRoot.get()
    withProjectViewPane(project.get(), projectFilesScopePaneId()) { pane ->
      pane.assertTreeWithContentRoot(COMPACTED_TREE)
    }
  }

  @Test
  fun `a new sibling directory splits the compacted node`() = timeoutRunBlocking(PANE_TEST_TIMEOUT) {
    val src = srcRoot.get().virtualFile
    withProjectViewPane(project.get(), projectFilesScopePaneId()) { pane ->
      pane.assertTreeWithContentRoot(COMPACTED_TREE)
      edtWriteAction {
        VfsUtil.createDirectoryIfMissing(src, "org/pack").createChildData(this@ProjectViewScopePaneCompactDirectoriesTest, "World.txt")
      }
      waitUntilAssertSucceeds("'org.example' should have split into 'org' with 'example' and 'pack'", PANE_TEST_WAIT_TIMEOUT) {
        pane.assertTreeWithContentRoot(SPLIT_TREE)
      }
    }
  }

  @Test
  fun `Select In finds a file under the compacted node`() = timeoutRunBlocking(PANE_TEST_TIMEOUT) {
    val hello = srcRoot.get().virtualFile.findFileByRelativePath("org/example/Hello.txt")!!
    val paneId = projectFilesScopePaneId()
    val aggregator = FrontendProjectViewPaneAggregator.getInstance(project.get())
    withProjectViewPane(project.get(), paneId) { pane ->
      pane.select()
      pane.assertTreeWithContentRoot(COMPACTED_TREE)
      val compactedId = pane.findLoadedNode("org.example")!!.projectViewNode.id
      val helloId = pane.findLoadedNode("Hello.txt")!!.projectViewNode.id

      val context = FileSelectInContext(project.get(), hello)
      val path = aggregator.findNodeForSelectIn(SelectInRequestDTO(paneId = paneId, contextDTO = context.serialize(), context = context))

      assertEquals(paneId, path?.paneId, "Hello.txt is in the project files scope, but the found path is $path")
      assertTrue(compactedId in path!!.nodeIds, "The found path doesn't go through 'org.example': $path")
      assertEquals(helloId, path.nodeIds.last(), "The found path doesn't end at Hello.txt: $path")
    }
  }

  private fun projectFilesScopePaneId(): ProjectViewPaneId {
    val holder = DependencyValidationManager.getInstance(project.get())
    return ScopePaneModel.paneId(NamedScopeFilter(holder, holder.scopes.first { it is ProjectFilesScope }))
  }
}
