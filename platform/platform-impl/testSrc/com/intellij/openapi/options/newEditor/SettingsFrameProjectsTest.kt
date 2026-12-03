// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.options.newEditor

import com.intellij.ide.actions.ShowSettingsUtilImpl
import com.intellij.ide.actions.selectRequester
import com.intellij.ide.ui.search.SearchableOptionsRegistrar
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.actionSystem.impl.Utils
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.extensions.BaseExtensionPointName
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.ExtensionPoint
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.extensions.impl.ExtensionPointImpl
import com.intellij.openapi.extensions.impl.ExtensionsAreaImpl
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableEP
import com.intellij.openapi.options.ConfigurableGroup
import com.intellij.openapi.options.ex.ConfigurableCardPanel
import com.intellij.openapi.options.ex.ConfigurableVisitor
import com.intellij.openapi.options.ex.ConfigurableWrapper
import com.intellij.openapi.options.ex.FrameProjectConfigurable
import com.intellij.openapi.options.ex.FrameProjectsConfigurableGroup
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesProvider
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.ProjectFrameProjectOrderListener
import com.intellij.openapi.wm.ex.ProjectFrameProjectOrderProvider
import com.intellij.openapi.wm.ex.ProjectFrameUiPolicy
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.ComponentUtil
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.ui.tabs.impl.SingleHeightTabs
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.withForcedRespectIsShowingClientProperty
import com.intellij.util.ui.withShowingChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.Point
import java.awt.event.ActionEvent
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.event.DocumentEvent
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val APP_PAGE_ID = "settingsFrameProjectsTest.app"
private const val PROJECT_PAGE_ID = "settingsFrameProjectsTest.project"

/** An application-level page below the project-level page. */
private const val APP_CHILD_PAGE_ID = "settingsFrameProjectsTest.appChild"

/** A project-level page below the project-level page. */
private const val PROJECT_CHILD_PAGE_ID = "settingsFrameProjectsTest.projectChild"

/** An extension point of the application that the dynamic project-level test page depends on. */
@Suppress("UnresolvedPluginConfigReference")
private val TEST_PAGE_DEPENDENCY = ExtensionPointName<Runnable>("com.intellij.openapi.options.settingsFrameProjectsTest.dependency")

/**
 * The Settings window of a frame that shows several projects, see [SettingsFrameProjects] and [FrameProjectsConfigurableGroup].
 * A unit test has no frame, so the record of the test window manager makes `guest` a frame guest of `owner`.
 * The test masks the settings pages of the application and of both projects, so each tree holds only the test pages.
 */
@TestApplication
@Timeout(60)
internal class SettingsFrameProjectsTest {
  // the selector lists only an open project: a frame guest that still opens is not initialized
  private val owner by projectFixture(openAfterCreation = true)
  private val guest by projectFixture(openAfterCreation = true)

  /** A project that joins the frame of `owner` while the Settings window is open. */
  private val third by projectFixture(openAfterCreation = true)

  private val testPluginDescriptor = DefaultPluginDescriptor(
    PluginId.getId("com.intellij.openapi.options.settingsFrameProjectsTest"),
    SettingsFrameProjectsTest::class.java.classLoader,
  )

  /** The parent of the masks of the project-level pages of each project, and the mask that is in effect. */
  private val projectMasks = HashMap<Project, Disposable>()
  private val pageMasks = HashMap<Project, Disposable>()

  /** `true` when the declaration of the project-level test page says that the page builds its child pages itself. */
  private var isProjectPageDynamic = false

  @Test
  fun `the selector lists the frame owner and its frame guests`(): Unit = inFrame {
    assertThat(SettingsFrameProjects.create(owner)!!.projects).containsExactly(owner, guest)
  }

  @Test
  fun `a frame without a frame guest has no selector`(): Unit = inFrame {
    WindowManagerEx.getInstanceEx().removeFrameGuest(guest)

    assertThat(SettingsFrameProjects.create(owner)).isNull()
  }

  @Test
  fun `a frame owner without settings of its own is not in the selector`(): Unit = inFrame { disposable ->
    suppressSettingsOfOwner(disposable)

    assertThat(SettingsFrameProjects.create(owner)!!.projects).containsExactly(guest)
  }

  @Test
  fun `a frame owner without settings of its own and without an open frame guest gets only the application-level pages`(): Unit = inFrame { disposable ->
    suppressSettingsOfOwner(disposable)
    WindowManagerEx.getInstanceEx().removeFrameGuest(guest)

    val projects = SettingsFrameProjects.create(owner)!!
    val group = createGroup(projects, disposable)

    assertThat(projects.projects).isEmpty()
    assertThat(projects.selected).isSameAs(owner)
    assertThat(findPages(group, APP_PAGE_ID)).hasSize(1)
    assertThat(findPages(group, PROJECT_PAGE_ID)).describedAs("The frame owner shows no project-level page of its own").isEmpty()
    assertThat(group.canJoin()).isTrue()

    WindowManagerEx.getInstanceEx().addFrameGuest(owner, guest)
    var hasNewNodes = false
    SettingsFrameGuestJoins.join(group, guest) { hasNewNodes = it }

    assertThat(hasNewNodes).isTrue()
    assertThat(projects.projects).containsExactly(guest)
    assertThat(projects.selected).isSameAs(guest)
    assertThat(findPages(group, APP_PAGE_ID)).describedAs("The application-level page stays one page").hasSize(1)
    val page = projectPage(group)
    assertThat(page.projectsWithPage).containsExactly(guest)
    assertThat(ConfigurableCardPanel.createConfigurableComponent(page)).isNotNull()
    assertThat(ConfigurableWrapper.cast(FrameProjectsTestProjectPage::class.java, page)).isSameAs(pageOf(guest))
    page.disposeUIResources()
  }

  @Test
  fun `a frame guest that joins a window with no project adds no second application-level child page`(): Unit = inFrame(withAppChildPage = true) { disposable ->
    suppressSettingsOfOwner(disposable)
    WindowManagerEx.getInstanceEx().removeFrameGuest(guest)
    val group = createGroup(SettingsFrameProjects.create(owner)!!, disposable)
    val parent = projectPage(group)
    assertThat(parent.projectsWithPage).describedAs("The parent of the application-level page has no page of a project").isEmpty()
    assertThat(findPages(group, APP_CHILD_PAGE_ID)).hasSize(1)

    WindowManagerEx.getInstanceEx().addFrameGuest(owner, guest)
    SettingsFrameGuestJoins.join(group, guest) {}

    assertThat(findPages(group, APP_CHILD_PAGE_ID)).describedAs("The application-level child page stays one page").hasSize(1)
    assertThat(projectPage(group)).describedAs("The tree keeps its page").isSameAs(parent)
    assertThat(parent.projectsWithPage).containsExactly(guest)
  }

  @Test
  fun `a page that only the closed project has leaves the tree and a join brings it back`(): Unit = inFrame(projectsWithPage = { listOf(guest) }) { disposable ->
    val projects = SettingsFrameProjects.create(owner)!!
    val group = createGroup(projects, disposable)
    val page = projectPage(group)

    val removed = group.forget(guest)
    projects.remove(guest)

    assertThat(removed).containsExactly(page)
    assertThat(findPages(group, PROJECT_PAGE_ID)).isEmpty()
    assertThat(findPages(group, APP_PAGE_ID)).hasSize(1)

    var hasNewNodes = false
    SettingsFrameGuestJoins.join(group, guest) { hasNewNodes = it }

    assertThat(hasNewNodes).isTrue()
    assertThat(projectPage(group).projectsWithPage).containsExactly(guest)
    assertThat(findPages(group, APP_PAGE_ID)).describedAs("The application-level page stays one page").hasSize(1)
  }

