// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.inspectionProfile

import com.intellij.codeInspection.ex.ApplicationInspectionProfileManager
import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.testNameFixture
import org.jdom.Element
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

@TestDataPath("\$CONTENT_ROOT/../testData/")
@TestApplication
class YamlInspectionProfileTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val project get() = projectFixture.get()
  private val testRootDisposable by disposableFixture()
  private val testName by testNameFixture()

  private val testDirectoryName: String = PathManager.getCommunityHomePath() + "/platform/inspect/testData/"

  @BeforeEach
  fun setUp() {
    InspectionProfileImpl.INIT_INSPECTIONS = true
    ApplicationInspectionProfileManager.getInstanceImpl().forceInitProfilesInTestUntil(testRootDisposable)
    Disposer.register(testRootDisposable) {
      InspectionProfileImpl.INIT_INSPECTIONS = false
    }
  }

  @Test
  fun testBasic(){ checkEffectiveProfile() }

  @Test
  fun testBasicGlob(){
    checkEffectiveProfile()
  }

  @Test
  fun testChainedInclude(){ checkEffectiveProfile() }

  @Test
  fun testChainedOverride(){ checkEffectiveProfile() }

  @Test
  fun testGroup(){ checkEffectiveProfile() }

  @Test
  fun testPredefinedGroup(){ checkEffectiveProfile() }

  @Test
  fun testGroupExclusion(){ checkEffectiveProfile() }

  private fun checkEffectiveProfile(){
    val fileName = testName
    val expectedProfileText = FileUtil.loadFile(File("$testDirectoryName/${fileName}_profile.xml"))
    val effectiveProfile = YamlInspectionProfileImpl.loadFrom(project, "$testDirectoryName/$fileName.yml").buildEffectiveProfile()
    val externalizedText = getExternalizedText(effectiveProfile)
    assertEquals(expectedProfileText, externalizedText)
  }

  private fun getExternalizedText(profile: InspectionProfileImpl): String {
    val element = Element("profile")
    profile.writeExternal(element)
    return JDOMUtil.write(element)
  }
}