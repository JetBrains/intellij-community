// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.autoimport

import com.intellij.openapi.Disposable
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings.AutoReloadType
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings.AutoReloadType.ALL
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings.AutoReloadType.NONE
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings.AutoReloadType.SELECTIVE
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings.DefaultAutoReloadType
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.xmlb.XmlSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@Suppress("DEPRECATION")
internal class AutoImportProjectTrackerSettingsTest {

  @TestDisposable
  private lateinit var disposable: Disposable

  private lateinit var settings: AutoImportProjectTrackerSettings

  @BeforeEach
  fun setUp() {
    val defaultAutoReloadTypes = listOf(
      defaultAutoReloadType(BUILD_TOOL_WITH_DEFAULT, ALL),
      defaultAutoReloadType(DECLARED_BUILD_TOOL, SELECTIVE),
    )
    ExtensionTestUtil.maskExtensions(DefaultAutoReloadType.EP_NAME, defaultAutoReloadTypes, disposable)
    settings = AutoImportProjectTrackerSettings()
  }

  @Test
  fun `test default auto-reload types`() {
    assertAutoReloadTypes(buildTool = SELECTIVE, buildToolWithDefault = ALL, default = SELECTIVE)
    assertEquals(SELECTIVE, settings.autoReloadType)
  }

  @Test
  fun `test declared build tool has its own type`() {
    assertEquals(SELECTIVE, settings.getAutoReloadType(DECLARED_BUILD_TOOL))

    settings.defaultAutoReloadType = NONE
    assertEquals(SELECTIVE, settings.getAutoReloadType(DECLARED_BUILD_TOOL))
    assertEquals(NONE, settings.getAutoReloadType(BUILD_TOOL))

    settings.autoReloadType = ALL
    assertEquals(ALL, settings.getAutoReloadType(DECLARED_BUILD_TOOL))
  }

  @Test
  fun `test deprecated auto-reload type gives the default type without registered build tools`() {
    settings.defaultAutoReloadType = ALL
    settings.setAutoReloadType(BUILD_TOOL, NONE)
    assertEquals(ALL, settings.autoReloadType)

    settings.defaultAutoReloadType = NONE
    assertEquals(NONE, settings.autoReloadType)
  }

  @Test
  fun `test auto-reload type of one build tool`() {
    settings.setAutoReloadType(BUILD_TOOL, NONE)
    assertAutoReloadTypes(buildTool = NONE, buildToolWithDefault = ALL, default = SELECTIVE)

    settings.setAutoReloadType(BUILD_TOOL_WITH_DEFAULT, SELECTIVE)
    assertAutoReloadTypes(buildTool = NONE, buildToolWithDefault = SELECTIVE, default = SELECTIVE)
  }

  @Test
  fun `test default auto-reload type`() {
    settings.defaultAutoReloadType = NONE
    assertAutoReloadTypes(buildTool = NONE, buildToolWithDefault = ALL, default = NONE)

    settings.setAutoReloadType(BUILD_TOOL, ALL)
    settings.defaultAutoReloadType = SELECTIVE
    assertAutoReloadTypes(buildTool = ALL, buildToolWithDefault = ALL, default = SELECTIVE)
  }

  @Test
  fun `test deprecated auto-reload type gives the most strict type`() {
    settings.registerBuildTool(BUILD_TOOL, disposable)
    settings.registerBuildTool(BUILD_TOOL_WITH_DEFAULT, disposable)
    settings.registerBuildTool(DECLARED_BUILD_TOOL, disposable)
    settings.defaultAutoReloadType = ALL
    settings.setAutoReloadType(DECLARED_BUILD_TOOL, ALL)
    assertEquals(ALL, settings.autoReloadType)

    settings.setAutoReloadType(BUILD_TOOL, SELECTIVE)
    assertEquals(SELECTIVE, settings.autoReloadType)

    settings.setAutoReloadType(BUILD_TOOL, ALL)
    settings.setAutoReloadType(BUILD_TOOL_WITH_DEFAULT, NONE)
    assertEquals(NONE, settings.autoReloadType)

    settings.setAutoReloadType(BUILD_TOOL_WITH_DEFAULT, ALL)
    settings.defaultAutoReloadType = NONE
    assertEquals(ALL, settings.autoReloadType)
  }

  @Test
  fun `test deprecated auto-reload type sets all build tools`() {
    settings.setAutoReloadType(BUILD_TOOL, ALL)

    settings.autoReloadType = NONE
    assertAutoReloadTypes(buildTool = NONE, buildToolWithDefault = NONE, default = NONE)

    settings.autoReloadType = SELECTIVE
    assertAutoReloadTypes(buildTool = SELECTIVE, buildToolWithDefault = SELECTIVE, default = SELECTIVE)
  }