  @Test
  fun `a page that no project has stays in the tree as the parent of an application-level page`(): Unit = inFrame(withAppChildPage = true) { disposable ->
    suppressSettingsOfOwner(disposable)
    val projects = SettingsFrameProjects.create(owner)!!
    val group = createGroup(projects, disposable)
    val page = projectPage(group)

    val removed = group.forget(guest)
    projects.remove(guest)

    assertThat(removed).isEmpty()
    assertThat(projectPage(group)).isSameAs(page)
    assertThat(page.projectsWithPage).isEmpty()
    assertThat(findPages(group, APP_CHILD_PAGE_ID)).hasSize(1)
    val component = ConfigurableCardPanel.createConfigurableComponent(page)!!
    assertThat(UIUtil.findComponentOfType(component, JBPanelWithEmptyText::class.java)).isNotNull()
    page.disposeUIResources()
  }

  @Test
  fun `a copied Settings path finds a page of the tree of several projects`(): Unit = inFrame(withAppChildPage = true) { disposable ->
    val group = createGroup(SettingsFrameProjects.create(owner)!!, disposable)
    val page = projectPage(group)
    val childPage = findPages(group, APP_CHILD_PAGE_ID).single()

    assertThat(findByPath(group, page)).containsExactly(page)
    assertThat(findByPath(group, childPage)).describedAs("The path goes through the page of several projects").containsExactly(childPage)
  }

  @Test
  fun `the frame owner stores the selection for the next window`(): Unit = inFrame {
    SettingsFrameProjects.create(owner)!!.select(guest)

    assertThat(SettingsFrameProjects.create(owner)!!.selected).isSameAs(guest)
  }

  @Test
  fun `the tree holds an application-level page once and one page for the project-level pages of all the projects`(): Unit = inFrame { disposable ->
    val projects = SettingsFrameProjects.create(owner)!!
    val group = createGroup(projects, disposable)

    assertThat(SettingsFrameProjects.of(listOf(group))).isSameAs(projects)
    assertThat(findPages(group, APP_PAGE_ID)).singleElement().isInstanceOf(ConfigurableWrapper::class.java)
    assertThat(findPages(group, PROJECT_PAGE_ID)).singleElement().isInstanceOf(FrameProjectConfigurable::class.java)
  }

  @Test
  fun `a project-level page keeps the change of a project while it shows another project`(): Unit = inFrame { disposable ->
    val projects = SettingsFrameProjects.create(owner)!!
    val page = projectPage(createGroup(projects, disposable))

    // as the Settings editor does: the component, then a reset
    assertThat(ConfigurableCardPanel.createConfigurableComponent(page)).isNotNull()
    assertThat(pageOf(owner).resets).describedAs("The first page is reset once").isEqualTo(1)
    pageOf(owner).modified = true

    projects.select(guest)
    page.showSelectedProject()

    assertThat(ConfigurableWrapper.cast(FrameProjectsTestProjectPage::class.java, page)).isSameAs(pageOf(guest))
    assertThat(pageOf(guest).resets).isEqualTo(1)
    assertThat(page.isModified).describedAs("The change of the frame owner waits for Apply").isTrue()

    page.apply()

    assertThat(pageOf(owner).applies).isEqualTo(1)
    assertThat(pageOf(guest).applies).describedAs("Only a modified page is applied").isZero()
    assertThat(page.isModified).isFalse()
    page.disposeUIResources()
  }

  @Test
  fun `a page shows the first project that has it while the selected project has none`(): Unit = inFrame(projectsWithPage = { listOf(guest) }) { disposable ->
    val projects = SettingsFrameProjects.create(owner)!!
    val page = projectPage(createGroup(projects, disposable))

    assertThat(page.projectsWithPage).containsExactly(guest)
    val component = ConfigurableCardPanel.createConfigurableComponent(page)!!
    assertThat(projects.selected).describedAs("The selection stays").isSameAs(owner)
    assertThat(page.shownProject).isSameAs(guest)
    assertThat(UIUtil.findComponentOfType(component, JBPanelWithEmptyText::class.java)).isNull()
    assertThat(ConfigurableWrapper.cast(FrameProjectsTestProjectPage::class.java, page)).isSameAs(pageOf(guest))
    page.disposeUIResources()
  }

  @Test
  fun `the selector above a page has no tab for a project without that page`(): Unit = inFrame(projectsWithPage = { listOf(guest) }) { disposable ->
    withForcedRespectIsShowingClientProperty {
      val projects = SettingsFrameProjects.create(owner)!!
      val group = createGroup(projects, disposable)
      val page = projectPage(group)
      val editor = createEditor(group, page, disposable)
      val tabs = UIUtil.findComponentOfType(editor.content, SingleHeightTabs::class.java)!!

      waitFor("the selector above the project-level page") { isVisibleIn(editor.content, tabs) }
      assertThat(tabs.tabs.map { it.`object` }).containsExactly(guest)
      assertThat(tabs.selectedInfo?.`object`).isSameAs(guest)
      assertThat(projects.selected).isSameAs(owner)
    }
  }

  @Test
  fun `the project of the data context over a project-level page is the project that the page shows`(): Unit = inFrame(
    projectsWithPage = { listOf(guest) },
  ) { disposable ->
    withForcedRespectIsShowingClientProperty {
      val projects = SettingsFrameProjects.create(owner)!!
      val group = createGroup(projects, disposable)
      val page = projectPage(group)
      val editor = createEditor(group, page, disposable)
      inWindowOf(owner, editor)
      waitFor("the project-level page") { editor.selectedConfigurable === page }

      assertThat(projects.selected).describedAs("The selection stays").isSameAs(owner)
      assertThat(projectOfDataContext(editor.content)).isSameAs(guest)
    }
  }

  @Test
  fun `the project of the data context over an application-level page is the selected project`(): Unit = inFrame { disposable ->
    withForcedRespectIsShowingClientProperty {
      val projects = SettingsFrameProjects.create(owner)!!
      val group = createGroup(projects, disposable)
      val appPage = findPages(group, APP_PAGE_ID).single()
      val editor = createEditor(group, appPage, disposable)
      inWindowOf(owner, editor)
      waitFor("the application-level page") { editor.selectedConfigurable === appPage }
      assertThat(projectOfDataContext(editor.content)).isSameAs(owner)

      projects.select(guest)

      assertThat(projectOfDataContext(editor.content)).isSameAs(guest)
    }
  }

  @Test
  fun `a project that closes leaves the selector and takes its pages with it`(): Unit = inFrame { disposable ->
    val projects = SettingsFrameProjects.create(owner)!!
    val group = createGroup(projects, disposable)
    val page = projectPage(group)
    projects.select(guest)
    assertThat(ConfigurableCardPanel.createConfigurableComponent(page)).isNotNull()
    pageOf(guest).modified = true

    group.forget(guest)
    projects.remove(guest)
    page.showSelectedProject()

    assertThat(projects.projects).containsExactly(owner)
    assertThat(projects.selected).isSameAs(owner)
    assertThat(page.isModified).describedAs("The change of the closed project is gone").isFalse()
    assertThat(ConfigurableWrapper.cast(FrameProjectsTestProjectPage::class.java, page)).isSameAs(pageOf(owner))
    page.disposeUIResources()
  }

