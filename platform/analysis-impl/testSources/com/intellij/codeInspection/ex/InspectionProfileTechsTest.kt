// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.ex

import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.codeInsight.daemon.HighlightDisplayKey
import com.intellij.codeInspection.InspectionProfile
import com.intellij.codeInspection.InspectionToolProvider
import com.intellij.codeInspection.LocalInspectionEP
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.configurationStore.SchemeDataHolder
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.JDOMUtil
import com.intellij.profile.ProfileChangeAdapter
import com.intellij.profile.codeInspection.BaseInspectionProfileManager
import com.intellij.profile.codeInspection.InspectionProfileManager
import com.intellij.profile.codeInspection.PROJECT_DEFAULT_PROFILE_NAME
import com.intellij.profile.codeInspection.ProjectInspectionProfileManager
import com.intellij.testFramework.FakeTechnologyFilter
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.installTechnologyFilter
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.publishTechnologyChange
import org.jdom.Element
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * An inspection profile gives a project only the tools of the modules that [TechnologyFilter] accepts.
 * A profile of one project holds only these tools. A shared profile holds every tool and filters at each read.
 */
@TestApplication
internal class InspectionProfileTechsTest {
  companion object {
    private val projectFixture = projectFixture()
    private val otherProjectFixture = projectFixture()
  }

  private val project: Project
    get() = projectFixture.get()

  private val otherProject: Project
    get() = otherProjectFixture.get()

  private val plainModule = DefaultPluginDescriptor(PluginId.getId("technology.plain"), javaClass.classLoader)
  private val javaModule = DefaultPluginDescriptor(PluginId.getId("technology.java"), javaClass.classLoader)

  private val appProfileManager: BaseInspectionProfileManager
    get() = InspectionProfileManager.getInstance() as BaseInspectionProfileManager

  @TestDisposable
  lateinit var testDisposable: Disposable

  @BeforeEach
  fun setUp() {
    @Suppress("TestOnlyProblems")
    InspectionProfileImpl.INIT_INSPECTIONS = true
    Disposer.register(testDisposable) {
      @Suppress("TestOnlyProblems")
      InspectionProfileImpl.INIT_INSPECTIONS = false
      for (shortName in listOf(PLAIN_TOOL, JAVA_TOOL, PROVIDER_TOOL, GROUP_TOOL, GROUP_CHILD)) {
        HighlightDisplayKey.unregister(shortName)
      }
    }
  }

  @Test
  fun `a profile of a project holds only the applicable tools`() {
    val filter = installFilter(applicable = setOf(plainModule.pluginId))
    val profile = projectProfile(listOf(extensionTool(PLAIN_TOOL, plainModule), extensionTool(JAVA_TOOL, javaModule)))

    assertEquals(setOf(PLAIN_TOOL), shortNames(profile.tools))
    assertNull(profile.getToolsOrNull(JAVA_TOOL, project))

    filter.restrict(project, setOf(plainModule.pluginId, javaModule.pluginId))
    publishFilterChange(project)
    assertEquals(setOf(PLAIN_TOOL, JAVA_TOOL), shortNames(profile.tools))

    // a change of another project does nothing to the profile
    filter.restrict(project, setOf(plainModule.pluginId))
    publishFilterChange(otherProject)
    assertEquals(setOf(PLAIN_TOOL, JAVA_TOOL), shortNames(profile.tools))
  }

  @Test
  fun `a removed tool keeps its changed settings until the tech is enabled again`() {
    val filter = installFilter(applicable = setOf(plainModule.pluginId, javaModule.pluginId))
    val profile = projectProfile(listOf(extensionTool(PLAIN_TOOL, plainModule), extensionTool(JAVA_TOOL, javaModule)))
    profile.setErrorLevel(HighlightDisplayKey.find(JAVA_TOOL)!!, HighlightDisplayLevel.ERROR, project)

    filter.restrict(project, setOf(plainModule.pluginId))
    publishFilterChange(project)
    assertNull(profile.getToolsOrNull(JAVA_TOOL, project))

    filter.restrict(project, setOf(plainModule.pluginId, javaModule.pluginId))
    publishFilterChange(project)
    assertEquals(HighlightDisplayLevel.ERROR, profile.getTools(JAVA_TOOL, project).level)
  }

