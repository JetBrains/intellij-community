// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.quickFixes

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.ide.projectView.actions.MarkRootsManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.components.service
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.executeSomeCoroutineTasksAndDispatchAllInvocationEvents
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection
import com.jetbrains.python.module.PySourceRootDetectionService
import com.jetbrains.python.pyQuickFixFixture
import kotlinx.coroutines.CompletableDeferred
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/quickFixes/PyMarkDirectoryAsSourceRootQuickFixTest")
@Subsystems.QuickFixes
@Layers.Functional
internal class PyMarkDirectoryAsSourceRootQuickFixTest {
  private val quickFix by pyQuickFixFixture(moduleFixture)

  @BeforeEach
  fun setUp() {
    quickFix.fixture.copyDirectoryToProject("", "")
    // cleanupSourceRoots in tearDown modifies source roots, triggering async reindexing
    // that may not complete before the next test's checkHighlighting runs.
    IndexingTestUtil.waitUntilIndexesAreReady(quickFix.fixture.project)
    Registry.get("python.source.root.suggest.quickfix.auto.apply").setValue(true)
    Registry.get("python.source.root.suggest.quickfix").setValue(true)
  }

  @AfterEach
  fun tearDown() {
    cleanupSourceRoots()
    quickFix.fixture.project.service<PySourceRootDetectionService>().resetState()
  }

  private fun cleanupSourceRoots() {
    WriteAction.run<Throwable> {
      val moduleRootManager = ModuleRootManager.getInstance(quickFix.fixture.module)
      val defaultRoot = sourceRoot()
      val sourceRootsToCleanUp = moduleRootManager.sourceRoots.filter {
        it != defaultRoot
      }

      val model = ModuleRootManager.getInstance(quickFix.fixture.module).modifiableModel
      sourceRootsToCleanUp.forEach { sourceRoot ->
        val entry = MarkRootsManager.findContentEntry(model, sourceRoot) ?: return@forEach
        val toRemove = entry.sourceFolders.firstOrNull { it.file == this || it.url == sourceRoot.url }
        if (toRemove != null) {
          entry.removeSourceFolder(toRemove)
        }
      }
      model.commit()
    }
  }

  @Test
  fun testNoChangesBecauseFeatureDisabled() {
    Registry.get("python.source.root.suggest.quickfix").setValue(false)

    testSourceRoot(expectedSourceRootPaths = emptySet())
    openAndHighlightFile("mysrc/foo/abc_no_src.py")
    testSourceRoot(expectedSourceRootPaths = emptySet())
    findAndExecuteSourcesQuickFix(isQuickFixExpected = false)
    testSourceRoot(expectedSourceRootPaths = emptySet())
  }

  @Test
  fun testAutoFixDisabled() {
    Registry.get("python.source.root.suggest.quickfix.auto.apply").setValue(false)

    testSourceRoot(expectedSourceRootPaths = emptySet())
    openAndHighlightFile("mysrc/foo/abc.py")
    testSourceRoot(expectedSourceRootPaths = emptySet())
    findAndExecuteSourcesQuickFix(isQuickFixExpected = true)
    testSourceRoot(expectedSourceRootPaths = setOf("/src/mysrc"))
  }

  @Test
  fun testUpdatesSourceRootsAutomatically() {
    testSourceRoot(expectedSourceRootPaths = emptySet())
    openFileAndWaitForAutoApply("mysrc/foo/abc_auto.py")
    testSourceRoot(expectedSourceRootPaths = setOf("/src/mysrc"))
    // quick fix is not expected because it will be already automatically applied
    findAndExecuteSourcesQuickFix(isQuickFixExpected = false)
    testSourceRoot(expectedSourceRootPaths = setOf("/src/mysrc"))
  }

  @Test
  fun testDoesNotUpdateSourceRootsAutomaticallyIfWasHidden() {
    testSourceRoot(expectedSourceRootPaths = emptySet())
    openFileAndWaitForAutoApply("mysrc/foo/abc_auto.py")
    testSourceRoot(expectedSourceRootPaths = setOf("/src/mysrc"))

    // Now we remove detected source roots; they should not be added one more time automatically, only via quick fix
    cleanupSourceRoots()

    testSourceRoot(expectedSourceRootPaths = emptySet())
    openAndHighlightFile("mysrc/foo/abc.py")
    testSourceRoot(expectedSourceRootPaths = emptySet())
    // quick fix is expected because it does not matter if the source root was hidden before
    findAndExecuteSourcesQuickFix(isQuickFixExpected = true)
    testSourceRoot(expectedSourceRootPaths = setOf("/src/mysrc"))
  }

  @Test
  fun testNoQuickFixBecauseSourceRootNotFound() {
    testSourceRoot(expectedSourceRootPaths = emptySet())
    openAndHighlightFile("mysrc/foo/abc_no_src.py")
    testSourceRoot(expectedSourceRootPaths = emptySet())
    // quick fix is not expected because there is no source root to mark
    findAndExecuteSourcesQuickFix(isQuickFixExpected = false)
    testSourceRoot(expectedSourceRootPaths = emptySet())
  }