  @Test
  fun `a page that a frame guest gets while the Settings window is open builds the tree again`(): Unit = inFrame(projectsWithPage = { listOf(owner) }) { disposable ->
    val projects = SettingsFrameProjects.create(owner)!!
    val group = createGroup(projects, disposable)
    var updates = 0
    group.addListener { updates++ }
    assertThat(projectPage(group).projectsWithPage).containsExactly(owner)

    maskProjectPage(guest, hasPage = true, fireEvents = true)

    assertThat(updates).describedAs("The extension point of the frame guest tells the group").isGreaterThan(0)
    assertThat(projectPage(group).projectsWithPage).containsExactly(owner, guest)

    group.forget(guest)
    projects.remove(guest)
    val updatesAfterClose = updates
    maskProjectPage(guest, hasPage = false, fireEvents = true)

    assertThat(updates).describedAs("The group listens to no extension point of a closed project").isEqualTo(updatesAfterClose)
  }

  @Test
  fun `a tech change of a frame guest while the Settings window is open builds the tree again`(): Unit = inFrame(projectsWithPage = { listOf(owner) }) { disposable ->
    val projects = SettingsFrameProjects.create(owner)!!
    val group = createGroup(projects, disposable)
    var updates = 0
    group.addListener { updates++ }
    // a tech change gives other pages to the project and fires no event of the extension point
    maskProjectPage(guest, hasPage = true, fireEvents = false)

    publishTechnologyChange(guest)

    assertThat(updates).describedAs("The tech change of the frame guest tells the group").isGreaterThan(0)
    assertThat(projectPage(group).projectsWithPage).containsExactly(owner, guest)

    group.forget(guest)
    projects.remove(guest)
    val updatesAfterClose = updates
    publishTechnologyChange(guest)

    assertThat(updates).describedAs("The group listens to no tech change of a closed project").isEqualTo(updatesAfterClose)
  }

  @Test
  fun `a page that the tree gets when it is built again tells the group about a change of its extension point`(): Unit = inFrame(
    projectsWithPage = { emptyList() },
    withDynamicProjectPage = true,
  ) { disposable ->
    (ApplicationManager.getApplication().extensionArea as ExtensionsAreaImpl)
      .registerExtensionPoint(TEST_PAGE_DEPENDENCY, Runnable::class.java.name, ExtensionPoint.Kind.INTERFACE, disposable)
    // the parent of the mask is older than the group, so the mask ends after the group
    val maskParent = Disposer.newDisposable(disposable)
    val group = createGroup(SettingsFrameProjects.create(owner)!!, disposable)
    var updates = 0
    group.addListener { updates++ }
    maskProjectPage(guest, hasPage = true, fireEvents = true)
    assertThat(projectPage(group).projectsWithPage).containsExactly(guest)
    val updatesAfterBuild = updates

    ExtensionTestUtil.maskExtensions(TEST_PAGE_DEPENDENCY, listOf(Runnable {}), maskParent, fireEvents = true)

    assertThat(updates).describedAs("The point of the page of the new tree tells the group").isGreaterThan(updatesAfterBuild)
  }

  @Test
  fun `a page keeps no project that closed`(): Unit = inFrame(projectsWithPage = { listOf(guest, third) }) { disposable ->
    WindowManagerEx.getInstanceEx().addFrameGuest(owner, third)
    val projects = SettingsFrameProjects.create(owner)!!
    val group = createGroup(projects, disposable)
    val page = projectPage(group)
    assertThat((page.declaration as ConfigurableWrapper).project).isSameAs(guest)

    group.forget(guest)
    projects.remove(guest)

    assertThat((page.declaration as ConfigurableWrapper).project).describedAs("The declaration is of an open project").isSameAs(third)
    assertThat(page.displayName).isEqualTo("Project Page")
    assertThat(SettingsTreeView.prepareProject(null, page)).describedAs("A tree node keeps the frame owner").isSameAs(owner)
  }

  @Test
  fun `the first page is reset once outside the creation of its component and keeps its decoration`(): Unit = inFrame { disposable ->
    val page = projectPage(createGroup(SettingsFrameProjects.create(owner)!!, disposable))

    val component = ConfigurableCardPanel.createConfigurableComponent(page)!!

    assertThat(pageOf(owner).resets).isEqualTo(1)
    assertThat(pageOf(owner).resetsInsideCreate).describedAs("The reset runs outside the read action of the creation").isZero()
    assertThat(UIUtil.findComponentOfType(component, JScrollPane::class.java)).describedAs("The page keeps its scroll pane").isNotNull()
    page.disposeUIResources()
  }

  @Test
  fun `a page that shows again is not reset again`(): Unit = inFrame { disposable ->
    val projects = SettingsFrameProjects.create(owner)!!
    val page = projectPage(createGroup(projects, disposable))
    assertThat(ConfigurableCardPanel.createConfigurableComponent(page)).isNotNull()

    for (project in listOf(guest, owner, guest)) {
      projects.select(project)
      page.showSelectedProject()
    }

    assertThat(pageOf(owner).resets).isEqualTo(1)
    assertThat(pageOf(guest).resets).isEqualTo(1)
    page.disposeUIResources()
  }

  @Test
  fun `a change of the shown project keeps the scroll positions of the page`(): Unit = inFrame { disposable ->
    pageHeights.put(owner, 2000)
    pageHeights.put(guest, 2000)
    val projects = SettingsFrameProjects.create(owner)!!
    val page = projectPage(createGroup(projects, disposable))
    val component = showInWindow(page)
    scroll(component, Point(0, 500), Point(0, 300))

    projects.select(guest)
    page.showSelectedProject()

    assertThat(ConfigurableWrapper.cast(FrameProjectsTestProjectPage::class.java, page)).isSameAs(pageOf(guest))
    assertThat(scrollPositionsOf(component)).describedAs("The page of the frame guest takes the positions of the page of the frame owner")
      .containsExactly(Point(0, 500), Point(0, 300))

    scroll(component, Point(0, 40), Point(0, 700))
    projects.select(owner)
    page.showSelectedProject()

    assertThat(scrollPositionsOf(component)).describedAs("The page of the frame owner follows the page of the frame guest")
      .containsExactly(Point(0, 40), Point(0, 700))
    page.disposeUIResources()
  }

  @Test
  fun `a page that is shorter than the scroll position shows its end`(): Unit = inFrame { disposable ->
    pageHeights.put(owner, 2000)
    pageHeights.put(guest, 400)
    val projects = SettingsFrameProjects.create(owner)!!
    val page = projectPage(createGroup(projects, disposable))
    val component = showInWindow(page)
    scroll(component, Point(0, 500), Point(0, 600))

    projects.select(guest)
    page.showSelectedProject()

    val (pagePane, innerPane) = scrollPanesOf(component)
    assertThat(pagePane.viewport.viewPosition).isEqualTo(Point(0, 400 - pagePane.viewport.extentSize.height))
    assertThat(innerPane.viewport.viewPosition).isEqualTo(Point(0, 400 - innerPane.viewport.extentSize.height))
    page.disposeUIResources()
  }

  @Test
  fun `the Apply button applies the change of each project`(): Unit = withGuestPage { editor, page ->
    pageOf(owner).modified = true
    pageOf(guest).modified = true
    editor.checkCurrentModified()
    val apply = editor.getApplyAction()!!
    assertThat(apply.isEnabled).describedAs("Apply is enabled for a change").isTrue()

    apply.actionPerformed(ActionEvent(editor, ActionEvent.ACTION_PERFORMED, null))

    assertThat(pageOf(owner).applies).isEqualTo(1)
    assertThat(pageOf(guest).applies).isEqualTo(1)
    assertThat(page.isModified).isFalse()
    assertThat(editor.isModified).isFalse()
  }

