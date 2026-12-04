// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.projectView.tests

import com.intellij.ide.FileSelectInContext
import com.intellij.ide.projectView.impl.ProjectViewState
import com.intellij.ide.scopeView.NamedScopeFilter
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.impl.OpenFilesScope
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.packageDependencies.DependencyValidationManager
import com.intellij.platform.projectView.backend.impl.scope.ScopePaneModel
import com.intellij.platform.projectView.frontend.pane.FrontendProjectViewPaneAggregator
import com.intellij.platform.projectView.pane.ProjectViewPaneId
import com.intellij.platform.projectView.pane.SelectInRequestDTO
import com.intellij.platform.projectView.pane.serialize
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestApplication
internal class ProjectViewOpenFilesScopePaneTest : AbstractProjectViewPaneTest() {
  companion object {
    private const val BLUEPRINT = "platform/projectView/tests/testData/paneTreeExample"
    private val blueprint: Path by lazy { projectViewTestDataPath(ProjectViewOpenFilesScopePaneTest::class.java, BLUEPRINT) }

    // Opened, because Select In works only in an initialized project.
    private val project = projectFixture(pathFixture = tempPathFixture(subdirName = "pvOpenFilesScope"), openAfterCreation = true)
    private val module = project.moduleFixture(name = "pvOpenFilesScope")
    private val srcRoot = module.sourceRootFixture(
      isTestSource = false,
      pathFixture = tempPathFixture(subdirName = "src"),
      blueprintResourcePath = blueprint,
    )
  }

  private val fileEditorManager = project.fileEditorManagerFixture()

  @BeforeEach
  fun setUpOptions() {
    val state = ProjectViewState.getInstance(project.get())
    state.showModules = false
    state.showExcludedFiles = true
  }

  @Test
  fun `the open files scope pane shows an open file of an excluded directory`() = timeoutRunBlocking(PANE_TEST_TIMEOUT) {
    val (hello, excluded) = openHelloAndExcludedFiles()
    withProjectViewPane(project.get(), openFilesScopePaneId()) { pane ->
      val tree = pane.awaitTree { hello.name in it.names() }
      assertTrue(excluded.name in tree.names(), "The open files scope pane doesn't show ${excluded.name}:\n$tree")
    }
  }

  @Test
  fun `Select In finds an open file of an excluded directory in the open files scope pane`() = timeoutRunBlocking(PANE_TEST_TIMEOUT) {
    val (_, excluded) = openHelloAndExcludedFiles()
    val paneId = openFilesScopePaneId()
    val aggregator = FrontendProjectViewPaneAggregator.getInstance(project.get())
    aggregator.awaitPane(paneId)
    val context = FileSelectInContext(project.get(), excluded)
    val path = aggregator.findNodeForSelectIn(SelectInRequestDTO(paneId = paneId, contextDTO = context.serialize(), context = context))
    assertEquals(paneId, path?.paneId, "The open files scope pane doesn't find ${excluded.name}, the found path is $path")
  }

  private suspend fun openHelloAndExcludedFiles(): Pair<VirtualFile, VirtualFile> {
    val src = srcRoot.get().virtualFile
    val hello = src.findChild("Hello.txt")!!
    val excludedDir = src.findChild("excluded") ?: edtWriteAction { src.createChildDirectory(this, "excluded") }
    val excluded = excludedDir.findChild("Excluded.txt") ?: edtWriteAction { excludedDir.createChildData(this, "Excluded.txt") }
    if (!readAction { ProjectFileIndex.getInstance(project.get()).isExcluded(excludedDir) }) {
      PsiTestUtil.addExcludedRoot(module.get(), excludedDir)
    }
    withContext(Dispatchers.UiWithModelAccess) {
      fileEditorManager.get().openFile(hello, true)
      fileEditorManager.get().openFile(excluded, true)
    }
    return hello to excluded
  }

  private fun openFilesScopePaneId(): ProjectViewPaneId {
    val holder = DependencyValidationManager.getInstance(project.get())
    return ScopePaneModel.paneId(NamedScopeFilter(holder, holder.scopes.first { it is OpenFilesScope }))
  }

  private fun String.names(): List<String> = lines().map { it.trim() }
}