  @Test
  fun `a shared profile holds every tool and filters at each read`() {
    val filter = installFilter(applicable = setOf(plainModule.pluginId))
    val profile = sharedProfile(listOf(extensionTool(PLAIN_TOOL, plainModule), extensionTool(JAVA_TOOL, javaModule)))
    // the restricted project is the first caller
    profile.initInspectionTools(project)

    assertEquals(setOf(PLAIN_TOOL, JAVA_TOOL), shortNames(profile.tools))
    assertEquals(setOf(PLAIN_TOOL, JAVA_TOOL), profile.getInspectionTools(null).mapTo(HashSet()) { it.shortName })

    assertNull(profile.getToolsOrNull(JAVA_TOOL, project))
    assertNotNull(profile.getToolsOrNull(PLAIN_TOOL, project))
    assertEquals(setOf(PLAIN_TOOL), shortNames(profile.getAllEnabledInspectionTools(project)))
    assertEquals(setOf(PLAIN_TOOL), profile.getDefaultStates(project).mapTo(HashSet()) { it.tool.shortName })

    assertNotNull(profile.getToolsOrNull(JAVA_TOOL, otherProject))
    assertEquals(setOf(PLAIN_TOOL, JAVA_TOOL), shortNames(profile.getAllEnabledInspectionTools(otherProject)))
    assertEquals(setOf(PLAIN_TOOL, JAVA_TOOL), profile.getDefaultStates(otherProject).mapTo(HashSet()) { it.tool.shortName })

    // a read follows the filter without an event
    filter.restrict(project, setOf(plainModule.pluginId, javaModule.pluginId))
    assertNotNull(profile.getToolsOrNull(JAVA_TOOL, project))
    assertEquals(setOf(PLAIN_TOOL, JAVA_TOOL), shortNames(profile.getAllEnabledInspectionTools(project)))
  }

  @Test
  fun `a bulk change of a shared profile takes also the hidden tools`() {
    installFilter(applicable = setOf(plainModule.pluginId))
    val profile = sharedProfile(listOf(extensionTool(PLAIN_TOOL, plainModule), extensionTool(JAVA_TOOL, javaModule)))

    profile.disableAllTools(project)
    assertFalse(profile.getTools(JAVA_TOOL, null).isEnabled)
    assertFalse(profile.getTools(PLAIN_TOOL, null).isEnabled)

    profile.enableAllTools(project)
    assertTrue(profile.getTools(JAVA_TOOL, null).isEnabled)

    val model = InspectionProfileModifiableModel(profile)
    model.resetToEmpty(project)
    assertFalse(model.getTools(JAVA_TOOL, null).isEnabled)
    assertEquals(setOf(PLAIN_TOOL), model.getDefaultStates(project).mapTo(HashSet()) { it.tool.shortName })
    assertEquals(setOf(PLAIN_TOOL, JAVA_TOOL), shortNames(model.tools))
  }

  @Test
  fun `the project reports a filter change for its shared profile`() {
    val manager = ProjectInspectionProfileManager.getInstance(project)
    val sharedProfile = appProfileManager.currentProfile
    manager.useApplicationProfile(sharedProfile.name)
    Disposer.register(testDisposable) { manager.setRootProfile(PROJECT_DEFAULT_PROFILE_NAME) }
    assertSame(sharedProfile, manager.currentProfile)

    val changed = ArrayList<InspectionProfile>()
    project.messageBus.connect(testDisposable).subscribe(ProfileChangeAdapter.TOPIC, object : ProfileChangeAdapter {
      override fun profileChanged(profile: InspectionProfile) {
        changed.add(profile)
      }
    })

    publishFilterChange(otherProject)
    assertEquals(emptyList<InspectionProfile>(), changed)

    publishFilterChange(project)
    assertEquals(listOf<InspectionProfile>(sharedProfile), changed)
  }

  @Test
  fun `a tool of a tool provider follows the module of its provider`() {
    val providerTool = providerTool(ProviderTool::class.java, PROVIDER_TOOL, javaModule)
    assertNull(providerTool.extension)

    val filter = installFilter(applicable = setOf(plainModule.pluginId))
    val profile = projectProfile(listOf(extensionTool(PLAIN_TOOL, plainModule), providerTool))
    assertEquals(setOf(PLAIN_TOOL), shortNames(profile.tools))

    filter.restrict(project, setOf(plainModule.pluginId, javaModule.pluginId))
    publishFilterChange(project)
    assertEquals(setOf(PLAIN_TOOL, PROVIDER_TOOL), shortNames(profile.tools))
  }