  @Test
  fun `test change listener of auto-reload types`() {
    val events = ArrayList<AutoReloadType>()
    settings.autoReloadTypesProperty.afterChange(disposable) { _ ->
      events.add(settings.getAutoReloadType(BUILD_TOOL))
    }

    settings.setAutoReloadType(BUILD_TOOL, NONE)
    settings.autoReloadType = ALL
    assertEquals(listOf(NONE, ALL), events)
  }

  @Test
  fun `test auto-reload types of registered build tools`() {
    assertEquals(emptyMap<ProjectSystemId, AutoReloadType>(), settings.autoReloadTypes)

    val firstRegistration = Disposer.newDisposable(disposable)
    val secondRegistration = Disposer.newDisposable(disposable)
    settings.registerBuildTool(BUILD_TOOL, firstRegistration)
    settings.registerBuildTool(BUILD_TOOL, secondRegistration)
    settings.registerBuildTool(BUILD_TOOL_WITH_DEFAULT, disposable)
    settings.setAutoReloadType(BUILD_TOOL, NONE)
    assertEquals(mapOf(BUILD_TOOL to NONE, BUILD_TOOL_WITH_DEFAULT to ALL), settings.autoReloadTypes)

    Disposer.dispose(firstRegistration)
    assertEquals(mapOf(BUILD_TOOL to NONE, BUILD_TOOL_WITH_DEFAULT to ALL), settings.autoReloadTypes)

    settings.loadState(AutoImportProjectTrackerSettings.State())
    assertEquals(mapOf(BUILD_TOOL to SELECTIVE, BUILD_TOOL_WITH_DEFAULT to ALL), settings.autoReloadTypes)

    Disposer.dispose(secondRegistration)
    assertEquals(mapOf(BUILD_TOOL_WITH_DEFAULT to ALL), settings.autoReloadTypes)
  }

  @Test
  fun `test state of each build tool`() {
    settings.setAutoReloadType(BUILD_TOOL, NONE)
    settings.defaultAutoReloadType = ALL

    val element = XmlSerializer.serialize(settings.state)
    val loadedSettings = AutoImportProjectTrackerSettings()
    loadedSettings.loadState(XmlSerializer.deserialize(element, AutoImportProjectTrackerSettings.State::class.java))

    assertEquals(NONE, loadedSettings.getAutoReloadType(BUILD_TOOL))
    assertEquals(ALL, loadedSettings.getAutoReloadType(BUILD_TOOL_WITH_DEFAULT))
    assertEquals(ALL, loadedSettings.defaultAutoReloadType)
  }

  @Test
  fun `test legacy type in a state of each build tool gives its type to all build tools`() {
    val state = AutoImportProjectTrackerSettings.State(
      autoReloadType = NONE,
      defaultAutoReloadType = ALL,
      buildToolAutoReloadTypes = hashMapOf(BUILD_TOOL.id to ALL),
    )
    settings.loadState(state)
    assertAutoReloadTypes(buildTool = NONE, buildToolWithDefault = NONE, default = NONE)
  }

  @Test
  fun `test legacy state gives its type to all build tools`() {
    settings.loadState(AutoImportProjectTrackerSettings.State(autoReloadType = NONE))
    assertAutoReloadTypes(buildTool = NONE, buildToolWithDefault = NONE, default = NONE)
  }

  private fun assertAutoReloadTypes(buildTool: AutoReloadType, buildToolWithDefault: AutoReloadType, default: AutoReloadType) {
    assertEquals(buildTool, settings.getAutoReloadType(BUILD_TOOL), "Auto-reload type of $BUILD_TOOL")
    assertEquals(buildToolWithDefault, settings.getAutoReloadType(BUILD_TOOL_WITH_DEFAULT), "Auto-reload type of $BUILD_TOOL_WITH_DEFAULT")
    assertEquals(default, settings.defaultAutoReloadType, "Default auto-reload type")
  }

  private fun defaultAutoReloadType(systemId: ProjectSystemId, autoReloadType: AutoReloadType): DefaultAutoReloadType {
    return object : DefaultAutoReloadType {
      override val systemId: ProjectSystemId = systemId
      override val autoReloadType: AutoReloadType = autoReloadType
    }
  }

  companion object {
    private val BUILD_TOOL = ProjectSystemId("BUILD_TOOL")
    private val BUILD_TOOL_WITH_DEFAULT = ProjectSystemId("BUILD_TOOL_WITH_DEFAULT")
    private val DECLARED_BUILD_TOOL = ProjectSystemId("DECLARED_BUILD_TOOL")
  }
}