  @Test
  fun `the Apply button keeps the change of a page whose state the page of another project shares`(): Unit = withGuestPage { editor, page ->
    sharedValue = 0
    pageOf(owner).value = 1
    editor.checkCurrentModified()

    editor.getApplyAction()!!.actionPerformed(ActionEvent(editor, ActionEvent.ACTION_PERFORMED, null))

    assertThat(sharedValue).describedAs("The page of the frame guest does not write its old value back").isEqualTo(1)
    assertThat(pageOf(guest).applies).isZero()
    assertThat(pageOf(guest).value).describedAs("The page of the frame guest shows the applied value").isEqualTo(1)
    assertThat(page.isModified).isFalse()
    assertThat(editor.isModified).isFalse()
  }

  @Test
  fun `Apply of the pages of a frame guest resets the page of another project that shares their state`(): Unit = withGuestPage { editor, page ->
    sharedValue = 0
    pageOf(guest).value = 1

    assertThat(editor.applyFrameProject(guest)).isTrue()

    assertThat(sharedValue).isEqualTo(1)
    assertThat(pageOf(owner).value).describedAs("The page of the frame owner shows the applied value").isEqualTo(1)
    assertThat(page.isModified).isFalse()
  }

  @Test
  fun `Apply in the question of a frame guest that closes applies only the pages of the guest`(): Unit = withGuestPage { editor, page ->
    pageOf(owner).modified = true
    pageOf(guest).modified = true

    assertThat(SettingsFrameGuestClose.canClose(editor, guest) { Messages.YES }).isTrue()

    assertThat(pageOf(guest).applies).isEqualTo(1)
    assertThat(pageOf(owner).applies).isZero()
    assertThat(page.isModified).describedAs("The change of the frame owner waits for Apply").isTrue()
  }

  @Test
  fun `Don't Save in the question of a frame guest that closes drops only the change of the guest`(): Unit = withGuestPage { editor, page ->
    pageOf(owner).modified = true
    pageOf(guest).modified = true

    assertThat(SettingsFrameGuestClose.canClose(editor, guest) { Messages.NO }).isTrue()

    assertThat(pageOf(guest).cancels).isEqualTo(1)
    assertThat(pageOf(guest).applies).isZero()
    assertThat(pageOf(owner).cancels).isZero()
    assertThat(page.isModified).describedAs("The change of the frame owner waits for Apply").isTrue()
    assertThat(editor.isModified).describedAs("The editor keeps the mark of the page for the change of the frame owner").isTrue()
  }

  @Test
  fun `Cancel in the question of a frame guest that closes keeps the guest open and its change`(): Unit = withGuestPage { editor, _ ->
    pageOf(guest).modified = true

    assertThat(SettingsFrameGuestClose.canClose(editor, guest) { Messages.CANCEL }).isFalse()

    assertThat(pageOf(guest).applies).isZero()
    assertThat(pageOf(guest).cancels).isZero()
    assertThat(pageOf(guest).modified).isTrue()
  }

  @Test
  fun `a frame guest without a change closes with no question`(): Unit = withGuestPage { editor, _ ->
    assertThat(SettingsFrameGuestClose.canClose(editor, guest) { error("no question is expected") }).isTrue()
  }

  @Test
  fun `the Settings tool window asks before a frame guest with a change closes`(): Unit = inFrame { disposable ->
    withForcedRespectIsShowingClientProperty {
      val projects = SettingsFrameProjects.create(owner)!!
      val group = createGroup(projects, disposable)
      val page = projectPage(group)
      val manager = SettingsToolWindowManager.getInstance(owner)
      val editor = manager.createEditor(listOf(group), page, filter = null)
      // the editor of the tool window lives as long as the project, so the tree goes before the masks of the pages
      Disposer.register(disposable) { Disposer.dispose(group) }
      markAsShowing(manager.sidebar)
      markAsShowing(manager.content)
      showGuestPage(editor, projects, page)
      pageOf(guest).modified = true
      var answer = Messages.CANCEL
      TestDialogManager.setTestDialog(TestDialog { answer }, disposable)

      assertThat(ProjectManagerEx.getInstanceEx().canClose(guest)).describedAs("Cancel keeps the frame guest open").isFalse()

      answer = Messages.YES
      assertThat(ProjectManagerEx.getInstanceEx().canClose(guest)).isTrue()
      assertThat(pageOf(guest).applies).isEqualTo(1)
    }
  }

  @Test
  fun `the Settings tool window shows the merged tree and the project tabs of the frame`(): Unit = inFrame { disposable ->
    val manager = SettingsToolWindowManager.getInstance(owner)
    // the editor of the tool window lives as long as the project. Its tree goes before the masks of the pages,
    // otherwise the end of the masks builds the tree of the real pages
    Disposer.register(disposable) { manager.configurableGroups.forEach { Disposer.dispose(it as FrameProjectsConfigurableGroup) } }

    manager.createEditorInBackground()

    waitFor("the tree of the frame", 30.seconds) { manager.configurableGroups.any { it is FrameProjectsConfigurableGroup } }
    assertThat(UIUtil.findComponentOfType(manager.content, SingleHeightTabs::class.java)).isNotNull()
  }

  @Test
  fun `a new Settings window shows the frame guest that asked for it`(): Unit = inFrame { disposable ->
    // the frame owner stores its own tab as the last selection
    SettingsFrameProjects.create(owner)!!.apply {
      select(guest)
      select(owner)
    }

    val groups = FrameProjectsConfigurableGroup.buildSettingsWindowGroups(guest)
    groups.forEach { Disposer.register(disposable, it as FrameProjectsConfigurableGroup) }
    val projects = SettingsFrameProjects.of(groups)!!
    assertThat(projects.frameOwner).describedAs("The window belongs to the frame owner").isSameAs(owner)
    assertThat(projects.selected).isSameAs(owner)

    selectRequester(groups, guest)

    assertThat(projects.selected).isSameAs(guest)
  }

  @Test
  fun `a frame guest that asks for a page without an id gets the tree of the frame`(): Unit = inFrame { disposable ->
    var windowProject: Project? = null
    var shownGroups: List<ConfigurableGroup> = emptyList()
    var selectedPage: Configurable? = null
    val util = object : ShowSettingsUtilImpl() {
      override fun doShow(
        project: Project?,
        groups: () -> List<ConfigurableGroup>,
        toSelect: (List<ConfigurableGroup>) -> Configurable?,
        filter: String?,
      ) {
        windowProject = project
        shownGroups = groups()
        shownGroups.filterIsInstance<Disposable>().forEach { Disposer.register(disposable, it) }
        selectedPage = toSelect(shownGroups)
      }
    }
    val pageWithoutId = FrameProjectsTestAppPage()

    util.showSettingsDialog(guest, pageWithoutId)

    assertThat(windowProject).describedAs("The window belongs to the frame owner").isSameAs(owner)
    val projects = SettingsFrameProjects.of(shownGroups)
    assertThat(projects).describedAs("The window shows the tree of all the projects of the frame").isNotNull()
    assertThat(projects!!.projects).containsExactly(owner, guest)
    assertThat(projects.selected).isSameAs(guest)
    assertThat(selectedPage).isSameAs(pageWithoutId)
  }