  @Test
  fun `the children of a dynamic group tool follow their group tool`() {
    val filter = installFilter(applicable = setOf(plainModule.pluginId, javaModule.pluginId))
    val groupTool = providerTool(GroupTool::class.java, GROUP_TOOL, javaModule)
    val profile = projectProfile(listOf(extensionTool(PLAIN_TOOL, plainModule), groupTool))
    assertEquals(setOf(PLAIN_TOOL, GROUP_TOOL, GROUP_CHILD), shortNames(profile.tools))
    profile.setErrorLevel(HighlightDisplayKey.find(GROUP_CHILD)!!, HighlightDisplayLevel.ERROR, project)

    filter.restrict(project, setOf(plainModule.pluginId))
    publishFilterChange(project)
    assertEquals(setOf(PLAIN_TOOL), shortNames(profile.tools))

    filter.restrict(project, setOf(plainModule.pluginId, javaModule.pluginId))
    publishFilterChange(project)
    assertEquals(setOf(PLAIN_TOOL, GROUP_TOOL, GROUP_CHILD), shortNames(profile.tools))
    assertEquals(HighlightDisplayLevel.ERROR, profile.getTools(GROUP_CHILD, project).level)
  }

  @Test
  fun `a tech change does not change the written locked profile`() {
    val filter = installFilter(applicable = setOf(plainModule.pluginId))
    val stored = JDOMUtil.load("""
      <profile version="1.0" is_locked="true">
        <option name="myName" value="locked" />
        <inspection_tool class="$PLAIN_TOOL" enabled="true" level="WARNING" enabled_by_default="true" />
      </profile>
    """.trimIndent())
    val profile = projectProfile(listOf(extensionTool(PLAIN_TOOL, plainModule), extensionTool(JAVA_TOOL, javaModule)), stored)
    val written = JDOMUtil.write(writeProfile(profile))
    assertEquals(setOf(PLAIN_TOOL), writtenToolNames(profile))

    filter.restrict(project, setOf(plainModule.pluginId, javaModule.pluginId))
    publishFilterChange(project)
    assertEquals(setOf(PLAIN_TOOL, JAVA_TOOL), shortNames(profile.tools))
    assertFalse(profile.getTools(JAVA_TOOL, project).isEnabled)
    assertEquals(written, JDOMUtil.write(writeProfile(profile)))

    // a tool that the user enables is written
    profile.enableTool(JAVA_TOOL, project)
    assertEquals(setOf(PLAIN_TOOL, JAVA_TOOL), writtenToolNames(profile))
  }

  @Test
  fun `a locked profile keeps the disable of a dynamic group child`() {
    installFilter(applicable = setOf(plainModule.pluginId))
    // no module registers the group tool, so the filter of the project accepts it
    val groupTool = LocalInspectionToolWrapper(GroupTool())
    val stored = JDOMUtil.load("""
      <profile version="1.0" is_locked="true">
        <option name="myName" value="locked" />
        <inspection_tool class="$GROUP_TOOL" enabled="true" level="WARNING" enabled_by_default="true" />
      </profile>
    """.trimIndent())
    val tools = listOf(extensionTool(PLAIN_TOOL, plainModule), groupTool)
    val profile = projectProfile(tools, stored)
    // the profile loads the children of an enabled group tool, and a locked profile does not disable them
    assertTrue(profile.getTools(GROUP_CHILD, project).isEnabled)

    profile.setToolEnabled(GROUP_CHILD, false, project)
    assertEquals(setOf(GROUP_TOOL, GROUP_CHILD), writtenToolNames(profile))

    val reloaded = projectProfile(tools, writeProfile(profile))
    assertFalse(reloaded.getTools(GROUP_CHILD, project).isEnabled)
  }

  @Test
  fun `a locked profile keeps the entry of a tool that its file lists`() {
    installFilter(applicable = setOf(plainModule.pluginId))
    val stored = JDOMUtil.load("""
      <profile version="1.0" is_locked="true">
        <option name="myName" value="locked" />
        <inspection_tool class="$PLAIN_TOOL" enabled="true" level="WARNING" enabled_by_default="true" />
      </profile>
    """.trimIndent())
    val profile = projectProfile(listOf(extensionTool(PLAIN_TOOL, plainModule)), stored)

    // the disabled tool now has the state of a tool that the file does not list, and the entry must stay
    profile.setToolEnabled(PLAIN_TOOL, false, project)
    assertEquals(setOf(PLAIN_TOOL), writtenToolNames(profile))
  }

