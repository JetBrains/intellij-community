// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.codeInspection.ex.InspectionToolRegistrar
import com.intellij.idea.TestFor
import com.intellij.openapi.util.JDOMUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.unusedLocal.PyUnusedParameterInspection
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Verifies that profile settings from the former combined `PyUnusedLocalInspection` migrate to the inspections that PY-9687 split
 * it into, so users who had disabled or reconfigured it are not silently reset to defaults.
 */
@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@TestFor(issues = ["PY-9687"])
@Subsystems.Inspections
@Layers.Functional
class PyUnusedSymbolInspectionMergerTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  private lateinit var profile: InspectionProfileImpl

  @BeforeEach
  fun setUp() {
    InspectionProfileImpl.INIT_INSPECTIONS = true
    profile = InspectionProfileImpl("Test", InspectionToolRegistrar.getInstance(), InspectionProfileImpl("base"))
  }

  @AfterEach
  fun tearDown() {
    try {
      InspectionProfileImpl.INIT_INSPECTIONS = false
    }
    finally {
    }
  }

  // A user who disabled the former combined inspection should not get the split-out inspections back, enabled, at their defaults.
  @Test
  fun testDisabledStateMigratesToSplitInspections() {
    profile.readExternal(JDOMUtil.load("""
      <profile version="1.0">
        <option name="myName" value="Test" />
        <inspection_tool class="PyUnusedLocalInspection" enabled="false" level="WEAK WARNING" enabled_by_default="false" />
      </profile>"""))
    assertFalse(profile.getToolsOrNull("PyUnusedLocalVariableInspection", null)!!.isEnabled)
    assertFalse(profile.getToolsOrNull("PyUnusedParameterInspection", null)!!.isEnabled)
    assertFalse(profile.getToolsOrNull("PyUnusedFunctionInspection", null)!!.isEnabled)
  }

  // The ignoreLambdaParameters option used to live on PyUnusedLocalInspection; it must carry over to the parameter inspection.
  @Test
  fun testIgnoreLambdaParametersOptionMigrates() {
    profile.readExternal(JDOMUtil.load("""
      <profile version="1.0">
        <option name="myName" value="Test" />
        <inspection_tool class="PyUnusedLocalInspection" enabled="true" level="WEAK WARNING" enabled_by_default="true">
          <option name="ignoreLambdaParameters" value="false" />
        </inspection_tool>
      </profile>"""))
    val tool = profile.getToolsOrNull("PyUnusedParameterInspection", null)!!.tool.tool as PyUnusedParameterInspection
    assertFalse(tool.ignoreLambdaParameters)
  }
}
