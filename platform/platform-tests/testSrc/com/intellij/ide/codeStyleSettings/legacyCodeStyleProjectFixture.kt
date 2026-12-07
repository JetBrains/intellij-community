// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.codeStyleSettings

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.impl.ProjectServiceContainerCustomizer
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.JDOMUtil
import com.intellij.psi.codeStyle.LegacyCodeStyleSettingsManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.registerServiceInstance
import org.jetbrains.annotations.TestOnly
import java.nio.file.Path

private val LOG = logger<ProjectCodeStyleMigrationTest>()

/**
 * Creates a new project with a [LegacyCodeStyleSettingsManager] that holds the state of the file `<testName>.xml` in [testDataPath].
 * The test name has a lowercase first letter and no `test` prefix.
 *
 * The fixture registers the service before the project creates its services, so the project migrates the legacy state.
 */
@TestOnly
fun legacyCodeStyleProjectFixture(testDataPath: String): TestFixture<Project> {
  val tempPath = tempPathFixture()
  val pathWithLegacyManager = testFixture("legacyCodeStyleProjectPath") { context ->
    val xmlFile = Path.of(testDataPath, PlatformTestUtil.getTestName(context.testName, true) + ".xml")
    val disposable = Disposer.newDisposable("legacyCodeStyleProjectFixture")
    ProjectServiceContainerCustomizer.getEp().maskAll(listOf(object : ProjectServiceContainerCustomizer {
      override fun serviceRegistered(project: Project) {
        try {
          val legacyCodeStyleSettingsManager = LegacyCodeStyleSettingsManager()
          legacyCodeStyleSettingsManager.loadState(JDOMUtil.load(xmlFile))
          project.registerServiceInstance(LegacyCodeStyleSettingsManager::class.java, legacyCodeStyleSettingsManager)
        }
        catch (e: Exception) {
          LOG.error(e)
        }
      }
    }), disposable, false)
    val path = tempPath.init()
    initialized(path) {
      Disposer.dispose(disposable)
    }
  }
  return projectFixture(pathWithLegacyManager)
}