  @Test
  fun `the Settings action of a frame guest shows the tree of the frame through the overridable function`(): Unit = inFrame { disposable ->
    var windowProject: Project? = null
    var shownGroups: List<ConfigurableGroup> = emptyList()
    // the backend of the split mode overrides this function to show the window on the frontend
    val util = object : ShowSettingsUtilImpl() {
      override suspend fun showSettingsDialog(project: Project, groups: List<ConfigurableGroup>) {
        windowProject = project
        shownGroups = groups
        groups.filterIsInstance<Disposable>().forEach { Disposer.register(disposable, it) }
      }
    }

    withContext(Dispatchers.Default) {
      util.showSettingsDialog(guest)
    }

    assertThat(windowProject).describedAs("The window belongs to the frame owner").isSameAs(owner)
    val projects = SettingsFrameProjects.of(shownGroups)
    assertThat(projects).describedAs("The window shows the tree of all the projects of the frame").isNotNull()
    assertThat(projects!!.selected).isSameAs(guest)
  }

  @Test
  fun `an open Settings window shows the frame guest that asked for it`(): Unit = inFrame { disposable ->
    withForcedRespectIsShowingClientProperty {
      val projects = SettingsFrameProjects.create(owner)!!
      val group = createGroup(projects, disposable)
      val page = projectPage(group)
      val editor = createEditor(group, page, disposable)
      waitFor("the project-level page") { editor.selectedConfigurable === page }

      selectRequester(listOf(group), guest)

      val tabs = UIUtil.findComponentOfType(editor.content, SingleHeightTabs::class.java)!!
      waitFor("the tab of the frame guest") { tabs.selectedInfo?.`object` === guest }
      waitFor("the page of the frame guest") { ConfigurableWrapper.cast(FrameProjectsTestProjectPage::class.java, page) === pagesByProject.get(guest) }
    }
  }

  @Test
  fun `a Settings window shows the active project when a frame owner without settings of its own asks`(): Unit = inFrame { disposable ->
    suppressSettingsOfOwner(disposable)
    val windowManager = WindowManagerEx.getInstanceEx()
    windowManager.addFrameGuest(owner, third)
    // the frame owner stores the tab of `third` as the last selection
    SettingsFrameProjects.create(owner)!!.select(third)
    windowManager.setActiveProject(guest)
    val projects = SettingsFrameProjects.create(owner)!!
    val group = createGroup(projects, disposable)
    assertThat(projects.projects).containsExactly(guest, third)
    assertThat(projects.selected).isSameAs(third)

    selectRequester(listOf(group), owner)

    assertThat(projects.selected).isSameAs(guest)
  }

  @Test
  fun `a frame owner in the selector keeps its own tab`(): Unit = inFrame { disposable ->
    WindowManagerEx.getInstanceEx().setActiveProject(guest)
    assertThat(IdeFrameGuests.activeProjectOf(owner)).describedAs("The frame guest is the active project of the frame").isSameAs(guest)
    val projects = SettingsFrameProjects.create(owner)!!
    val group = createGroup(projects, disposable)
    projects.select(guest)

    selectRequester(listOf(group), owner)

    assertThat(projects.selected).isSameAs(owner)
  }

  @Test
  fun `a frame guest that opens while the Settings window is open gets a tab and a page in each page of its id`(): Unit = inFrame { disposable ->
    withForcedRespectIsShowingClientProperty {
      val projects = SettingsFrameProjects.create(owner)!!
      val group = createGroup(projects, disposable)
      val page = projectPage(group)
      val editor = createEditor(group, page, disposable)
      waitFor("the project-level page") { editor.selectedConfigurable === page }
      val tabs = UIUtil.findComponentOfType(editor.content, SingleHeightTabs::class.java)!!
      pageOf(owner).modified = true

      WindowManagerEx.getInstanceEx().addFrameGuest(owner, third)
      SettingsFrameGuestJoins.guestOpened(third)

      waitFor("the tab of the frame guest that joined") { tabs.tabs.map { it.`object` } == listOf(owner, guest, third) }
      assertThat(findPages(group, PROJECT_PAGE_ID)).describedAs("The tree keeps its page").containsExactly(page)
      tabs.select(tabs.tabs[2], false)
      waitFor("the page of the frame guest that joined") {
        ConfigurableWrapper.cast(FrameProjectsTestProjectPage::class.java, page)?.let { it === pagesByProject.get(third) } == true
      }
      assertThat(page.isModified).describedAs("The change of the frame owner waits for Apply").isTrue()
    }
  }

  @Test
  fun `an open Settings window lists its tabs in the new order of the frame`(): Unit = inFrame { disposable ->
    // as a workspace whose user moves a project: the order of the frame changes, and no project joins or leaves
    var order = listOf(owner, guest)
    ExtensionTestUtil.maskExtensions(
      ProjectFrameProjectOrderProvider.EP_NAME,
      listOf(object : ProjectFrameProjectOrderProvider {
        override fun getProjectOrder(frameOwner: Project): List<Project>? = if (frameOwner === owner) order else null
      }),
      disposable,
    )
    withForcedRespectIsShowingClientProperty {
      val projects = SettingsFrameProjects.create(owner)!!
      val group = createGroup(projects, disposable)
      val page = projectPage(group)
      val editor = createEditor(group, page, disposable)
      waitFor("the project-level page") { editor.selectedConfigurable === page }
      val tabs = UIUtil.findComponentOfType(editor.content, SingleHeightTabs::class.java)!!
      waitFor("the tabs of the frame") { tabs.tabs.map { it.`object` } == listOf(owner, guest) }

      order = listOf(guest, owner)
      owner.messageBus.syncPublisher(ProjectFrameProjectOrderListener.TOPIC).projectOrderChanged()

      assertThat(projects.projects).containsExactly(guest, owner)
      waitFor("the tabs in the new order") { tabs.tabs.map { it.`object` } == listOf(guest, owner) }
      assertThat(projects.selected).describedAs("The selection stays").isSameAs(owner)
      assertThat(tabs.selectedInfo?.`object`).isSameAs(owner)
    }
  }

  @Test
  fun `a frame guest that joins a window with no project shows the selector above the open page`(): Unit = inFrame(withAppChildPage = true) { disposable ->
    suppressSettingsOfOwner(disposable)
    WindowManagerEx.getInstanceEx().removeFrameGuest(guest)
    withForcedRespectIsShowingClientProperty {
      val projects = SettingsFrameProjects.create(owner)!!
      val group = createGroup(projects, disposable)
      val page = projectPage(group)
      val editor = createEditor(group, page, disposable)
      waitFor("the project-level page") { editor.selectedConfigurable === page }
      val tabs = UIUtil.findComponentOfType(editor.content, SingleHeightTabs::class.java)!!
      assertThat(isVisibleIn(editor.content, tabs)).isFalse()

      WindowManagerEx.getInstanceEx().addFrameGuest(owner, guest)
      SettingsFrameGuestJoins.guestOpened(guest)

      waitFor("the tab of the frame guest that joined") { tabs.tabs.map { it.`object` } == listOf(guest) }
      waitFor("the selector above the project-level page") { isVisibleIn(editor.content, tabs) }
      waitFor("the page of the frame guest") { ConfigurableWrapper.cast(FrameProjectsTestProjectPage::class.java, page) === pagesByProject.get(guest) }
    }
  }

