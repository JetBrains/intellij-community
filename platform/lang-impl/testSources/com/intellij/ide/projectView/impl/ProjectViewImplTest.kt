// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.projectView.impl

import com.intellij.icons.AllIcons
import com.intellij.ide.DataManager
import com.intellij.ide.SelectInContext
import com.intellij.ide.SelectInTarget
import com.intellij.ide.dnd.aware.DnDAwareTree
import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.ide.projectView.NodeSortKey
import com.intellij.ide.projectView.ProjectView
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.extensions.impl.ExtensionPointImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.impl.getOrCreateFrameContentPaintedDeferred
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesProvider
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.ProjectFrameUiPolicy
import com.intellij.projectView.TestProjectTreeStructure
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.ProjectViewTestUtil
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.tree.DefaultTreeModel

@TestApplication
class ProjectViewImplTest {
  private val project by projectFixture()
  private val otherProject by projectFixture()

  @TestDisposable
  private lateinit var disposable: Disposable

  @Test
  fun reAddedSinglePaneWithSameIdCreatesNewComponentAndTree() {
    runInEdtAndWait {
      ProjectViewTestUtil.setupImpl(project, false)
      val projectView = ProjectView.getInstance(project) as ProjectViewImpl

      val firstPane = RecordingProjectViewPane(project, PANE_ID, "First pane")
      projectView.addProjectPane(firstPane)

      assertThat(firstPane.createComponentCalls).isEqualTo(1)
      assertThat(firstPane.createTreeCalls).isEqualTo(1)

      projectView.removeProjectPane(firstPane)

      val secondPane = RecordingProjectViewPane(project, PANE_ID, "Second pane")
      projectView.addProjectPane(secondPane)

      assertThat(secondPane.createComponentCalls).isEqualTo(1)
      assertThat(secondPane.createTreeCalls).isEqualTo(1)
    }
  }

  @Test
  fun welcomeProjectAddsDefaultPaneFirstAndOtherPanesOnceFrameContentPainted() {
    maskWelcomeProjectPanes()

    runInEdtAndWait {
      ProjectViewTestUtil.setupImpl(project, true)
      val projectView = ProjectView.getInstance(project) as ProjectViewImpl

      assertThat(projectView.paneIds).containsExactly(DEFAULT_PANE_ID)

      project.getOrCreateFrameContentPaintedDeferred().complete(Unit)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

      assertThat(projectView.paneIds).containsExactlyInAnyOrder(DEFAULT_PANE_ID, OTHER_PANE_ID)
    }
  }

  @Test
  fun welcomeProjectAddsOtherPanesWhenSelectInTargetsAreAskedForBeforeFrameContentPainted() {
    maskWelcomeProjectPanes()

    runInEdtAndWait {
      ProjectViewTestUtil.setupImpl(project, true)
      val projectView = ProjectView.getInstance(project) as ProjectViewImpl

      assertThat(projectView.paneIds).containsExactly(DEFAULT_PANE_ID)

      assertThat(projectView.selectInTargets.map { it.minorViewId }).containsExactlyInAnyOrder(DEFAULT_PANE_ID, OTHER_PANE_ID)
      assertThat(projectView.paneIds).containsExactlyInAnyOrder(DEFAULT_PANE_ID, OTHER_PANE_ID)
    }
  }

