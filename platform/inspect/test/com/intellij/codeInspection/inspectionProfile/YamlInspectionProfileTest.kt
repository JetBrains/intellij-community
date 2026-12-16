// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.inspectionProfile

import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.codeInsight.daemon.HighlightDisplayKey
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ex.ApplicationInspectionProfileManager
import com.intellij.codeInspection.ex.DynamicGroupTool
import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.codeInspection.ex.InspectionToolWrapper
import com.intellij.codeInspection.ex.InspectionToolsSupplier
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper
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
      HighlightDisplayKey.unregister(GROUP_TOOL)
      HighlightDisplayKey.unregister(GROUP_CHILD)
    }
  }

  @Test
  fun `the effective profile keeps the state and the scopes of a dynamic group child`() {
    val toolsSupplier = object : InspectionToolsSupplier() {
      override fun createTools(): List<InspectionToolWrapper<*, *>> = listOf(LocalInspectionToolWrapper(YamlTestGroupTool()))
    }
    val profileManager = ApplicationInspectionProfileManager.getInstanceImpl()
    val baseProfile = InspectionProfileImpl("base", toolsSupplier, profileManager, null, null)
    baseProfile.initInspectionTools()
    (baseProfile.getToolsOrNull(GROUP_TOOL, null)!!.tool.tool as YamlTestGroupTool).hasChild = true
    val childWrapper = LocalInspectionToolWrapper(YamlTestGroupChild())
    baseProfile.addTool(null, childWrapper, null)
    val baseChild = baseProfile.getToolsOrNull(GROUP_CHILD, null)!!
    baseChild.addTool("Tests", childWrapper, true, HighlightDisplayLevel.ERROR)
    baseChild.defaultState.isEnabled = false
    baseChild.isEnabled = true

    val yaml = YamlInspectionProfileRaw(name = "effective")
    val effectiveProfile = YamlInspectionProfileImpl.loadFromYamlRaw(yaml, baseProfile, toolsSupplier, profileManager).buildEffectiveProfile()

    val child = effectiveProfile.getToolsOrNull(GROUP_CHILD, null)!!
    assertEquals(false, child.defaultState.isEnabled)
    assertEquals(listOf(Triple("Tests", true, HighlightDisplayLevel.ERROR)),
                 child.nonDefaultTools!!.map { Triple(it.scopeName, it.isEnabled, it.level) })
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

private const val GROUP_TOOL = "YamlTestGroupTool"
private const val GROUP_CHILD = "YamlTestGroupChild"

internal open class YamlTestTool(private val name: String) : LocalInspectionTool() {
  override fun getShortName(): String = name
  override fun getDisplayName(): String = name
  override fun getGroupDisplayName(): String = "YAML tests"
  override fun isEnabledByDefault(): Boolean = true
}

internal class YamlTestGroupChild : YamlTestTool(GROUP_CHILD)

/** Has its child only after it reads the settings, as a structural search inspection does. */
internal class YamlTestGroupTool : YamlTestTool(GROUP_TOOL), DynamicGroupTool {
  var hasChild: Boolean = false

  override fun readSettings(node: Element) {
    hasChild = node.getAttributeValue("hasChild") == "true"
  }

  override fun writeSettings(node: Element) {
    if (hasChild) node.setAttribute("hasChild", "true")
  }

  override fun getChildren(): List<LocalInspectionToolWrapper> {
    return if (hasChild) listOf(LocalInspectionToolWrapper(YamlTestGroupChild())) else emptyList()
  }
}
