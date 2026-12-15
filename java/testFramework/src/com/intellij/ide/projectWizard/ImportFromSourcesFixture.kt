// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.projectWizard

import com.intellij.ide.util.importProject.RootDetectionProcessor
import com.intellij.ide.util.projectWizard.AbstractStepWithProgress
import com.intellij.ide.util.projectWizard.WizardContext
import com.intellij.ide.util.projectWizard.importSources.impl.ProjectFromSourcesBuilderImpl
import com.intellij.openapi.Disposable
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.ModuleType
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ui.configuration.ModulesProvider
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.EmptyIcon
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File

/**
 * Imports a directory into a new project with no module, as the "Create from Existing Sources" wizard does.
 *
 * Create it with [importFromSourcesFixture].
 */
@TestOnly
class ImportFromSourcesFixture internal constructor(
  val project: Project,
  /** The test data directory of the test: the test data path of the fixture and the test name with a lowercase first letter. */
  val testDataDir: File,
  private val disposable: Disposable,
) {
  private var rootDir: File? = null

  /**
   * Imports [testDataDir].
   */
  fun importFromSources() {
    importFromSources(testDataDir)
  }

  /**
   * Detects the roots under [dir], runs the steps of each detector, and commits the modules to [project].
   * The base path of the import is [dir]. The steps run on the EDT.
   */
  fun importFromSources(dir: File) {
    rootDir = dir
    runInEdtAndWait {
      val builder = ProjectFromSourcesBuilderImpl(WizardContext(null, disposable), ModulesProvider.EMPTY_MODULES_PROVIDER)
      builder.setBaseProjectPath(dir.absolutePath)
      val map = RootDetectionProcessor.createRootsMap(RootDetectionProcessor.detectRoots(dir))
      builder.setupProjectStructure(map)
      for (detector in map.keySet()) {
        val steps = detector.createWizardSteps(builder, builder.getProjectDescriptor(detector), EmptyIcon.ICON_16)
        try {
          for (step in steps) {
            if (step is AbstractStepWithProgress<*>) {
              step.performStep()
            }
          }
        }
        finally {
          for (step in steps) {
            step.disposeUIResources()
          }
        }
      }
      builder.commit(project, null, ModulesProvider.EMPTY_MODULES_PROVIDER)
    }
  }

  /**
   * Asserts that [project] has one module, of the type [moduleType], and returns it.
   */
  fun assertOneModule(moduleType: ModuleType<*>): Module {
    val modules = ModuleManager.getInstance(project).modules
    assertEquals(1, modules.size) { modules.contentToString() }
    val module = modules[0]
    assertEquals(moduleType, ModuleType.get(module))
    return module
  }

  /**
   * Asserts that [module] has one content root, at [relativePath] in the directory of the last import.
   */
  fun assertOneContentRoot(module: Module, relativePath: String) {
    val expected = File(rootDir, relativePath)
    val urls = ModuleRootManager.getInstance(module).contentRootUrls
    assertEquals(1, urls.size) { urls.contentToString() }
    val actual = File(VfsUtilCore.urlToPath(urls[0]))
    assertEquals(expected.absolutePath, actual.absolutePath)
  }
}

/**
 * Creates an [ImportFromSourcesFixture] with a new opened project for each test. Declare it as an instance field.
 * [testDataPath] is the directory that holds a test data directory for each test.
 */
@TestOnly
fun importFromSourcesFixture(testDataPath: String): TestFixture<ImportFromSourcesFixture> =
  testFixture("importFromSourcesFixture") { context ->
    val project = projectFixture(openAfterCreation = true).init()
    val testName = PlatformTestUtil.getTestName(context.extensionContext.requiredTestMethod.name, true)
    val disposable = Disposer.newDisposable("importFromSourcesFixture")
    initialized(ImportFromSourcesFixture(project, File(testDataPath, testName), disposable)) {
      Disposer.dispose(disposable)
    }
  }
