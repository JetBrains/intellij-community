// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.ex

import com.intellij.codeInsight.daemon.HighlightDisplayKey
import com.intellij.codeInspection.LocalInspectionEP
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.configurationStore.SchemeDataHolder
import com.intellij.openapi.Disposable
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.JDOMUtil
import com.intellij.profile.codeInspection.BaseInspectionProfileManager
import com.intellij.profile.codeInspection.InspectionProfileManager
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.jdom.Element
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The initialization of an inspection profile that a scheme manager loaded lazily.
 */
@TestApplication
internal class InspectionProfileInitializationTest {
  @TestDisposable
  lateinit var testDisposable: Disposable

  @BeforeEach
  fun setUp() {
    @Suppress("TestOnlyProblems")
    InspectionProfileImpl.INIT_INSPECTIONS = true
    Disposer.register(testDisposable) {
      @Suppress("TestOnlyProblems")
      InspectionProfileImpl.INIT_INSPECTIONS = false
      HighlightDisplayKey.unregister(TOOL)
    }
  }

  @Test
  fun `a cancelled initialization keeps the data for the digest`() {
    val tools = listOf(tool())
    val manager = InspectionProfileManager.getInstance() as BaseInspectionProfileManager
    val base = InspectionProfileImpl("base", InspectionToolsSupplier.Simple(tools), manager, null, null)
    val dataHolder = RecordingDataHolder(JDOMUtil.load("""
      <profile version="1.0" is_locked="true">
        <option name="myName" value="locked" />
      </profile>
    """.trimIndent()))
    val profile = InspectionProfileImpl("locked", CancelOnceSupplier(tools), manager, base, dataHolder)

    profile.initInspectionTools(null)
    assertFalse(profile.wasInitialized())
    assertEquals(0, dataHolder.digestUpdates)

    profile.initInspectionTools(null)
    assertTrue(profile.wasInitialized())
    assertTrue(profile.isProfileLocked)
    assertEquals(1, dataHolder.digestUpdates)
  }

  @Test
  fun `a stored profile with no version initializes`() {
    val tools = listOf(tool())
    val manager = InspectionProfileManager.getInstance() as BaseInspectionProfileManager
    val base = InspectionProfileImpl("base", InspectionToolsSupplier.Simple(tools), manager, null, null)
    // a profile with no version names its tools by the display name, and the read gets the tools to convert the names
    val dataHolder = RecordingDataHolder(JDOMUtil.load("""
      <profile>
        <option name="myName" value="old" />
        <inspection_tool class="$TOOL" enabled="false" level="WARNING" enabled_by_default="false" />
      </profile>
    """.trimIndent()))
    val profile = InspectionProfileImpl("old", InspectionToolsSupplier.Simple(tools), manager, base, dataHolder)

    profile.initInspectionTools(null)
    assertTrue(profile.wasInitialized())
    assertEquals(1, dataHolder.digestUpdates)
  }

  @Test
  fun `a cancelled initialization of a profile with no version keeps the settings of its tools`() {
    val tools = listOf(tool())
    val manager = InspectionProfileManager.getInstance() as BaseInspectionProfileManager
    val base = InspectionProfileImpl("base", InspectionToolsSupplier.Simple(tools), manager, null, null)
    val dataHolder = RecordingDataHolder(JDOMUtil.load("""
      <profile>
        <option name="myName" value="old" />
        <inspection_tool class="$TOOL" enabled="false" level="WARNING" enabled_by_default="false" />
      </profile>
    """.trimIndent()))
    val profile = InspectionProfileImpl("old", CancelOnceSupplier(tools), manager, base, dataHolder)

    profile.initInspectionTools(null)
    assertFalse(profile.wasInitialized())
    assertEquals(0, dataHolder.digestUpdates)

    profile.initInspectionTools(null)
    assertTrue(profile.wasInitialized())
    assertEquals(1, dataHolder.digestUpdates)
    // the read of the profile needs the names of the tools, and a cancelled creation must leave no tool without its settings
    assertFalse(profile.getToolsOrNull(TOOL, null)!!.isEnabled)
  }

  private fun tool(): LocalInspectionToolWrapper {
    val extension = LocalInspectionEP()
    extension.implementationClass = InitializationTool::class.java.name
    extension.shortName = TOOL
    extension.displayName = TOOL
    extension.groupDisplayName = "Initialization"
    extension.enabledByDefault = true
    extension.pluginDescriptor = DefaultPluginDescriptor(PluginId.getId("initialization.plain"), javaClass.classLoader)
    return LocalInspectionToolWrapper(extension)
  }
}

private const val TOOL = "InitializationTool"

/** Cancels the first creation of the tools, as a write action cancels a read action. */
private class CancelOnceSupplier(private val tools: List<InspectionToolWrapper<*, *>>) : InspectionToolsSupplier() {
  private var isCancelled = false

  override fun createTools(): List<InspectionToolWrapper<*, *>> {
    if (!isCancelled) {
      isCancelled = true
      throw ProcessCanceledException()
    }
    return tools
  }
}

/** Gives the stored profile, and counts the digest updates of the scheme manager. */
private class RecordingDataHolder(private val element: Element) : SchemeDataHolder<InspectionProfileImpl> {
  var digestUpdates = 0

  override fun read(): Element = element.clone()

  override fun updateDigest(scheme: InspectionProfileImpl) {
    digestUpdates++
  }
}

private class InitializationTool : LocalInspectionTool()
