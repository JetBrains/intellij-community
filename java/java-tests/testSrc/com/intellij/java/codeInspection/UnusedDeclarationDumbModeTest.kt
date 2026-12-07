// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInspection

import com.intellij.analysis.AnalysisScope
import com.intellij.codeInspection.GlobalInspectionContext
import com.intellij.codeInspection.GlobalInspectionTool
import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.ProblemDescriptionsProcessor
import com.intellij.codeInspection.ex.EntryPointsManagerBase
import com.intellij.codeInspection.ex.GlobalInspectionToolWrapper
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.InspectionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.createGlobalContextForTool
import com.intellij.testFramework.javaInspectionProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.concurrency.AppExecutorUtil
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

@TestApplication
class UnusedDeclarationDumbModeTest {
  companion object {
    private val projectFixture = javaInspectionProjectFixture()
  }

  private val unusedDeclaration = unusedDeclarationFixture(projectFixture)

  @Test
  fun `entry point pattern when indexing starts after the reference graph`() {
    val inspection = unusedDeclaration.get().inspection
    val project = inspection.fixture.project
    val toolWrapper = unusedDeclaration.get().toolWrapper
    unusedDeclaration.get().tool.sharedLocalInspectionTool.LOCAL_VARIABLE = false
    unusedDeclaration.get().tool.sharedLocalInspectionTool.PARAMETER = false
    val patterns = EntryPointsManagerBase.getInstance(project).patterns
    patterns.add(EntryPointsManagerBase.ClassPattern().apply {
      pattern = "Foo"
      method = "entry"
    })
    val dumbModeStarter = DumbModeStarter()
    try {
      runInEdtAndWait {
        val folderName = "deadCode/accessibleFromEntryPoint"
        val srcDir = inspection.fixture.copyDirectoryToProject("$folderName/src", "")
        val scope = inspection.createAnalysisScope(srcDir)
        val context = createGlobalContextForTool(scope, project, listOf(toolWrapper, GlobalInspectionToolWrapper(dumbModeStarter)))
        try {
          IndexingTestUtil.waitUntilIndexesAreReady(project)
          context.doInspections(scope)
          PlatformTestUtil.waitWithEventsDispatching("The inspection did not finish", { context.isFinished }, 30)
          assertTrue(dumbModeStarter.isStarted, "The dumb mode did not start")
          InspectionTestUtil.compareToolResults(context, false, inspection.fixture.testDataPath + "/" + folderName, listOf(toolWrapper))
        }
        finally {
          context.cleanup()
        }
      }
    }
    finally {
      dumbModeStarter.endDumbMode()
      patterns.clear()
    }
  }
}

/**
 * Starts the dumb mode in the global tools phase, after the reference graph is complete.
 * It starts the dumb mode only once and ends it one second later.
 */
private class DumbModeStarter : GlobalInspectionTool() {
  @Volatile
  private var token: DumbModeTestUtils.EternalTaskShutdownToken? = null

  @Volatile
  var isStarted: Boolean = false
    private set

  override fun getShortName(): String = "DumbModeStarter"

  override fun getDisplayName(): String = "Dumb mode starter"

  override fun getGroupDisplayName(): String = "Test"

  override fun isReadActionNeeded(): Boolean = false

  override fun runInspection(
    scope: AnalysisScope,
    manager: InspectionManager,
    globalContext: GlobalInspectionContext,
    problemDescriptionsProcessor: ProblemDescriptionsProcessor,
  ) {
    if (isStarted) return
    isStarted = true
    token = DumbModeTestUtils.startEternalDumbModeTask(globalContext.project)
    // The test runs the inspection in a modal progress on the EDT, so a background thread ends the dumb mode.
    AppExecutorUtil.getAppScheduledExecutorService().schedule({ endDumbMode() }, 1, TimeUnit.SECONDS)
  }

  fun endDumbMode() {
    token?.close()
    token = null
  }
}
