// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.requirements

import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.idea.TestFor
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.profile.codeInspection.InspectionProjectProfileManager
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyBundle
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.stubs.PyStubPackagesAdvertiser
import com.jetbrains.python.fixtures.pyDependencyFixture
import com.jetbrains.python.packaging.common.PythonPackage
import com.jetbrains.python.packaging.management.TestPackageManagerProvider
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestDataPath("\$CONTENT_ROOT/../testData/requirements/inspections")
@TestApplication
@Subsystems.PackagingRequirements
@Components.Inspection
@Layers.Functional
class PyStubPackagesAdvertiserTest {
  private val py by pyDependencyFixture("inspections")

  @Test
  fun testAdvertiseImportedPackageIfRequiredStubExists() {
    val provider = TestPackageManagerProvider()
      .withPackageInstalled(PythonPackage("pandas", "3.0.0", false))
      .withRepoPackagesVersions(mapOf("pandas" to listOf("3.0.0"), "pandas-stubs" to listOf("3.0.0")))
    py.initTestPackageManager(provider)


    doMultiFileTest("pandas_example.py")
    val highlightInfos = py.fixture.doHighlighting()
    assertThat(highlightInfos).hasSize(1)
    assertEquals(HighlightSeverity.WARNING, highlightInfos[0].severity)
    assertEquals(PyBundle.message("code.insight.type.hints.are.not.installed", "pandas-stubs"), highlightInfos[0].description)
  }

  @Test
  fun testAdvertiseImportedPackageIfCompatibleStubExists() {
    val provider = TestPackageManagerProvider()
      .withPackageInstalled(PythonPackage("pandas", "3.0.0", false))
      .withRepoPackagesVersions(mapOf("pandas" to listOf("3.0.0"), "pandas-stubs" to listOf("3.0.0.1")))
    py.initTestPackageManager(provider)


    doMultiFileTest("pandas_example.py")
    val highlightInfos = py.fixture.doHighlighting()
    assertThat(highlightInfos).hasSize(1)
    assertEquals(HighlightSeverity.WARNING, highlightInfos[0].severity)
    assertEquals(PyBundle.message("code.insight.type.hints.are.not.installed", "pandas-stubs"), highlightInfos[0].description)
  }

  @Test
  fun testNotAdvertiseNotImportedPackageIfRequiredStubExists() {
    val provider = TestPackageManagerProvider()
      .withPackageInstalled(PythonPackage("pandas", "3.0.0", false))
      .withRepoPackagesVersions(mapOf("pandas" to listOf("3.0.0"), "pandas-stubs" to listOf("3.0.0")))
    py.initTestPackageManager(provider)


    doMultiFileTest("numpy_example.py")
    val highlightInfos = py.fixture.doHighlighting()
    assertThat(highlightInfos).isEmpty()
  }

  @Test
  fun testNotAdvertiseImportedPackageIfRequiredStubDoesNotExists() {
    val provider = TestPackageManagerProvider()
      .withPackageInstalled(PythonPackage("pandas", "3.0.0", false))
      .withRepoPackagesVersions(mapOf("pandas" to listOf("3.0.0"), "pandas-stubs" to listOf("2.9.0")))
    py.initTestPackageManager(provider)


    doMultiFileTest("pandas_example.py")
    val highlightInfos = py.fixture.doHighlighting()
    assertThat(highlightInfos).isEmpty()
  }


  @TestFor(issues = ["PY-94463"])
  @Test
  fun testIgnoreFixAddsPackageToOptions() {
    val provider = TestPackageManagerProvider()
      .withPackageInstalled(PythonPackage("pandas", "3.0.0", false))
      .withRepoPackagesVersions(mapOf("pandas" to listOf("3.0.0"), "pandas-stubs" to listOf("3.0.0")))
    py.initTestPackageManager(provider)

    doMultiFileTest("pandas_example.py")
    val inspection = PyStubPackagesAdvertiser()
    val profile = InspectionProjectProfileManager.getInstance(py.project).currentProfile
    (profile.getUnwrappedTool(inspection.shortName, py.fixture.file) as PyStubPackagesAdvertiser).ignoredPackages.add("numpy")
    py.fixture.launchAction(py.fixture.findSingleIntention(PyPsiBundle.message("INSP.stub.packages.compatibility.ignore")))

    val tool = profile.getUnwrappedTool(inspection.shortName, py.fixture.file) as PyStubPackagesAdvertiser
    assertEquals(listOf("numpy", "pandas"), tool.ignoredPackages)
    assertThat(py.fixture.doHighlighting()).isEmpty()
  }

  private fun doMultiFileTest(filename: String) {
    py.fixture.copyDirectoryToProject(this::class.java.simpleName, "")
    py.fixture.configureFromTempProjectFile(filename)
    runReadActionBlocking { getPythonInterpreter(py.fixture.file) }!!
    py.fixture.enableInspections(PyStubPackagesAdvertiser::class.java)
  }

  @BeforeEach
  fun setUp() {
    InspectionProfileImpl.INIT_INSPECTIONS = true
  }

  @AfterEach
  fun tearDown() {
    InspectionProfileImpl.INIT_INSPECTIONS = false
  }
}