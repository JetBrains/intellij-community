// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyInspectionFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.namespacePackages.PyNamespacePackagesService
import com.jetbrains.python.psi.LanguageLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.annotations.NonNls
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/inspections/PyRelativeImportInspection")
@Subsystems.Inspections
@Layers.Functional
class PyRelativeImportInspectionTest {
  private val inspection by pyInspectionFixture(moduleFixture, PyRelativeImportInspection::class.java)

  @BeforeEach
  fun setUp() {
    RegistryManager.getInstance().get("python.explicit.namespace.packages").resetToDefault()
  }

  @AfterEach
  fun tearDown() {
    RegistryManager.getInstance().get("python.explicit.namespace.packages").resetToDefault()
  }

  @Test
  fun testPlainDirectoryDottedImportDeleteDot() {
    doRelativeImportInspectionTest("$PLAIN_DIR/dottedImport.py", PyBundle.message("QFIX.change.to.same.directory.import"))
  }

  @Test
  fun testPlainDirectoryDottedImportMarkDirectory() {
    doRelativeImportInspectionTest("$PLAIN_DIR/dottedImport.py", PyBundle.message("QFIX.mark.as.namespace.package", PLAIN_DIR))
    val service = PyNamespacePackagesService.getInstance(inspection.fixture.module)
    val plainDirVirtualFile = inspection.fixture.findFileInTempDir(PLAIN_DIR)
    assertTrue(service.isMarked(plainDirVirtualFile))
  }

  @Test
  fun testPlainDirectoryInsidePackageInsidePlainDirectoryNoInspection() {
    doRelativeImportInspectionTest("$PLAIN_DIR/ordinaryPackage/nestedPlainDirectory/dottedImport.py")
  }

  @Test
  fun testNestedPlainDirectoryDottedImportMarkDirectory() {
    doRelativeImportInspectionTest("$PLAIN_DIR/nestedPlainDirectory/dottedImport.py", PyBundle.message("QFIX.mark.as.namespace.package",
                                                                                                       PLAIN_DIR))
    val service = PyNamespacePackagesService.getInstance(inspection.fixture.module)
    val plainDirVirtualFile = inspection.fixture.findFileInTempDir(PLAIN_DIR)
    val nestedPlainDirVirtualFile = inspection.fixture.findFileInTempDir("$PLAIN_DIR/nestedPlainDirectory")
    assertTrue(service.isMarked(plainDirVirtualFile))
    assertFalse(service.isMarked(nestedPlainDirVirtualFile))
    timeoutRunBlocking {
      assertTrue(readAction { service.isNamespacePackage(plainDirVirtualFile) })
      assertTrue(readAction { service.isNamespacePackage(nestedPlainDirVirtualFile) })
    }
  }

  @Test
  fun testNestedPlainDirectoryNoQuickFixChangeImportIfRelativeLevelMoreThanOne() {
    inspection.fixture.copyDirectoryToProject(inspection.getTestDirectoryPath(), "")
    val currentFile = inspection.fixture.configureFromTempProjectFile("$PLAIN_DIR/nestedPlainDirectory/script.py")
    inspection.configureInspection()
    inspection.assertProjectFilesNotParsed(currentFile)
    inspection.assertSdkRootsNotParsed(currentFile)
    assertThat(inspection.fixture.filterAvailableIntentions(PyBundle.message("QFIX.change.to.same.directory.import"))).isEmpty()
    assertThat(inspection.fixture.filterAvailableIntentions(PyBundle.message("QFIX.mark.as.namespace.package", PLAIN_DIR))).hasSize(1)
  }

  @Test
  fun testPlainDirectoryDottedImportRegistryOffNoInspection() {
    RegistryManager.getInstance().get("python.explicit.namespace.packages").setValue(false)
    inspection.doMultiFileTest("$PLAIN_DIR/dottedImport.py")
  }

  @Test
  fun testPlainDirectoryDottedImportFromDotTwoElementsWithAs() {
    doRelativeImportInspectionTest("$PLAIN_DIR/script.py", PyBundle.message("QFIX.change.to.same.directory.import"))
  }

  @Test
  fun testPlainDirectoryDottedImportFromTwoElementsWithAs() {
    doRelativeImportInspectionTest("$PLAIN_DIR/script.py", PyBundle.message("QFIX.change.to.same.directory.import"))
  }