  @Test
  fun testNoQuickFixBecauseResolvedToFolderWithoutInitPy() {
    testSourceRoot(expectedSourceRootPaths = emptySet())
    openAndHighlightFile("mysrc/foo/abc_folder_no_init.py")
    testSourceRoot(expectedSourceRootPaths = emptySet())
    findAndExecuteSourcesQuickFix(isQuickFixExpected = true)
    testSourceRoot(expectedSourceRootPaths = setOf("/src/mysrc"))
  }

  @Test
  fun testNoQuickFixBecauseResolvedToFolderWithInitPy() {
    testSourceRoot(expectedSourceRootPaths = emptySet())
    openFileAndWaitForAutoApply("mysrc/foo/abc_folder_with_init.py")
    testSourceRoot(expectedSourceRootPaths = setOf("/src/mysrc"))
    // quick fix is not expected because it will be already automatically applied
    findAndExecuteSourcesQuickFix(isQuickFixExpected = false)
    testSourceRoot(expectedSourceRootPaths = setOf("/src/mysrc"))
  }

  private fun testSourceRoot(expectedSourceRootPaths: Set<String>) {
    assertEquals(expectedSourceRootPaths, detectedSourceRoots())
  }

  private fun detectedSourceRoots(): Set<String> {
    val moduleRootManager = ModuleRootManager.getInstance(quickFix.fixture.module)
    return moduleRootManager.sourceRoots.map {
      "/" + relativePath(it, sourceRoot().parent)
    }.toSet() - DEFAULT_ROOT
  }

  private fun openAndHighlightFile(pyFilePath: String) {
    quickFix.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    quickFix.fixture.configureByFile(pyFilePath)
    quickFix.fixture.checkHighlighting(true, false, false)
  }

  /**
   * Opens a file and triggers highlighting which fires async source root auto-apply,
   * then waits for the coroutine to complete before verifying the highlighting is clean.
   * See PY-88598.
   */
  private fun openFileAndWaitForAutoApply(pyFilePath: String) {
    quickFix.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    quickFix.fixture.configureByFile(pyFilePath)
    quickFix.fixture.doHighlighting()
    runInEdtAndWait {
      executeSomeCoroutineTasksAndDispatchAllInvocationEvents(quickFix.fixture.project)
    }
    IndexingTestUtil.waitUntilIndexesAreReady(quickFix.fixture.project)
    quickFix.fixture.checkHighlighting(true, false, false)
  }

  private fun findAndExecuteSourcesQuickFix(isQuickFixExpected: Boolean, filePath: String? = "mysrc/foo/abc.py") {
    val intentionAction = quickFix.fixture.filterAvailableIntentions(QUICK_FIX_NAME_BEGINNING)
    if (!isQuickFixExpected) {
      assertThat(intentionAction).isEmpty()
      return
    }
    assertThat(intentionAction).hasSize(1)
    launchAndAwaitSourceRoot(intentionAction[0], QUICK_FIX_SOURCE_ROOT)
    val filePathInSourceRoot = relativePath(quickFix.fixture.file.virtualFile, sourceRoot())
    quickFix.fixture.checkResultByFile(filePathInSourceRoot.removeSuffix(".py") + "_after.py", true)
  }

  /**
   * The quick fix adds the source root in a coroutine, after [CodeInsightTestFixture.launchAction] returns.
   * Waits until [sourceRootPath] is a source root of the module.
   */
  private fun launchAndAwaitSourceRoot(action: IntentionAction, sourceRootPath: String) {
    val sourceRootAdded = CompletableDeferred<Unit>()
    val connection = quickFix.fixture.project.messageBus.connect()
    try {
      connection.subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
        override fun rootsChanged(event: ModuleRootEvent) {
          if (sourceRootPath in detectedSourceRoots()) {
            sourceRootAdded.complete(Unit)
          }
        }
      })
      quickFix.fixture.launchAction(action)
      if (sourceRootPath in detectedSourceRoots()) {
        sourceRootAdded.complete(Unit)
      }
      timeoutRunBlocking(10.seconds) {
        sourceRootAdded.await()
      }
    }
    finally {
      connection.disconnect()
    }
  }

  /** The source root of the module: the `src` directory of the module fixture. */
  private fun sourceRoot(): VirtualFile = requireNotNull(quickFix.fixture.tempDirFixture.getFile(""))

  /**
   * The source root is in `temp:///` or in a temporary directory on the local file system.
   * A path relative to it does not depend on this location.
   */
  private fun relativePath(file: VirtualFile, ancestor: VirtualFile): String =
    requireNotNull(VfsUtilCore.getRelativePath(file, ancestor)) { "$file is not under $ancestor" }

  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()

    // A path from the parent of the source root
    private const val DEFAULT_ROOT = "/src"
    // The source root that the quick fix adds in each test
    private const val QUICK_FIX_SOURCE_ROOT = "/src/mysrc"
    // QFIX.add.source.root.for.unresolved.import.name
    private const val QUICK_FIX_NAME_BEGINNING = "Mark '"
  }
}
