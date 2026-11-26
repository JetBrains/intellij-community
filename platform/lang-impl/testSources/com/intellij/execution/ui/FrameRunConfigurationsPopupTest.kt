// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.ui

import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.actions.RunConfigurationsComboBoxAction.SelectConfigAction
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.UnknownConfigurationType
import com.intellij.execution.impl.FakeConfigurationFactory
import com.intellij.ide.OpenProjectImplOptions
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesProvider
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.ProjectFrameUiPolicy
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.xmlb.XmlSerializer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createDirectories

private const val TAG_PINNED = "pinned"
private const val TAG_RECENT = "recent"
private const val TAG_DIRECTORY = "regular-show"
private const val TAG_HIDDEN = "hidden"
private const val RECENT_LIMIT = "max.recent.run.configurations"

/**
 * The rows of the Run widget popup for a frame with guests: the pinned and the recent configurations of all run projects,
 * a directory for each run project, and the flat rows that a search shows. A frame with one run project has the rows of before.
 */
@TestApplication
internal class FrameRunConfigurationsPopupTest {
  private val directoryFixture = tempPathFixture()

  @TestDisposable
  private lateinit var disposable: Disposable

  @AfterEach
  fun closeProjects() {
    // a frame guest closes before the owner of its frame
    for (project in ProjectManager.getInstance().openProjects.sortedByDescending(IdeFrameGuests::isFrameGuest)) {
      PlatformTestUtil.forceCloseProjectWithoutSaving(project)
    }
  }

  @Test
  fun `a frame with one run project has no directory and no project text`(): Unit = timeoutRunBlocking {
    val alone = openOwner("alone")
    addConfiguration(alone, "alone-app")
    addConfiguration(alone, "alone-test")

    val rows = popupRows(alone)

    assertThat(rows.filter { it.tag == TAG_DIRECTORY && it.isPopupGroup }).isEmpty()
    assertThat(rows.mapNotNull { it.greyText }).isEmpty()
    assertThat(configurationNames(rows)).containsExactlyInAnyOrder("alone-app", "alone-test")
  }