  @Test
  fun `a frame guest that joins a window with no project shows the selector above a page selected after the join`(): Unit = inFrame { disposable ->
    suppressSettingsOfOwner(disposable)
    WindowManagerEx.getInstanceEx().removeFrameGuest(guest)
    withForcedRespectIsShowingClientProperty {
      val projects = SettingsFrameProjects.create(owner)!!
      val group = createGroup(projects, disposable)
      val appPage = findPages(group, APP_PAGE_ID).single()
      val editor = createEditor(group, appPage, disposable)
      waitFor("the application-level page") { editor.selectedConfigurable === appPage }
      val tabs = UIUtil.findComponentOfType(editor.content, SingleHeightTabs::class.java)!!

      WindowManagerEx.getInstanceEx().addFrameGuest(owner, guest)
      SettingsFrameGuestJoins.guestOpened(guest)
      waitFor("the page of the frame guest in the tree") { findPages(group, PROJECT_PAGE_ID).isNotEmpty() }
      val page = projectPage(group)

      editor.treeView.select(page)
      waitFor("the project-level page") { editor.selectedConfigurable === page }
      waitFor("the selector above the project-level page") { isVisibleIn(editor.content, tabs) }
      assertThat(tabs.tabs.map { it.`object` }).containsExactly(guest)
    }
  }

  @Test
  fun `a frame guest that finished its open while the tree was built gets a tab in the new window`(): Unit = inFrame { disposable ->
    withForcedRespectIsShowingClientProperty {
      val projects = SettingsFrameProjects.create(owner)!!
      val group = createGroup(projects, disposable)
      val page = projectPage(group)
      // the guest reports its open before the editor follows the frame, so no follower gets the report
      WindowManagerEx.getInstanceEx().addFrameGuest(owner, third)
      SettingsFrameGuestJoins.guestOpened(third)

      val editor = createEditor(group, page, disposable)

      val tabs = UIUtil.findComponentOfType(editor.content, SingleHeightTabs::class.java)!!
      waitFor("the tab of the frame guest that opened before the editor") { tabs.tabs.map { it.`object` } == listOf(owner, guest, third) }
      assertThat(page.projectsWithPage).containsExactly(owner, guest, third)
    }
  }

  @Test
  fun `a project that left the frame while the tree was built has no tab in the new window`(): Unit = inFrame { disposable ->
    withForcedRespectIsShowingClientProperty {
      val projects = SettingsFrameProjects.create(owner)!!
      val group = createGroup(projects, disposable)
      val page = projectPage(group)
      // the editor does not listen yet, so it gets no close event of the guest
      WindowManagerEx.getInstanceEx().removeFrameGuest(guest)

      createEditor(group, page, disposable)

      assertThat(projects.projects).containsExactly(owner)
      assertThat(page.projectsWithPage).containsExactly(owner)
    }
  }

  @Test
  fun `a frame guest that joins with a page that the tree does not have adds a node`(): Unit = inFrame(projectsWithPage = { listOf(third) }) { disposable ->
    val projects = SettingsFrameProjects.create(owner)!!
    val group = createGroup(projects, disposable)
    assertThat(findPages(group, PROJECT_PAGE_ID)).isEmpty()
    WindowManagerEx.getInstanceEx().addFrameGuest(owner, third)
    var hasNewNodes = false

    SettingsFrameGuestJoins.join(group, third) { hasNewNodes = it }

    assertThat(hasNewNodes).isTrue()
    assertThat(projects.projects).containsExactly(owner, guest, third)
    assertThat(findPages(group, PROJECT_PAGE_ID)).singleElement().isInstanceOf(FrameProjectConfigurable::class.java)
    assertThat(findPages(group, APP_PAGE_ID)).describedAs("The application-level page stays one page").hasSize(1)
  }

  @Test
  fun `a frame guest that joins adds its child pages to a page that has no child page`(): Unit = inFrame { disposable ->
    maskProjectPage(third, hasPage = true, fireEvents = false, withChildPage = true)
    val group = createGroup(SettingsFrameProjects.create(owner)!!, disposable)
    val page = projectPage(group)
    assertThat(findPages(group, PROJECT_CHILD_PAGE_ID)).isEmpty()
    WindowManagerEx.getInstanceEx().addFrameGuest(owner, third)
    var hasNewNodes = false

    SettingsFrameGuestJoins.join(group, third) { hasNewNodes = it }

    assertThat(hasNewNodes).isTrue()
    assertThat(projectPage(group)).describedAs("The tree keeps its page").isSameAs(page)
    val childPage = findPages(group, PROJECT_CHILD_PAGE_ID).single() as FrameProjectConfigurable
    assertThat(childPage.projectsWithPage).containsExactly(third)
  }

  @Test
  fun `the page of a frame guest that joins builds its child pages off the EDT`(): Unit = inFrame(
    projectsWithPage = { listOf(third) },
    withDynamicProjectPage = true,
  ) { disposable ->
    val group = createGroup(SettingsFrameProjects.create(owner)!!, disposable)
    WindowManagerEx.getInstanceEx().addFrameGuest(owner, third)

    SettingsFrameGuestJoins.join(group, third) {}

    assertThat(projectPage(group).projectsWithPage).containsExactly(third)
    assertThat(pageOf(third).isCreatedOnEdt).describedAs("The merge on the EDT creates no page").isFalse()
  }

  @Test
  fun `the last frame guest that closes takes its pages out of the tree and leaves the frame owner selected`(): Unit = inFrame { disposable ->
    suppressSettingsOfOwner(disposable)
    withForcedRespectIsShowingClientProperty {
      val projects = SettingsFrameProjects.create(owner)!!
      val group = createGroup(projects, disposable)
      val page = projectPage(group)
      val editor = createEditor(group, page, disposable)
      val tabs = UIUtil.findComponentOfType(editor.content, SingleHeightTabs::class.java)!!
      waitFor("the selector above the project-level page") { isVisibleIn(editor.content, tabs) }

      editor.forgetFrameProject(guest)

      assertThat(projects.projects).isEmpty()
      assertThat(projects.selected).describedAs("No closed project stays selected").isSameAs(owner)
      assertThat(findPages(group, PROJECT_PAGE_ID)).describedAs("No project has the page").isEmpty()
      assertThat(findPages(group, APP_PAGE_ID)).hasSize(1)
      waitFor("the application-level page in place of the page that left the tree") {
        editor.selectedConfigurable?.let { ConfigurableVisitor.getId(it) } == APP_PAGE_ID
      }
      waitFor("no selector without a project") { !isVisibleIn(editor.content, tabs) }
      assertThat(ConfigurableWrapper.cast(FrameProjectsTestProjectPage::class.java, page)).isNull()
    }
  }

  @Test
  fun `the editor shows the selector only above a project-level page`(): Unit = inFrame { disposable ->
    // the tree selects a page only while it shows, and a headless test has no window
    withForcedRespectIsShowingClientProperty {
      val projects = SettingsFrameProjects.create(owner)!!
      val group = createGroup(projects, disposable)
      val appPage = findPages(group, APP_PAGE_ID).single()
      val projectPage = findPages(group, PROJECT_PAGE_ID).single()
      val editor = createEditor(group, appPage, disposable)
      val tabs = UIUtil.findComponentOfType(editor.content, SingleHeightTabs::class.java)!!

      waitFor("the application-level page") { editor.selectedConfigurable === appPage }
      assertThat(isVisibleIn(editor.content, tabs)).isFalse()

      editor.treeView.select(projectPage)
      waitFor("the selector above the project-level page") { isVisibleIn(editor.content, tabs) }
      assertThat(tabs.tabs.map { it.`object` }).containsExactly(owner, guest)
      // a fixture project has a long name, so the tab shows its start with an ellipsis and the tooltip shows all of it
      assertThat(tabs.tabs[0].text).endsWith(StringUtil.ELLIPSIS)
      assertThat(owner.name).startsWith(tabs.tabs[0].text.removeSuffix(StringUtil.ELLIPSIS))
      assertThat(tabs.tabs[0].tooltipHtmlText.toString()).contains(owner.name)
      assertThat(ConfigurableWrapper.cast(FrameProjectsTestProjectPage::class.java, projectPage)).isSameAs(pageOf(owner))

      tabs.select(tabs.tabs[1], false)
      waitFor("the selection of the tab") { projects.selected === guest }
      assertThat(ConfigurableWrapper.cast(FrameProjectsTestProjectPage::class.java, projectPage)).isSameAs(pageOf(guest))
      assertThat(pageOf(guest).resets).describedAs("The editor shows the page of the selected project").isEqualTo(1)

      editor.treeView.select(appPage)
      waitFor("no selector above the application-level page") { !isVisibleIn(editor.content, tabs) }
    }
  }

