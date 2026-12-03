// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan

import com.intellij.modcommand.ModDeleteFile
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.ExactNameTempDirTestFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.fixtures.IdeaProjectTestFixture
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.fixtures.impl.TempDirTestFixtureImpl
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import java.util.concurrent.Callable

/** Runs [action] in a read action on a pooled thread, as [ModPlanRefactoring.plan] runs. */
internal fun <T> inBackground(action: () -> T): T {
  return PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(Callable { runReadActionBlocking(action) }))
}

internal fun deletedFiles(acceptedPlan: ModPlan.AcceptedPlan): List<VirtualFile> =
  acceptedPlan.execution.command.unpack().filterIsInstance<ModDeleteFile>().map { it.file() }

/**
 * Creates a [CodeInsightTestFixture] with a new module and a new temporary directory in the [projectFixture] project for each test.
 *
 * The module uses the directory as its content root and source root.
 * `configureByText`, `addFileToProject` and `createFile` keep the file name, as the light fixture of a JUnit 3 test does.
 * The tests compare the file names in the plans and in the logs.
 * Declare the result as an instance property.
 */
internal fun modPlanFixture(projectFixture: TestFixture<Project>): TestFixture<CodeInsightTestFixture> = testFixture("modPlanFixture") {
  val pathFixture = vfsDeletedTempPathFixture()
  val moduleFixture = projectFixture.moduleFixture(pathFixture, addPathToSourceRoot = true)
  val tempDir = pathFixture.init()
  // The editors of the test must close before the module is disposed.
  val fixture = codeInsightFixture(projectFixture, pathFixture) { project, _ ->
    ExactNameCodeInsightTestFixture(project, ExactNameTempDirTestFixture(tempDir))
  }.dependsOn(moduleFixture).init()
  initialized(fixture) {}
}

private class ExactNameCodeInsightTestFixture(project: IdeaProjectTestFixture, tempDir: TempDirTestFixtureImpl)
  : CodeInsightTestFixtureImpl(project, tempDir) {
  // The project fixture does not close the project after the test, so the pointers of the project are not disposed yet.
  override fun shouldTrackVirtualFilePointers(): Boolean = false
}
