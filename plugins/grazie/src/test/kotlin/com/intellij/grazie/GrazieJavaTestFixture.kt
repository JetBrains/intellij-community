// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.grazie

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly

@TestOnly
internal fun grazieJavaTestFixture(projectFixture: TestFixture<Project>): TestFixture<GrazieTestFixture> =
  testFixture("grazieJavaTestFixture") {
    val projectDescriptor = JavaLightProjectDescriptors.JAVA_LATEST as DefaultLightProjectDescriptor
    val grazie = grazieTestFixture(projectFixture, moduleTypeId = projectDescriptor.moduleTypeId).init()
    val module = grazie.fixture.module
    val sdk = projectDescriptor.sdk
    if (sdk != null) {
      WriteAction.runAndWait<RuntimeException> { ProjectJdkTable.getInstance().addJdk(sdk, grazie.testRootDisposable) }
      ModuleRootModificationUtil.setModuleSdk(module, sdk)
    }
    ModuleRootModificationUtil.updateModel(module) { projectDescriptor.configureModule(module, it, it.contentEntries.single()) }
    IndexingTestUtil.waitUntilIndexesAreReady(grazie.project)
    initialized(grazie) {}
  }