  @Test
  fun viewActionsChangeTheViewOfTheirEventWhenAPaneNamesAnotherProject() {
    // The data manager of a test gives no data of a component by default.
    HeadlessDataManager.fallbackToProductionDataManager(disposable)
    runInEdtAndWait {
      ProjectViewTestUtil.setupImpl(project, false)
      val projectView = ProjectView.getInstance(project) as ProjectViewImpl
      val viewContext = DataManager.getInstance().getDataContext(projectView.component)
      assertThat(viewContext.getData(ProjectViewImpl.VIEW_PROJECT)).isSameAs(project)
      // A pane can name the project of its selected nodes as the project of the event.
      val context = CustomizedDataContext.withSnapshot(viewContext) { sink -> sink[CommonDataKeys.PROJECT] = otherProject }

      val sortByType = ProjectViewImpl.Action.SortByType()
      val autoscrollToSource = ProjectViewImpl.Action.AutoscrollToSource()
      val wasSelected = autoscrollToSource.isSelected(eventOf(autoscrollToSource, context))
      val defaultSortKey = ProjectViewState.getDefaultInstance().sortKey
      val sharedSortKey = ProjectViewSharedSettings.instance.sortKey
      val defaultAutoscrollToSource = ProjectViewState.getDefaultInstance().autoscrollToSource
      val sharedAutoscrollToSource = ProjectViewSharedSettings.instance.autoscrollToSource
      try {
        sortByType.setSelected(eventOf(sortByType, context), true)
        autoscrollToSource.setSelected(eventOf(autoscrollToSource, context), !wasSelected)

        assertThat(ProjectViewState.getInstance(project).sortKey).isEqualTo(NodeSortKey.BY_TYPE)
        assertThat(ProjectViewState.getInstance(otherProject).sortKey).isEqualTo(NodeSortKey.BY_NAME)
        assertThat(ProjectViewState.getInstance(project).autoscrollToSource).isEqualTo(!wasSelected)
        assertThat(ProjectViewState.getInstance(otherProject).autoscrollToSource).isEqualTo(wasSelected)
      }
      finally {
        // The options also write the default state and the settings that all projects share.
        autoscrollToSource.setSelected(eventOf(autoscrollToSource, context), wasSelected)
        ProjectViewState.getDefaultInstance().sortKey = defaultSortKey
        ProjectViewSharedSettings.instance.sortKey = sharedSortKey
        ProjectViewState.getDefaultInstance().autoscrollToSource = defaultAutoscrollToSource
        ProjectViewSharedSettings.instance.autoscrollToSource = sharedAutoscrollToSource
      }
    }
  }

  private fun eventOf(action: AnAction, context: DataContext): AnActionEvent =
    AnActionEvent.createEvent(action, context, null, ActionPlaces.TOOLWINDOW_TITLE, ActionUiKind.TOOLBAR, null)

  private fun maskWelcomeProjectPanes() {
    ExtensionTestUtil.maskExtensions(ProjectFrameCapabilitiesService.EP_NAME, listOf(WelcomeCapabilitiesProvider()), disposable,
                                     fireEvents = false)
    val otherPane = RecordingProjectViewPane(project, OTHER_PANE_ID, "Other pane", paneWeight = 1)
    val defaultPane = RecordingProjectViewPane(project, DEFAULT_PANE_ID, "Default pane", paneWeight = 2, isDefault = true)
    @Suppress("UNCHECKED_CAST")
    (AbstractProjectViewPane.EP.getPoint(project) as ExtensionPointImpl<AbstractProjectViewPane>)
      .maskAll(listOf(otherPane, defaultPane), disposable, false)
  }

  private class WelcomeCapabilitiesProvider : ProjectFrameCapabilitiesProvider {
    override fun getCapabilities(project: Project): Set<ProjectFrameCapability> = setOf(ProjectFrameCapability.WELCOME_EXPERIENCE)

    override fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy? = null
  }

  private class RecordingProjectViewPane(
    project: Project,
    private val paneId: String,
    private val paneTitle: String,
    private val paneWeight: Int = 0,
    private val isDefault: Boolean = false,
  ) : AbstractProjectViewPaneWithAsyncSupport(project) {
    var createComponentCalls = 0
      private set
    var createTreeCalls = 0
      private set

    override fun createComponent(): JComponent {
      createComponentCalls++
      return super.createComponent()
    }

    override fun createStructure() = TestProjectTreeStructure(myProject, this)

    override fun createTree(treeModel: DefaultTreeModel): DnDAwareTree {
      createTreeCalls++
      return ProjectViewTree(treeModel)
    }

    override fun getTitle(): String = paneTitle

    override fun getIcon(): Icon = AllIcons.General.ProjectTab

    override fun getId(): String = paneId

    override fun getWeight(): Int = paneWeight

    override fun isDefaultPane(project: Project): Boolean = isDefault

    override fun createSelectInTarget(): SelectInTarget {
      return object : SelectInTarget {
        override fun toString(): String = paneTitle

        override fun canSelect(context: SelectInContext): Boolean = false

        override fun selectIn(context: SelectInContext, requestFocus: Boolean) {
        }

        override fun getMinorViewId(): String = paneId
      }
    }
  }

  companion object {
    private const val PANE_ID = "testPane"
    private const val DEFAULT_PANE_ID = "testDefaultPane"
    private const val OTHER_PANE_ID = "testOtherPane"
  }
}