  @Test
  fun `each run project has a directory with the count of its configurations`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)
    addConfiguration(owner, "owner-app")
    addConfiguration(first, "first-app")
    addConfiguration(first, "first-test")
    addConfiguration(first, "first-service", folder = "Services")

    val directories = popupRows(first).filter { it.tag == TAG_DIRECTORY && it.isPopupGroup }

    assertThat(directories.map { it.text to it.greyText }).containsExactly("owner" to "1", "first" to "3", "second" to "0")
    assertThat(directories.map { it.isEnabled }).describedAs("a project without a configuration has a disabled row").containsExactly(true, true, false)
    assertThat(directories.map { it.action.isDumbAware }).describedAs("a directory shows in a dumb project").containsOnly(true)
    val content = rowsOf(directories[1].action as ActionGroup)
    assertThat(configurationNames(content.filter { it.tag != TAG_HIDDEN })).containsExactlyInAnyOrder("first-app", "first-test")
    assertThat(content.filter { it.isPopupGroup }.map { it.text }).describedAs("a folder is a sub-group of the directory").containsExactly("Services")
    assertThat(content.mapNotNull { it.greyText }).describedAs("a row of a directory needs no project text").isEmpty()
  }

  @Test
  fun `a frame owner without run configurations of its own has no directory`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)
    addConfiguration(owner, "owner-app")
    addConfiguration(first, "first-app")
    addConfiguration(second, "second-app")
    ExtensionTestUtil.maskExtensions(ProjectFrameCapabilitiesService.EP_NAME, listOf(object : ProjectFrameCapabilitiesProvider {
      override fun getCapabilities(project: Project): Set<ProjectFrameCapability> {
        return if (project === owner) setOf(ProjectFrameCapability.SUPPRESS_OWN_RUN_CONFIGURATIONS) else emptySet()
      }

      override fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy? = null
    }), disposable)

    val rows = popupRows(first)

    assertThat(rows.filter { it.tag == TAG_DIRECTORY && it.isPopupGroup }.map { it.text }).containsExactly("first", "second")
    assertThat(configurationNames(rows)).containsExactlyInAnyOrder("first-app", "second-app")
  }

  @Test
  fun `the recent configurations of all run projects share one limit and show their project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)
    val ownerApp = addConfiguration(owner, "owner-app")
    val ownerOld = addConfiguration(owner, "owner-old")
    val firstApp = addConfiguration(first, "first-app")
    val firstTest = addConfiguration(first, "first-test")
    val secondApp = addConfiguration(second, "second-app")
    setHistory(owner, ownerApp to 50L, ownerOld to 10L)
    setHistory(first, firstApp to 40L, firstTest to 20L)
    setHistory(second, secondApp to 30L)
    setRecentLimit(3)

    val recents = popupRows(owner).filter { it.tag == TAG_RECENT }

    assertThat(recents.map { it.text to it.greyText }).containsExactly("owner-app" to "owner", "first-app" to "first", "second-app" to "second")
  }

  @Test
  fun `a recent configuration without a start time goes after the ones with a start time`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerApp = addConfiguration(owner, "owner-app")
    val ownerOld = addConfiguration(owner, "owner-old")
    val guestApp = addConfiguration(guest, "guest-app")
    val guestOld = addConfiguration(guest, "guest-old")
    setHistory(owner, ownerOld to 0L, ownerApp to 0L)
    setHistory(guest, guestApp to 7L, guestOld to 0L)

    val recents = popupRows(owner).filter { it.tag == TAG_RECENT }

    // without a start time the position in the own history gives the order, then the order of the projects
    assertThat(recents.map { it.text }).containsExactly("guest-app", "owner-old", "owner-app", "guest-old")
  }

  @Test
  fun `a start gives the history entry a start time and an old entry reads without one`() {
    val state = XmlSerializer.deserialize(JDOMUtil.load("""
      <component name="RunConfigurationStartHistory">
        <option name="history">
          <set>
            <option value="Fake.first" />
          </set>
        </option>
      </component>""".trimIndent()), RunConfigurationStartHistory.State::class.java)
    assertThat(state.history.map { it.setting to it.startTime }).isEqualTo(state.history.map { it.setting to 0L })

    val element = RunConfigurationStartHistory.Element("Fake.second").also { it.startTime = 42 }
    assertThat(element).describedAs("the start time is no part of the identity").isEqualTo(RunConfigurationStartHistory.Element("Fake.second"))
    val written = JDOMUtil.write(checkNotNull(XmlSerializer.serialize(RunConfigurationStartHistory.State().also { it.history = mutableSetOf(element) })))
    assertThat(written).contains("startTime=\"42\"")
  }

  @Test
  fun `the pinned configurations of each run project show, and one unique id in two projects stays apart`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerBuild = addConfiguration(owner, "build")
    val guestBuild = addConfiguration(guest, "build")
    val guestApp = addConfiguration(guest, "guest-app")
    assertThat(guestBuild.uniqueID).isEqualTo(ownerBuild.uniqueID)

    RunConfigurationStartHistory.getInstance(guest).togglePin(guestBuild)
    var rows = popupRows(owner)
    assertThat(rows.filter { it.tag == TAG_PINNED }.map { it.text to it.greyText }).containsExactly("build" to "guest")
    assertThat(rows.filter { it.tag == TAG_HIDDEN }.map { it.text to it.greyText })
      .describedAs("the configuration of the owner with the same id is not pinned")
      .containsExactly("build" to "owner", "guest-app" to "guest")

    // the Pin action of a row of the guest works for the guest, also when the event has the owner
    val guestAppRow = rows.single { it.tag == TAG_HIDDEN && it.configuration === guestApp }
    val pin = (guestAppRow.action as ActionGroup).getChildren(null).single { it.javaClass.simpleName == "PinConfigurationAction" }
    withContext(Dispatchers.EDT) { pin.actionPerformed(eventOf(pin, owner)) }
    RunConfigurationStartHistory.getInstance(owner).togglePin(ownerBuild)

    assertThat(RunConfigurationStartHistory.getInstance(guest).pinned()).containsExactly(guestBuild.uniqueID, guestApp.uniqueID)
    rows = popupRows(guest)
    assertThat(rows.filter { it.tag == TAG_PINNED }.map { it.text to it.greyText })
      .describedAs("the pinned rows of one project are one block, in the order of the projects")
      .containsExactly("build" to "owner", "build" to "guest", "guest-app" to "guest")
    assertThat(rows.filter { it.tag == TAG_HIDDEN }).isEmpty()
  }

  @Test
  fun `a search finds a row by the name of its project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerApp = addConfiguration(owner, "owner-app")
    addConfiguration(owner, "owner-service", folder = "Services")
    val guestApp = addConfiguration(guest, "guest-app")
    setHistory(owner, ownerApp to 5L)
    RunConfigurationStartHistory.getInstance(guest).togglePin(guestApp)

    val rows = popupRows(owner).filter { it.configuration != null }

    assertThat(rows.map { Triple(it.tag, it.text, it.synonyms) }).containsExactly(
      Triple(TAG_PINNED, "guest-app", listOf("guest")),
      Triple(TAG_RECENT, "owner-app", listOf("owner")),
      Triple(TAG_HIDDEN, "owner-service", listOf("owner")),
    )
    assertThat(rows.last().action.templatePresentation.getClientProperty(ActionUtil.SECONDARY_TEXT)).isEqualTo("Services")
  }

  @Test
  fun `an unknown configuration with the name of a known one has no search row and no count`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerApp = addConfiguration(owner, "owner-app")
    val known = addConfiguration(guest, "shared")
    // the run lists hide an unknown configuration that has the name of a known one, and show the other unknown ones
    val twin = addConfiguration(guest, "shared", factory = UnknownConfigurationType.getInstance())
    val unknown = addConfiguration(guest, "unknown", factory = UnknownConfigurationType.getInstance())

    val rows = popupRows(owner)

    val directory = rows.single { it.tag == TAG_DIRECTORY && it.isPopupGroup && it.text == "guest" }
    assertThat(directory.greyText).describedAs("the count is the number of the configurations that the directory shows").isEqualTo("2")
    val searchRows = rows.filter { it.tag == TAG_HIDDEN }.mapNotNull { it.configuration }
    assertThat(searchRows).describedAs("a search shows the configurations that the directories show")
      .containsExactlyInAnyOrder(ownerApp, known, unknown)
      .doesNotContain(twin)
  }

  @Test
  fun `a pick of a row selects the configuration in its project and makes it the current run configuration`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerApp = addConfiguration(owner, "owner-app")
    val guestApp = addConfiguration(guest, "guest-app")
    RunManager.getInstance(owner).selectedConfiguration = ownerApp
    WindowManagerEx.getInstanceEx().setActiveProject(owner)

    val row = popupRows(owner).single { it.tag == TAG_HIDDEN && it.configuration === guestApp }
    withContext(Dispatchers.EDT) { row.action.actionPerformed(eventOf(row.action, owner)) }

    assertThat(RunManager.getInstance(guest).selectedConfiguration).isSameAs(guestApp)
    assertThat(RunManager.getInstance(owner).selectedConfiguration).isSameAs(ownerApp)
    assertThat(FrameRunConfigurations.currentConfigurationOf(owner)).isSameAs(guestApp)
  }

  private class Row(val action: AnAction) {
    val tag: String? get() = action.templatePresentation.getClientProperty(ActionUtil.SEARCH_TAG)
    val greyText: String? get() = action.templatePresentation.getClientProperty(ROW_GREY_TEXT)
    val isPopupGroup: Boolean get() = action.templatePresentation.isPopupGroup
    val isEnabled: Boolean
      get() {
        val event = AnActionEvent.createEvent(action, DataContext.EMPTY_CONTEXT, null, ActionPlaces.MAIN_MENU, ActionUiKind.NONE, null)
        action.update(event)
        return event.presentation.isEnabled
      }
    val configuration: RunnerAndConfigurationSettings? get() = (action as? SelectConfigAction)?.configuration
    val text: String? get() = configuration?.name ?: action.templatePresentation.text
    val synonyms: List<String> get() = action.synonyms.map { it.get() }
  }

  /** The rows of the popup for an event of [project], with the groups that are no sub-popup replaced by their children. */
  private fun popupRows(project: Project): List<Row> {
    val group = ActionManager.getInstance().getAction("RunConfigurationsActionGroup") as ActionGroup
    return rowsOf(group, eventOf(group, project))
  }

  private fun rowsOf(group: ActionGroup, event: AnActionEvent? = null): List<Row> {
    val rows = ArrayList<Row>()
    for (child in group.getChildren(event)) {
      when {
        child is Separator -> continue
        child is SelectConfigAction -> rows.add(Row(child))
        child is ActionGroup && !child.templatePresentation.isPopupGroup -> rows.addAll(rowsOf(child))
        else -> rows.add(Row(child))
      }
    }
    return rows
  }

  private fun configurationNames(rows: List<Row>): List<String> = rows.mapNotNull { it.configuration?.name }.distinct()

  private fun addConfiguration(
    project: Project,
    name: String,
    folder: String? = null,
    factory: ConfigurationFactory = FakeConfigurationFactory.INSTANCE,
  ): RunnerAndConfigurationSettings {
    val runManager = RunManager.getInstance(project)
    val configuration = runManager.createConfiguration(name, factory)
    configuration.folderName = folder
    runManager.addConfiguration(configuration)
    return configuration
  }

  /** Sets the start history of [project]: the configurations in the order of the history, each with its start time. */
  private fun setHistory(project: Project, vararg entries: Pair<RunnerAndConfigurationSettings, Long>) {
    val history = entries.mapTo(LinkedHashSet()) { (configuration, startTime) ->
      RunConfigurationStartHistory.Element(configuration.uniqueID).also { it.startTime = startTime }
    }
    RunConfigurationStartHistory.getInstance(project).loadState(RunConfigurationStartHistory.State().also { it.history = history })
  }

  private fun setRecentLimit(limit: Int) {
    val before = AdvancedSettings.getInt(RECENT_LIMIT)
    AdvancedSettings.setInt(RECENT_LIMIT, limit)
    Disposer.register(disposable) { AdvancedSettings.setInt(RECENT_LIMIT, before) }
  }

  private fun eventOf(action: AnAction, project: Project): AnActionEvent {
    val context = DataContext { dataId -> if (CommonDataKeys.PROJECT.`is`(dataId)) project else null }
    return AnActionEvent.createEvent(action, context, null, ActionPlaces.MAIN_MENU, ActionUiKind.NONE, null)
  }

  private suspend fun openOwner(name: String): Project {
    return open(directory(name), OpenProjectTask(createTestOpenProjectOptions()) { isNewProject = true })
  }

  private suspend fun openGuest(name: String, owner: Project): Project {
    return open(directory(name), OpenProjectTask(createTestOpenProjectOptions()) {
      isNewProject = true
      implOptions = OpenProjectImplOptions(frameOwner = owner)
    })
  }

  private suspend fun open(path: Path, options: OpenProjectTask): Project {
    return checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(path, options)) { "No project opened at $path" }
  }

  private suspend fun directory(name: String): Path = withContext(Dispatchers.IO) {
    directoryFixture.get().resolve(name).createDirectories()
  }
}