  private fun writeProfile(profile: InspectionProfileImpl): Element = Element("profile").also { profile.writeExternal(it) }

  private fun writtenToolNames(profile: InspectionProfileImpl): Set<String> {
    return writeProfile(profile).getChildren("inspection_tool").mapTo(HashSet()) { it.getAttributeValue("class") }
  }

  /**
   * A profile that the manager of [project] owns. Its base profile is a shared profile with the same tools.
   * A profile with [stored] reads it as a scheme manager gives the content of its file.
   */
  private fun projectProfile(tools: List<InspectionToolWrapper<*, *>>, stored: Element? = null): InspectionProfileImpl {
    val supplier = InspectionToolsSupplier.Simple(tools)
    val base = InspectionProfileImpl("base", supplier, appProfileManager, null, null)
    val dataHolder = stored?.let { element ->
      object : SchemeDataHolder<InspectionProfileImpl> {
        override fun read(): Element = element.clone()
      }
    }
    val profile = InspectionProfileImpl("of project", supplier, ProjectInspectionProfileManager.getInstance(project), base, dataHolder)
    profile.initInspectionTools(project)
    // the profile stops its listeners, so it does not answer the filter change of a later test
    Disposer.register(testDisposable) { profile.cleanup(project) }
    return profile
  }

  /** A profile that no project owns, as an IDE-level profile. */
  private fun sharedProfile(tools: List<InspectionToolWrapper<*, *>>): InspectionProfileImpl {
    val profile = InspectionProfileImpl("shared", InspectionToolsSupplier.Simple(tools), appProfileManager, null, null)
    Disposer.register(testDisposable) { profile.cleanup(project) }
    return profile
  }

  /** A tool that [module] registers as an extension. */
  private fun extensionTool(shortName: String, module: PluginDescriptor): LocalInspectionToolWrapper {
    val extension = LocalInspectionEP()
    extension.implementationClass = PlainTool::class.java.name
    extension.shortName = shortName
    extension.displayName = shortName
    extension.groupDisplayName = "Techs"
    extension.enabledByDefault = true
    extension.pluginDescriptor = module
    return LocalInspectionToolWrapper(extension)
  }

  /** A tool that an `inspectionToolProvider` of [module] gives. The registrar gives the module of the provider to the tool. */
  private fun providerTool(toolClass: Class<out LocalInspectionTool>, shortName: String, module: PluginDescriptor): InspectionToolWrapper<*, *> {
    ApplicationManager.getApplication().extensionArea
      .getExtensionPoint<InspectionToolProvider>("com.intellij.inspectionToolProvider")
      .registerExtension(InspectionToolProvider { arrayOf(toolClass) }, module, testDisposable)
    return InspectionToolRegistrar.getInstance().createTools().single { it.shortName == shortName }
  }

  /** Installs a filter that restricts the project to the modules of [applicable]. */
  private fun installFilter(applicable: Set<PluginId>): FakeTechnologyFilter {
    val filter = FakeTechnologyFilter()
    filter.restrict(project, applicable)
    return installTechnologyFilter(filter, testDisposable)
  }

  private fun publishFilterChange(changedProject: Project) {
    timeoutRunBlocking {
      publishTechnologyChange(changedProject)
    }
  }

  private fun shortNames(tools: Collection<Tools>): Set<String> = tools.mapTo(HashSet()) { it.shortName }
}

private const val PLAIN_TOOL = "TechsPlainTool"
private const val JAVA_TOOL = "TechsJavaTool"
private const val PROVIDER_TOOL = "TechsProviderTool"
private const val GROUP_TOOL = "TechsGroupTool"
private const val GROUP_CHILD = "TechsGroupChild"

private class PlainTool : LocalInspectionTool()

private open class NamedTool(private val name: String) : LocalInspectionTool() {
  override fun getShortName(): String = name
  override fun getDisplayName(): String = name
  override fun getGroupDisplayName(): String = "Techs"
  override fun isEnabledByDefault(): Boolean = true
}

private class ProviderTool : NamedTool(PROVIDER_TOOL)

private class GroupChild : NamedTool(GROUP_CHILD)

private class GroupTool : NamedTool(GROUP_TOOL), DynamicGroupTool {
  override fun getChildren(): List<LocalInspectionToolWrapper> = listOf(LocalInspectionToolWrapper(GroupChild()))
}