  /**
   * Runs [block] on the EDT with `guest` as a frame guest of `owner`. Each project of [projectsWithPage] has the project-level
   * test page. With [withAppChildPage], an application-level page is a child of that page. With [withDynamicProjectPage],
   * the project-level test page builds its child pages itself. The context is `Dispatchers.EDT`, because a settings page is
   * created under the write-intent lock.
   */
  private fun inFrame(
    projectsWithPage: () -> List<Project> = { listOf(owner, guest, third) },
    withAppChildPage: Boolean = false,
    withDynamicProjectPage: Boolean = false,
    block: suspend (Disposable) -> Unit,
  ) {
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val disposable = Disposer.newDisposable()
      val windowManager = WindowManagerEx.getInstanceEx()
      windowManager.addFrameGuest(owner, guest)
      try {
        isProjectPageDynamic = withDynamicProjectPage
        maskPages(projectsWithPage(), withAppChildPage, disposable)
        block(disposable)
      }
      finally {
        Disposer.dispose(disposable)
        windowManager.removeFrameGuest(guest)
        windowManager.removeFrameGuest(third)
        pagesByProject.clear()
        sharedValue = null
        pageHeights.clear()
        projectMasks.clear()
        pageMasks.clear()
        PropertiesComponent.getInstance(owner).unsetValue("settings.editor.selected.project")
      }
    }
  }

  /**
   * Runs [block] while an editor shows the project-level page with the page of `guest`. The page of `owner` exists too, because
   * the editor showed it first.
   */
  private fun withGuestPage(block: suspend (SettingsEditor, FrameProjectConfigurable) -> Unit) = inFrame { disposable ->
    withForcedRespectIsShowingClientProperty {
      val projects = SettingsFrameProjects.create(owner)!!
      val group = createGroup(projects, disposable)
      val page = projectPage(group)
      val editor = createEditor(group, page, disposable)
      showGuestPage(editor, projects, page)
      block(editor, page)
    }
  }

  private suspend fun showGuestPage(editor: SettingsEditor, projects: SettingsFrameProjects, page: FrameProjectConfigurable) {
    waitFor("the project-level page") { editor.selectedConfigurable === page && pagesByProject.containsKey(owner) }
    projects.select(guest)
    waitFor("the page of the frame guest") { ConfigurableWrapper.cast(FrameProjectsTestProjectPage::class.java, page) === pagesByProject.get(guest) }
  }

  /** An editor over [group] that shows [selected]. The caller runs it under `withForcedRespectIsShowingClientProperty`. */
  private fun createEditor(group: FrameProjectsConfigurableGroup, selected: Configurable, disposable: Disposable): SettingsEditor {
    val editor = SettingsEditor(
      disposable, owner, listOf(group), selected, null, true,
      ISettingsTreeViewFactory { f, g -> SettingsTreeView(f, g) },
      spotlightPainterFactory,
      null,
      false,
    )
    markAsShowing(editor)
    return editor
  }

  /** Creates the component of [page] and gives it the size and the layout of a window that is lower than the page. */
  private fun showInWindow(page: FrameProjectConfigurable): JComponent {
    val component = ConfigurableCardPanel.createConfigurableComponent(page)!!
    component.setSize(300, 200)
    component.validate()
    return component
  }

  /** Scrolls the scroll pane of the page in [component] to [pagePosition], and the scroll pane in that page to [innerPosition]. */
  private fun scroll(component: Component, pagePosition: Point, innerPosition: Point) {
    val (pagePane, innerPane) = scrollPanesOf(component)
    pagePane.viewport.viewPosition = pagePosition
    innerPane.viewport.viewPosition = innerPosition
    assertThat(scrollPositionsOf(component)).describedAs("The scroll panes have a layout").containsExactly(pagePosition, innerPosition)
  }

  /** Puts [editor] into a parent that gives [project] as the project of the data context, as the Settings window does. */
  private fun inWindowOf(project: Project, editor: SettingsEditor) {
    val window = object : JPanel(BorderLayout()), UiDataProvider {
      override fun uiDataSnapshot(sink: DataSink) {
        sink[CommonDataKeys.PROJECT] = project
      }
    }
    window.add(editor, BorderLayout.CENTER)
  }

  private suspend fun projectOfDataContext(component: Component): Project? {
    val context = Utils.createAsyncDataContext(component)
    return readAction { context.getData(CommonDataKeys.PROJECT) }
  }

  private fun projectPage(group: FrameProjectsConfigurableGroup): FrameProjectConfigurable {
    return findPages(group, PROJECT_PAGE_ID).single() as FrameProjectConfigurable
  }

  private fun createGroup(projects: SettingsFrameProjects, disposable: Disposable): FrameProjectsConfigurableGroup {
    return FrameProjectsConfigurableGroup.create(projects).also { Disposer.register(disposable, it) }
  }

  private fun findPages(group: FrameProjectsConfigurableGroup, id: String): List<Configurable> {
    return ConfigurableVisitor.findAll({ ConfigurableVisitor.getId(it) == id }, listOf(group))
  }

  /** The pages that the search field finds for the path of [page], as Copy Settings Path gives it. */
  private fun findByPath(group: FrameProjectsConfigurableGroup, page: Configurable): Collection<Configurable> {
    val names = checkNotNull(namesTo(group.configurables.asList(), page)) { "The tree has no ${page.displayName}" }
    val path = (listOf("Settings") + names).joinToString(SearchableOptionsRegistrar.SETTINGS_GROUP_SEPARATOR)
    return SearchableOptionsRegistrar.getInstance().getConfigurables(listOf(group), DocumentEvent.EventType.CHANGE, null, path, owner).nameFullHits
  }

  private fun namesTo(nodes: List<Configurable>, page: Configurable): List<String>? {
    for (node in nodes) {
      if (node === page) {
        return listOf(node.displayName)
      }
      val children = (node as? Configurable.Composite)?.configurables ?: continue
      namesTo(children.asList(), page)?.let { return listOf(node.displayName) + it }
    }
    return null
  }

  private fun maskPages(projectsWithPage: List<Project>, withAppChildPage: Boolean, disposable: Disposable) {
    val appPage = ConfigurableEP<Configurable>(testPluginDescriptor).apply {
      id = APP_PAGE_ID
      displayName = "Application Page"
      instanceClass = FrameProjectsTestAppPage::class.java.name
    }
    val appChildPage = ConfigurableEP<Configurable>(testPluginDescriptor).apply {
      id = APP_CHILD_PAGE_ID
      parentId = PROJECT_PAGE_ID
      displayName = "Application Child Page"
      instanceClass = FrameProjectsTestAppPage::class.java.name
    }
    ExtensionTestUtil.maskExtensions(Configurable.APPLICATION_CONFIGURABLE, listOfNotNull(appPage, appChildPage.takeIf { withAppChildPage }), disposable)
    for (project in listOf(owner, guest, third)) {
      // the parent of the masks of the project: it is older than each group of the test, so it ends after the group
      projectMasks.put(project, Disposer.newDisposable(disposable))
      maskProjectPage(project, hasPage = project in projectsWithPage, fireEvents = false)
    }
  }

  /**
   * Gives [project] the project-level test page, or no project-level page. With [fireEvents], the listeners of the
   * extension point of [project] get the change, as when a plugin loads. With [withChildPage], a project-level page is
   * a child of the test page.
   */
  private fun maskProjectPage(project: Project, hasPage: Boolean, fireEvents: Boolean, withChildPage: Boolean = false) {
    val parent = projectMasks.getValue(project)
    // an extension point takes one mask at a time
    pageMasks.remove(project)?.let { Disposer.dispose(it) }
    val mask = Disposer.newDisposable(parent).also { pageMasks.put(project, it) }
    val projectPage = ConfigurableEP<Configurable>(project).apply {
      pluginDescriptor = testPluginDescriptor
      id = PROJECT_PAGE_ID
      displayName = "Project Page"
      instanceClass = (if (isProjectPageDynamic) FrameProjectsTestDynamicProjectPage::class else FrameProjectsTestProjectPage::class).java.name
      dynamic = isProjectPageDynamic
    }
    val childPage = ConfigurableEP<Configurable>(project).apply {
      pluginDescriptor = testPluginDescriptor
      id = PROJECT_CHILD_PAGE_ID
      parentId = PROJECT_PAGE_ID
      displayName = "Project Child Page"
      instanceClass = FrameProjectsTestAppPage::class.java.name
    }
    val point = Configurable.PROJECT_CONFIGURABLE.getPoint(project) as ExtensionPointImpl<ConfigurableEP<Configurable>>
    point.maskAll(if (hasPage) listOfNotNull(projectPage, childPage.takeIf { withChildPage }) else emptyList(), mask, fireEvents)
  }

  private fun publishTechnologyChange(project: Project) {
    ApplicationManager.getApplication().messageBus.syncPublisher(TechnologyFilter.TOPIC).applicabilityChanged(project)
  }

  /** Makes `owner` a frame owner without project-level settings of its own, as the host of a JetBrains Light workspace. */
  private fun suppressSettingsOfOwner(disposable: Disposable) {
    ExtensionTestUtil.maskExtensions(
      ProjectFrameCapabilitiesService.EP_NAME,
      listOf(object : ProjectFrameCapabilitiesProvider {
        override fun getCapabilities(project: Project): Set<ProjectFrameCapability> {
          return if (project === owner) setOf(ProjectFrameCapability.SUPPRESS_OWN_PROJECT_SETTINGS) else emptySet()
        }

        override fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy? = null
      }),
      disposable,
    )
  }

  private val spotlightPainterFactory = object : SpotlightPainterFactory {
    override fun createSpotlightPainter(
      project: Project, target: JComponent, parent: Disposable, updater: (SpotlightPainter) -> Unit,
    ): SpotlightPainter = SpotlightPainter(target, updater)
  }
}