  @Test
  fun testSourceRootDottedImportInspectionWithoutQuickFixes() {
    inspection.fixture.copyDirectoryToProject(inspection.getTestDirectoryPath(), "")
    inspection.runWithSourceRoots(listOf(inspection.fixture.findFileInTempDir("$PLAIN_DIR/sourceRoot"))) {
      val currentFile = inspection.fixture.configureFromTempProjectFile("$PLAIN_DIR/sourceRoot/script.py")
      inspection.configureInspection()
      inspection.assertProjectFilesNotParsed(currentFile)
      inspection.assertSdkRootsNotParsed(currentFile)
      assertThat(inspection.fixture.filterAvailableIntentions(PyBundle.message("QFIX.mark.as.namespace.package", PLAIN_DIR))).isEmpty()
      assertThat(inspection.fixture.filterAvailableIntentions(PyBundle.message("QFIX.mark.as.namespace.package", "$PLAIN_DIR/sourceRoot"))).isEmpty()
      assertThat(inspection.fixture.filterAvailableIntentions(PyBundle.message("QFIX.change.to.same.directory.import"))).isEmpty()
    }
  }

  @Test
  fun testNamespacePackageSameDirectoryImportNoInspection() {
    doNamespacePackageTest("$NAMESPACE_PACK_DIR/mod.py", NAMESPACE_PACK_DIR)
  }

  @Test
  fun testNamespacePackageDottedImportNoInspection() {
    doNamespacePackageTest("$NAMESPACE_PACK_DIR/mod.py", NAMESPACE_PACK_DIR)
  }

  @Test
  fun testNamespacePackageSameDirectoryImportRegistryOffNoInspection() {
    RegistryManager.getInstance().get("python.explicit.namespace.packages").setValue(false)
    doNamespacePackageTest("$NAMESPACE_PACK_DIR/mod.py", NAMESPACE_PACK_DIR)
  }

  @Test
  fun testNestedNamespacePackageSameDirectoryImportRegistryOffNoInspection() {
    RegistryManager.getInstance().get("python.explicit.namespace.packages").setValue(false)
    doNamespacePackageTest("$NAMESPACE_PACK_DIR/nestedNamespacePackage/mod.py", NAMESPACE_PACK_DIR)
  }

  @Test
  fun testNotMarkedNamespacePackageInsidePackageSameDirectoryImportNoInspection() {
    doNamespacePackageTest("$NAMESPACE_PACK_DIR/$ORDINARY_PACK_DIR/nestedNamespacePackage/mod.py", NAMESPACE_PACK_DIR)
  }

  @Test
  fun testOrdinaryPackageSameDirectoryImportNoInspection() {
    doRelativeImportInspectionTest("$ORDINARY_PACK_DIR/script.py")
  }

  @Test
  fun testOrdinaryPackageDottedImportNoInspection() {
    doRelativeImportInspectionTest("$ORDINARY_PACK_DIR/script.py")
  }

  @Test
  fun testPython2PlainDirectoryNoInspection() {
    inspection.runWithLanguageLevel(LanguageLevel.PYTHON27) {
      doRelativeImportInspectionTest("$PLAIN_DIR/script.py")
    }
  }

  private fun doRelativeImportInspectionTest(filename: String, hint: String? = null) {
    inspection.doMultiFileTest(filename)
    if (hint != null) {
      val intentionAction = inspection.fixture.findSingleIntention(hint)
      inspection.fixture.launchAction(intentionAction)
      inspection.fixture.checkHighlighting(true, false, true)
      inspection.fixture.checkResultByFile(filename, getExpectedFilePathAfterFix(filename), true)
    }
  }

  private fun doNamespacePackageTest(filename: String, directoryToMark: String, hint: String? = null) {
    inspection.fixture.copyDirectoryToProject(inspection.getTestDirectoryPath(), "")
    toggleNamespacePackageDirectory(directoryToMark)
    val currentFile = inspection.fixture.configureFromTempProjectFile(filename)
    inspection.configureInspection()
    inspection.assertProjectFilesNotParsed(currentFile)
    inspection.assertSdkRootsNotParsed(currentFile)
    if (hint != null) {
      val intentionAction = inspection.fixture.findSingleIntention(hint)
      inspection.fixture.launchAction(intentionAction)
      inspection.fixture.checkResultByFile(filename, getExpectedFilePathAfterFix(filename), true)
    }
  }

  private fun toggleNamespacePackageDirectory(directory: String): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      PyNamespacePackagesService
        .getInstance(inspection.fixture.module)
        .toggleMarkingAsNamespacePackage(inspection.fixture.findFileInTempDir(directory))
    }
  }

  private fun getExpectedFilePathAfterFix(originalFileName: String): @NonNls String =
    "${inspection.getTestDirectoryPath()}/${originalFileName.removeSuffix(".py")}_after.py"

  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
    private const val PLAIN_DIR = "plainDirectory"
    private const val NAMESPACE_PACK_DIR = "namespacePackage"
    private const val ORDINARY_PACK_DIR = "ordinaryPackage"
  }
}