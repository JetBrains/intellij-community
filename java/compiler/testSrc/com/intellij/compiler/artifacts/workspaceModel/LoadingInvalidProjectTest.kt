// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler.artifacts.workspaceModel

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.module.ConfigurationErrorDescription
import com.intellij.openapi.module.impl.ProjectLoadingErrorsHeadlessNotifier
import com.intellij.openapi.project.Project
import com.intellij.packaging.artifacts.ArtifactManager
import com.intellij.platform.bazel.runfiles.BazelLabel
import com.intellij.testFramework.common.BazelTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.nio.file.Paths

@TestApplication
class LoadingInvalidProjectTest {
  private val tempDirectory = tempPathFixture()

  @TestDisposable
  lateinit var disposable: Disposable
  private val errors = ArrayList<ConfigurationErrorDescription>()

  @BeforeEach
  fun setUp() {
    ProjectLoadingErrorsHeadlessNotifier.setErrorHandler(disposable, errors::add)
  }

  @Test
  fun `test duplicating artifacts`(): Unit = runBlocking {
    loadProjectAndCheckResults("duplicating-artifacts") { project ->
      val artifactsName = ReadAction.compute<String, Exception> { ArtifactManager.getInstance(project).artifacts.single().name }
      assertThat(artifactsName).isEqualTo("foo")
      assertThat(errors).isEmpty()
    }
  }

  private suspend fun loadProjectAndCheckResults(testDataDirName: String, checkProject: suspend (Project) -> Unit) {
    return com.intellij.testFramework.loadProjectAndCheckResults(
      projectPaths = listOf(testDataRoot.resolve("common"), testDataRoot.resolve(testDataDirName)),
      tempDir = tempDirectory.get(),
      checkProject = checkProject,
    )
  }

  companion object {
    private val testDataRoot: Path
      get() = if (BazelTestUtil.isUnderBazelTest) {
        BazelTestUtil.getFileFromBazelRuntime(BazelLabel.fromString("@community//platform/platform-tests:testData")).resolve("configurationStore/invalid")
      }
      else {
        Paths.get(PathManagerEx.getCommunityHomePath()).resolve("platform/platform-tests/testData/configurationStore/invalid")
      }
  }
}