private class FrameProjectsTestAppPage : Configurable {
  override fun getDisplayName(): String = "Application Page"

  override fun createComponent(): JComponent = JPanel()

  override fun isModified(): Boolean = false

  override fun apply() = Unit
}

/** The project-level test page. The test finds the page of a project with [pageOf]. */
private open class FrameProjectsTestProjectPage(private val project: Project) : Configurable {
  /** `true` when the EDT created the page. */
  val isCreatedOnEdt: Boolean = ApplicationManager.getApplication().isDispatchThread
  var modified = false

  /** The value in the UI of the page. It counts only while [sharedValue] is not `null`. */
  var value = 0
  var applies = 0
  var resets = 0
  var cancels = 0

  /** The resets that ran while the page of several projects created its component, so inside the read action of the creation. */
  var resetsInsideCreate = 0

  init {
    pagesByProject.put(project, this)
  }

  override fun getDisplayName(): String = "Project Page"

  /** A page with a height in [pageHeights] holds a scroll pane with a view of that height. */
  override fun createComponent(): JComponent {
    val height = pageHeights.get(project) ?: return JPanel()
    val innerView = JPanel().apply { preferredSize = Dimension(INNER_PANE_SIZE, height) }
    val innerPane = JScrollPane(innerView).apply { preferredSize = Dimension(INNER_PANE_SIZE, INNER_PANE_SIZE) }
    return JPanel(BorderLayout()).apply {
      preferredSize = Dimension(INNER_PANE_SIZE, height)
      add(innerPane, BorderLayout.NORTH)
    }
  }

  override fun isModified(): Boolean = sharedValue?.let { value != it } ?: modified

  override fun apply() {
    applies++
    modified = false
    if (sharedValue != null) {
      sharedValue = value
    }
  }

  override fun reset() {
    resets++
    sharedValue?.let { value = it }
    if (Thread.currentThread().stackTrace.any { it.className == FrameProjectConfigurable::class.java.name && it.methodName == "createComponent" }) {
      resetsInsideCreate++
    }
  }

  override fun cancel() {
    cancels++
    modified = false
  }
}

/**
 * The project-level test page that builds its child pages itself. It depends on [TEST_PAGE_DEPENDENCY] while that point is
 * registered.
 */
private class FrameProjectsTestDynamicProjectPage(project: Project) : FrameProjectsTestProjectPage(project), Configurable.Composite,
                                                                     Configurable.WithEpDependencies {
  override fun getConfigurables(): Array<Configurable> = emptyArray()

  override fun getDependencies(): Collection<BaseExtensionPointName<*>> {
    val isRegistered = ApplicationManager.getApplication().extensionArea.hasExtensionPoint(TEST_PAGE_DEPENDENCY)
    return if (isRegistered) listOf(TEST_PAGE_DEPENDENCY) else emptyList()
  }
}

/** The last project-level test page that each project created. */
private val pagesByProject = HashMap<Project, FrameProjectsTestProjectPage>()

private fun pageOf(project: Project): FrameProjectsTestProjectPage = pagesByProject.getValue(project)

/**
 * The application-level value that the project-level test pages of all the projects edit, as System Settings does.
 * It is `null` when each page keeps its own change in [FrameProjectsTestProjectPage.modified].
 */
private var sharedValue: Int? = null

/**
 * The height of the project-level test page of a project. Such a page is higher than the window, and it holds a scroll pane.
 * A project without a height has an empty page.
 */
private val pageHeights = HashMap<Project, Int>()

/** The width and the height of the scroll pane in a project-level test page with a height. */
private const val INNER_PANE_SIZE = 100

/** The scroll position of each scroll pane of [component], the scroll pane of the page first. */
private fun scrollPositionsOf(component: Component): List<Point> = scrollPanesOf(component).map { it.viewport.viewPosition }

private fun scrollPanesOf(component: Component): List<JScrollPane> {
  return UIUtil.uiTraverser(component).filter(JScrollPane::class.java).toList()
}

/** `true` when [component] and each of its parents up to [root] are visible. */
private fun isVisibleIn(root: Component, component: Component): Boolean {
  return generateSequence(component) { if (it === root) null else it.parent }.all { it.isVisible }
}

/** Puts [component] into a container that counts as showing, as a window would. */
private fun markAsShowing(component: JComponent) {
  val container = JPanel()
  ComponentUtil.forceMarkAsShowing(container, true)
  withShowingChanged { container.add(component) }
}

private suspend fun waitFor(what: String, timeout: Duration = 5.seconds, condition: () -> Boolean) {
  withTimeoutOrNull(timeout) {
    while (!condition()) {
      delay(10.milliseconds)
    }
  }
  assertThat(condition()).describedAs(what).isTrue()
}
