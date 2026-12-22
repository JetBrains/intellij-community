// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.impl

// @spec plugins/sh/spec/shared-run-configuration.spec.md

import com.intellij.execution.ExecutionBundle
import com.intellij.execution.ExecutionManager
import com.intellij.execution.Executor
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.impl.RunConfigurableNodeKind.CONFIGURATION
import com.intellij.execution.impl.RunConfigurableNodeKind.CONFIGURATION_TYPE
import com.intellij.execution.impl.RunConfigurableNodeKind.FOLDER
import com.intellij.execution.impl.RunConfigurableNodeKind.TEMPORARY_CONFIGURATION
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.ui.FrameRunConfigurations
import com.intellij.ide.DataManager
import com.intellij.ide.OpenProjectImplOptions
import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.OptionAction
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesProvider
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.ProjectFrameUiPolicy
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.replaceService
import com.intellij.ui.CommonActionsPanel
import com.intellij.ui.ComponentUtil
import com.intellij.ui.RowsDnDSupport.RefinedDropSupport.Position.ABOVE
import com.intellij.ui.RowsDnDSupport.RefinedDropSupport.Position.BELOW
import com.intellij.ui.RowsDnDSupport.RefinedDropSupport.Position.INTO
import com.intellij.ui.components.JBOptionButton
import com.intellij.util.ui.EmptyIcon
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.tree.TreeUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Path
import javax.swing.Action
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreePath
import kotlin.io.path.createDirectories

/**
 * The tree of the "Run/Debug Configurations" dialog for a frame with guests: one directory for each run project, and each
 * directory works with the run manager of its project. A frame with one run project has the tree of before.
 */
@TestApplication
internal class FrameRunConfigurableTest {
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
  fun `a frame with one run project has the type nodes below the root`(): Unit = timeoutRunBlocking {
    val alone = openOwner("alone")
    addConfiguration(alone, "alone-app")
    addConfiguration(alone, "alone-test")

    withConfigurable(alone) { configurable ->
      val (rootChildren, configurations) = edt {
        childrenOf(configurable.root).map { it.userObject } to configurationNames(configurable.root)
      }

      assertThat(rootChildren).containsExactly(FakeConfigurationFactory.INSTANCE.type)
      assertThat(configurations).containsExactly("alone-app", "alone-test")
    }
  }

  @Test
  fun `each run project has a directory with its configurations, in the order of the frame`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    val second = openGuest("second", owner)
    addConfiguration(owner, "owner-app")
    addConfiguration(first, "first-app")
    addConfiguration(first, "first-test")

    withConfigurable(first) { configurable ->
      val directories = edt {
        childrenOf(configurable.root).map { directory ->
          Triple(directory.userObject.toString(), childrenOf(directory).map { it.userObject }, configurationNames(directory))
        }
      }

      val fakeType = FakeConfigurationFactory.INSTANCE.type
      assertThat(directories).containsExactly(
        Triple("owner", listOf(fakeType), listOf("owner-app")),
        Triple("first", listOf(fakeType), listOf("first-app", "first-test")),
        Triple("second", emptyList(), emptyList()),
      )
    }
  }

  @Test
  fun `a rename of a configuration of a guest changes only the run manager of that guest`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerApp = addEditableConfiguration(owner, "owner-app")
    val guestApp = addEditableConfiguration(guest, "guest-app")

    withConfigurable(owner) { configurable ->
      val modifiedBefore = edt {
        select(configurable, configurationNode(configurable, "guest", "guest-app"))
        configurable.isModified
      }
      val modifiedAfterRename = edt {
        checkNotNull(configurable.selectedConfiguration).nameText = "guest-renamed"
        configurable.isModified
      }
      val modifiedAfterApply = edt {
        configurable.apply()
        configurable.isModified
      }

      assertThat(listOf(modifiedBefore, modifiedAfterRename, modifiedAfterApply)).containsExactly(false, true, false)
      assertThat(RunManager.getInstance(guest).allSettings).containsExactly(guestApp)
      assertThat(guestApp.name).isEqualTo("guest-renamed")
      assertThat(RunManager.getInstance(owner).allSettings).containsExactly(ownerApp)
      assertThat(ownerApp.name).isEqualTo("owner-app")
      assertThat(RunManager.getInstance(guest).selectedConfiguration).isSameAs(guestApp)
      assertThat(FrameRunConfigurations.currentConfigurationOf(owner)).isSameAs(guestApp)
    }
  }

  @Test
  fun `Apply keeps the name of a removed configuration when another takes it`(): Unit = timeoutRunBlocking {
    val project = openOwner("project")
    addEditableConfiguration(project, "Build")
    val kept = addEditableConfiguration(project, "Build new")

    withConfigurable(project) { configurable ->
      val modifiedAfterApply = edt {
        select(configurable, configurationNodes(configurable.root).single { configurationName(it) == "Build" })
        removeSelected(configurable)
        rename(configurable, "Build new", "Build")
        configurable.apply()
        configurable.isModified
      }

      assertThat(RunManager.getInstance(project).allSettings).containsExactly(kept)
      assertThat(kept.name).isEqualTo("Build")
      assertThat(modifiedAfterApply).isFalse()
    }
  }

  @Test
  fun `Apply keeps the name of a removed configuration when a new configuration takes it`(): Unit = timeoutRunBlocking {
    val project = openOwner("project")
    addEditableConfiguration(project, "Build")

    withConfigurable(project) { configurable ->
      val added = edt {
        select(configurable, configurationNodes(configurable.root).single())
        removeSelected(configurable)
        val editor = configurable.createNewConfiguration(EditableConfigurationType.factory)
        editor.nameText = "Build"
        configurable.apply()
        editor.settings
      }

      assertThat(RunManager.getInstance(project).allSettings).containsExactly(added)
      assertThat(added.name).isEqualTo("Build")
    }
  }

  @Test
  fun `Apply saves both configurations when they swap names`(): Unit = timeoutRunBlocking {
    val project = openOwner("project")
    val build = addEditableConfiguration(project, "Build")
    val deploy = addEditableConfiguration(project, "Deploy")

    withConfigurable(project) { configurable ->
      edt {
        val deployNode = configurationNodes(configurable.root).single { configurationName(it) == "Deploy" }
        rename(configurable, "Build", "Deploy")
        select(configurable, deployNode)
        checkNotNull(configurable.selectedConfiguration).nameText = "Build"
        configurable.apply()
      }

      assertThat(RunManager.getInstance(project).allSettings).containsExactlyInAnyOrder(build, deploy)
      assertThat(build.name).isEqualTo("Deploy")
      assertThat(deploy.name).isEqualTo("Build")
    }
  }

  @Test
  fun `Apply rejects a duplicate name and keeps both configurations`(): Unit = timeoutRunBlocking {
    val project = openOwner("project")
    val build = addEditableConfiguration(project, "Build")
    val deploy = addEditableConfiguration(project, "Deploy")

    withConfigurable(project) { configurable ->
      edt {
        rename(configurable, "Deploy", "Build")
        assertThrows<ConfigurationException> { configurable.apply() }
      }

      assertThat(RunManager.getInstance(project).allSettings).containsExactlyInAnyOrder(build, deploy)
      assertThat(build.name).isEqualTo("Build")
      assertThat(deploy.name).isEqualTo("Deploy")
    }
  }

  @Test
  fun `a new configuration goes to the run project of the selected node`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerApp = addEditableConfiguration(owner, "owner-app")

    withConfigurable(owner) { configurable ->
      val directoryOfNew = edt {
        select(configurable, directory(configurable, "guest"))
        configurable.createNewConfiguration(EditableConfigurationType.factory)
        val created = checkNotNull(configurable.tree.selectionPath)
        configurable.apply()
        created.getPathComponent(1).toString()
      }

      assertThat(directoryOfNew).isEqualTo("guest")
      assertThat(RunManager.getInstance(guest).allSettings.map { it.type }).containsExactly(EditableConfigurationType)
      assertThat(RunManager.getInstance(owner).allSettings).containsExactly(ownerApp)
    }
  }

  @Test
  fun `the directory of a run project that closes leaves the tree, and a new configuration goes to another run project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerApp = addEditableConfiguration(owner, "owner-app")
    addEditableConfiguration(guest, "guest-app")

    withConfigurable(owner) { configurable ->
      edt { select(configurable, configurationNode(configurable, "guest", "guest-app")) }
      PlatformTestUtil.forceCloseProjectWithoutSaving(guest)
      val (directories, selectedDirectory) = edt {
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        childrenOf(configurable.root).map { it.userObject.toString() } to configurable.tree.selectionPath?.getPathComponent(1).toString()
      }
      val directoryOfNew = edt {
        configurable.createNewConfiguration(EditableConfigurationType.factory)
        val created = checkNotNull(configurable.tree.selectionPath)
        configurable.apply()
        created.getPathComponent(1).toString()
      }

      assertThat(directories).containsExactly("owner")
      assertThat(selectedDirectory).isEqualTo("owner")
      assertThat(directoryOfNew).isEqualTo("owner")
      assertThat(RunManager.getInstance(owner).allSettings.map { it.name }).containsExactlyInAnyOrder(ownerApp.name, "Unnamed")
    }
  }

  @Test
  fun `a configuration does not move to another run project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    addEditableConfiguration(owner, "owner-app")
    addEditableConfiguration(owner, "owner-test")
    addEditableConfiguration(guest, "guest-app")

    withConfigurable(owner) { configurable ->
      edt {
        TreeUtil.expandAll(configurable.tree)
        val ownerApp = rowOf(configurable, configurationNode(configurable, "owner", "owner-app"))
        val ownerTest = rowOf(configurable, configurationNode(configurable, "owner", "owner-test"))
        val guestApp = rowOf(configurable, configurationNode(configurable, "guest", "guest-app"))
        val model = configurable.treeModel

        configurable.tree.setSelectionRow(ownerApp)
        assertThat(model.canDrop(ownerApp, ownerTest, BELOW)).describedAs("a move inside a run project").isTrue()

        configurable.tree.setSelectionRow(ownerTest)
        // the rows of the guest: its directory, its type node, its configuration
        for (guestRow in guestApp - 2..guestApp) {
          for (position in listOf(ABOVE, INTO, BELOW)) {
            assertThat(model.canDrop(ownerTest, guestRow, position)).describedAs("a drop on row $guestRow, $position").isFalse()
          }
        }
        assertThat(configurable.getAvailableDropPosition(1)).describedAs("Move Down from the last configuration of the owner").isNull()

        model.drop(ownerTest, guestApp, BELOW)
        assertThat(configurationNames(directory(configurable, "owner"))).containsExactly("owner-app", "owner-test")
        assertThat(configurationNames(directory(configurable, "guest"))).containsExactly("guest-app")
        assertThat(configurable.isModified).isFalse()
      }
    }
  }

  @Test
  fun `a removal in one run project keeps the configuration with the same unique id in another`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerBuild = addEditableConfiguration(owner, "build")
    val guestBuild = addEditableConfiguration(guest, "build")
    assertThat(guestBuild.uniqueID).isEqualTo(ownerBuild.uniqueID)

    withConfigurable(guest) { configurable ->
      val selectedAfterRemoval = edt {
        select(configurable, configurationNode(configurable, "owner", "build"))
        removeSelected(configurable)
        val selected = configurable.tree.selectionPath?.lastPathComponent.toString()
        configurable.apply()
        selected
      }

      assertThat(selectedAfterRemoval).describedAs("the directory that lost its last configuration stays selected").isEqualTo("owner")
      assertThat(RunManager.getInstance(owner).allSettings).isEmpty()
      assertThat(RunManager.getInstance(guest).allSettings).containsExactly(guestBuild)
    }
  }

  @Test
  fun `the dialog finds the configuration to select by its name only in its run project`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    addEditableConfiguration(owner, "build")
    addEditableConfiguration(guest, "build")
    // the tree has no node of this configuration, so the dialog looks for a node with its type and name
    val detachedGuestBuild = RunManager.getInstance(guest).createConfiguration("build", EditableConfigurationType.factory)

    withConfigurable(owner, detachedGuestBuild) { configurable ->
      edt { configurable.selectConfigurableOnShow() }
      // the selection happens in a later event of the EDT
      val selectedDirectory = edt { configurable.tree.selectionPath?.getPathComponent(1).toString() }

      assertThat(selectedDirectory).isEqualTo("guest")
    }
  }

  @Test
  fun `the Run button is enabled only for a selected configuration`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    addEditableConfiguration(guest, "guest-app")
    addEditableConfiguration(guest, "guest-tool").folderName = "tools"

    withDialog({ RunButtonDialog(owner) }) { dialog ->
      val configurable = dialog.configurable
      val states = edt {
        val guestApp = configurationNode(configurable, "guest", "guest-app")
        listOf(guestApp, directory(configurable, "guest"), folderNode(configurable, "guest", "tools"), guestApp).map { node ->
          select(configurable, node)
          dialog.runButton.isEnabled to dialog.runButton.isVisible
        }
      }

      assertThat(states.map { it.first })
        .describedAs("enabled for a configuration, its directory, a folder, and the configuration again")
        .containsExactly(true, false, false, true)
      assertThat(states.map { it.second }).describedAs("visible for each of these nodes").containsOnly(true)
    }
  }

  @Test
  fun `the Run button shows the icon of its executor and the other executors as options`(): Unit = timeoutRunBlocking {
    val alone = openOwner("alone")
    addEditableConfiguration(alone, "alone-app")
    addOtherExecutor()

    withDialog({ RunButtonDialog(alone) }) { dialog ->
      val state = edt { runButtonStateForOnlyConfiguration(dialog) }

      val runExecutor = DefaultRunExecutor.getRunExecutorInstance()
      assertThat(state.text).isEqualTo(runExecutor.actionName)
      assertThat(state.icon).isSameAs(runExecutor.icon)
      assertThat(state.options).contains(OtherExecutor.START_ACTION_TEXT)
    }
  }

  @Test
  fun `a Run button for the Run executor only has the icon and no options, and the dialog keeps OK`(): Unit = timeoutRunBlocking {
    val alone = openOwner("alone")
    addEditableConfiguration(alone, "alone-app")
    addOtherExecutor()
    makeRunOnly()

    withDialog({ RunButtonDialog(alone) }) { dialog ->
      val (state, hasOk) = edt { runButtonStateForOnlyConfiguration(dialog) to dialog.hasOkButton() }

      val runExecutor = DefaultRunExecutor.getRunExecutorInstance()
      assertThat(state.text).isEqualTo(runExecutor.actionName)
      assertThat(state.icon).isSameAs(runExecutor.icon)
      assertThat(state.options).isEmpty()
      assertThat(hasOk).describedAs("the customizer makes the buttons only for a new configuration").isTrue()
    }
  }

  @Test
  fun `the dialog of a new configuration has the buttons of the customizer, and its default Run button has no icon`(): Unit =
    timeoutRunBlocking {
      val alone = openOwner("alone")
      addOtherExecutor()
      makeRunOnly()

      withDialog({ RunButtonDialog(alone, EditableConfigurationType.factory) }) { dialog ->
        val (state, hasOk) = edt { runButtonState(dialog.runButton) to dialog.hasOkButton() }
        val isEnabled = edt { dialog.runButton.isEnabled }

        assertThat(state.text).isEqualTo(DefaultRunExecutor.getRunExecutorInstance().actionName)
        assertThat(state.icon).isNull()
        assertThat(state.options).isEmpty()
        assertThat(isEnabled).describedAs("the Run button for the new configuration").isTrue()
        assertThat(hasOk).describedAs("the Run button takes the place of OK").isFalse()
      }
    }

  @Test
  fun `the Run button of the dialog of a new configuration adds the configuration and starts it`(): Unit = timeoutRunBlocking {
    val alone = openOwner("alone")
    makeRunOnly()

    val starts = withRecordedStarts(alone) {
      withDialog({ RunButtonDialog(alone, EditableConfigurationType.factory) }) { dialog ->
        val isOk = edt {
          dialog.runButton.doClick(0)
          dialog.isOK
        }

        assertThat(isOk).describedAs("the dialog is closed with OK").isTrue()
      }
    }

    val added = RunManager.getInstance(alone).allSettings.map { it.name }
    assertThat(added).describedAs("the configurations of the project").hasSize(1)
    assertThat(starts).describedAs("the names of the started configurations").isEqualTo(added)
  }

  @Test
  fun `the Run button starts the configuration after the apply`(): Unit = timeoutRunBlocking {
    val alone = openOwner("alone")
    addEditableConfiguration(alone, "alone-app")

    val starts = withRecordedStarts(alone) {
      withDialog({ RunButtonDialog(alone) }) { dialog ->
        val isOk = edt {
          rename(dialog.configurable, "alone-app", "renamed")
          dialog.runButton.doClick(0)
          dialog.isOK
        }

        assertThat(isOk).describedAs("the dialog is closed with OK").isTrue()
      }
    }

    assertThat(starts).describedAs("the names of the started configurations").containsExactly("renamed")
  }

  @Test
  fun `the Run button starts nothing when the apply fails`(): Unit = timeoutRunBlocking {
    val alone = openOwner("alone")
    addEditableConfiguration(alone, "alone-app")
    addEditableConfiguration(alone, "alone-tool")
    val messages = ArrayList<String>()
    TestDialogManager.setTestDialog(TestDialog { message -> messages.add(message); Messages.OK }, disposable)

    val starts = withRecordedStarts(alone) {
      withDialog({ RunButtonDialog(alone) }) { dialog ->
        val isOk = edt {
          // the apply fails for two configurations of one type with the same name
          rename(dialog.configurable, "alone-tool", "alone-app")
          dialog.runButton.doClick(0)
          dialog.isOK
        }

        assertThat(isOk).describedAs("the dialog is closed with OK").isFalse()
      }
    }

    assertThat(messages).describedAs("the error messages of the apply").hasSize(1)
    assertThat(starts).describedAs("the names of the started configurations").isEmpty()
  }

  @Test
  fun `OK of the dialog for one executor is enabled only for a selected configuration`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    addEditableConfiguration(guest, "guest-app")
    addEditableConfiguration(guest, "guest-tool").folderName = "tools"

    withDialog({ OneExecutorDialog(owner) }) { dialog ->
      val configurable = dialog.configurable
      val guestApp = edt { configurationNode(configurable, "guest", "guest-app") }
      val nodes = edt { listOf(directory(configurable, "guest"), guestApp, folderNode(configurable, "guest", "tools"), guestApp) }
      val states = ArrayList<Boolean>()
      for (node in nodes) {
        edt { select(configurable, node) }
        if (node === guestApp) {
          // the dialog asks in the background if the executor can start the configuration
          while (!edt { dialog.isOKActionEnabled }) {
            delay(10)
          }
        }
        states.add(edt { dialog.isOKActionEnabled })
      }

      assertThat(states)
        .describedAs("enabled for a directory, its configuration, a folder, and the configuration again")
        .containsExactly(false, true, false, true)
    }
  }

  @Test
  fun `OK of the dialog for one executor does nothing for a directory`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerApp = addEditableConfiguration(owner, "owner-app")
    val guestApp = addEditableConfiguration(guest, "guest-app")
    addEditableConfiguration(guest, "guest-tool")
    edt {
      // a selection in the guest stops the late selection of its first configuration after the open
      RunManager.getInstance(guest).selectedConfiguration = guestApp
      FrameRunConfigurations.select(owner, ownerApp)
    }

    withDialog({ OneExecutorDialog(owner) }) { dialog ->
      val configurable = dialog.configurable
      val isOk = edt {
        // the right panel shows a configuration, and then the selection goes to a node without one
        select(configurable, configurationNode(configurable, "guest", "guest-tool"))
        select(configurable, directory(configurable, "guest"))
        dialog.ok()
        dialog.isOK
      }

      assertThat(isOk).describedAs("the dialog is closed with OK").isFalse()
      assertThat(FrameRunConfigurations.currentConfigurationOf(owner)).isEqualTo(ownerApp)
      assertThat(RunManager.getInstance(guest).selectedConfiguration).isEqualTo(guestApp)
    }
  }

  @Test
  fun `the dialog without a selected node gives the project that gets a new configuration`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val first = openGuest("first", owner)
    openGuest("second", owner)
    addEditableConfiguration(first, "first-app")
    suppressRunConfigurationsOf(owner)
    // the data context of a component is empty in a unit test without the production data manager
    HeadlessDataManager.fallbackToProductionDataManager(disposable)

    withConfigurable(owner) { configurable ->
      val (contextProject, directoryOfNew) = edt {
        configurable.tree.clearSelection()
        val contextProject = CommonDataKeys.PROJECT.getData(DataManager.getInstance().getDataContext(configurable.tree))
        configurable.createNewConfiguration(EditableConfigurationType.factory)
        contextProject to checkNotNull(configurable.tree.selectionPath).getPathComponent(1).toString()
      }

      assertThat(contextProject).describedAs("the project of the dialog panel").isNotNull().isNotSameAs(owner)
      assertThat(contextProject?.name).isEqualTo(directoryOfNew)
    }
  }

  @Test
  fun `with the only type, the directory of a run project is the node of the type`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    val ownerApp = addEditableConfiguration(owner, "owner-app")
    val ownerOther = addConfiguration(owner, "owner-other")
    addEditableConfiguration(guest, "guest-tool").folderName = "tools"
    showOnlyType(EditableConfigurationType)

    withConfigurable(owner) { configurable ->
      val directories = edt {
        childrenOf(configurable.root).map { directory ->
          Triple(directory.toString(), RunConfigurable.getKind(directory), childrenOf(directory).map(RunConfigurable::getKind))
        }
      }
      val (parentOfConfiguration, isFolderEnabled, parentOfFolder) = edt {
        select(configurable, directory(configurable, "guest"))
        configurable.createNewConfiguration(EditableConfigurationType.factory)
        val parentOfConfiguration = parentOfSelected(configurable).toString()
        select(configurable, directory(configurable, "owner"))
        val isFolderEnabled = performNewFolder(configurable)
        val parentOfFolder = parentOfSelected(configurable).toString()
        configurable.apply()
        Triple(parentOfConfiguration, isFolderEnabled, parentOfFolder)
      }

      assertThat(directories).containsExactly(
        Triple("owner", CONFIGURATION_TYPE, listOf(CONFIGURATION)),
        Triple("guest", CONFIGURATION_TYPE, listOf(FOLDER)),
      )
      assertThat(parentOfConfiguration).describedAs("the parent of the new configuration").isEqualTo("guest")
      assertThat(isFolderEnabled).describedAs("New Folder for a directory").isTrue()
      assertThat(parentOfFolder).describedAs("the parent of the new folder").isEqualTo("owner")
      assertThat(RunManager.getInstance(owner).allSettings).describedAs("the configuration of another type stays")
        .containsExactlyInAnyOrder(ownerApp, ownerOther)
      assertThat(RunManager.getInstance(guest).allSettings.map { it.name }).containsExactlyInAnyOrder("guest-tool", "Unnamed")
    }
  }

  @Test
  fun `with the only type and no selected node, a new folder goes to the list`(): Unit = timeoutRunBlocking {
    val alone = openOwner("alone")
    addEditableConfiguration(alone, "alone-app")
    showOnlyType(EditableConfigurationType)

    withConfigurable(alone) { configurable ->
      val (isEnabled, parentOfFolder) = edt {
        configurable.tree.clearSelection()
        val isEnabled = performNewFolder(configurable)
        isEnabled to parentOfSelected(configurable)
      }

      assertThat(isEnabled).describedAs("New Folder without a selected node").isTrue()
      assertThat(parentOfFolder).isSameAs(configurable.root)
    }
  }

  @Test
  fun `with the only type, Sort for a selected configuration sorts only its own list`(): Unit = timeoutRunBlocking {
    val owner = openOwner("owner")
    val guest = openGuest("guest", owner)
    addEditableConfiguration(owner, "owner-z").folderName = "tools"
    addEditableConfiguration(owner, "owner-a").folderName = "tools"
    addEditableConfiguration(guest, "guest-z")
    addEditableConfiguration(guest, "guest-a")
    // without an order of its own, a run manager sorts the configurations by name
    for (project in listOf(owner, guest)) {
      RunManagerImpl.getInstanceImpl(project).setOrder(compareByDescending { it.name })
    }
    showOnlyType(EditableConfigurationType)

    withConfigurable(owner) { configurable ->
      val selected = edt {
        val node = configurationNode(configurable, "owner", "owner-z")
        select(configurable, node)
        node
      }
      repeat(2) {
        val (isEnabled, selection) = edt {
          performSort(configurable) to configurable.tree.lastSelectedPathComponent
        }
        assertThat(isEnabled).describedAs("Sort for a selected configuration").isTrue()
        assertThat(selection).describedAs("the selected configuration after Sort").isSameAs(selected)
      }
      val (ownerOrder, guestOrder) = edt {
        val ownerOrder = configurationNames(folderNode(configurable, "owner", "tools"))
        val guestOrder = configurationNames(directory(configurable, "guest"))
        configurable.apply()
        ownerOrder to guestOrder
      }

      assertThat(guestOrder).describedAs("the list of another run project").containsExactly("guest-z", "guest-a")
      assertThat(RunManager.getInstance(guest).allSettings.map { it.name }).containsExactly("guest-z", "guest-a")
      assertThat(ownerOrder).describedAs("the folder of the selected configuration").containsExactly("owner-a", "owner-z")
    }
  }

  /** Makes the dialog show only the configurations of [type], as the Shell Script customizer of JetBrains Focus does. */
  private fun showOnlyType(type: ConfigurationType) {
    val customizer = object : EditConfigurationsDialogCustomizer {
      override fun getTitle(): String = "Run Configuration"

      override fun createNewConfigurationActions(actions: Array<Action>, okAction: Action, runAction: Action): Array<Action> = actions

      override fun getConfigurationType(): ConfigurationType = type
    }
    ExtensionTestUtil.maskExtensions(CUSTOMIZER_EP_NAME, listOf(customizer), disposable)
  }

  /**
   * Makes the Run button start only the Run executor. The Run button of the dialog of a new configuration takes the place of OK,
   * and it is the default button. The Shell Script customizer of JetBrains Focus does the same.
   */
  private fun makeRunOnly() {
    val customizer = object : EditConfigurationsDialogCustomizer {
      override fun getTitle(): String = "Run Configuration"

      override fun createNewConfigurationActions(actions: Array<Action>, okAction: Action, runAction: Action): Array<Action> {
        runAction.putValue(DialogWrapper.DEFAULT_ACTION, true)
        return actions.filter { it !== okAction }.toTypedArray() + runAction
      }

      override fun isRunOnly(): Boolean = true
    }
    ExtensionTestUtil.maskExtensions(CUSTOMIZER_EP_NAME, listOf(customizer), disposable)
  }

  /** Adds [OtherExecutor] to the executors. The executor registry does not get an event, so the executor has no actions. */
  private fun addOtherExecutor() {
    ExtensionTestUtil.addExtensions(Executor.EXECUTOR_EXTENSION_NAME, listOf(OtherExecutor()), disposable, fireEvents = false)
  }

  /** Selects the only configuration of the dialog, and gives the state of the Run button for it. */
  private fun runButtonStateForOnlyConfiguration(dialog: RunButtonDialog): RunButtonState {
    select(dialog.configurable, configurationNodes(dialog.configurable.root).single())
    return runButtonState(dialog.runButton)
  }

  private fun runButtonState(button: JBOptionButton): RunButtonState {
    val options = button.options.orEmpty().map { (it.getValue(OptionAction.AN_ACTION) as AnAction).templateText }
    return RunButtonState(button.text, button.icon, options)
  }

  /** Performs New Folder of the toolbar of [configurable] when the action is enabled, and tells if it is enabled. */
  private fun performNewFolder(configurable: RunConfigurable): Boolean {
    return performToolbarAction(configurable, ExecutionBundle.message("run.configuration.create.folder.text"))
  }

  /** Performs Sort of the toolbar of [configurable] when the action is enabled, and tells if it is enabled. */
  private fun performSort(configurable: RunConfigurable): Boolean {
    return performToolbarAction(configurable, ExecutionBundle.message("run.configuration.sort.folder.text"))
  }

  /** Performs the action with the text [text] of the toolbar of [configurable] when the action is enabled, and tells if it is enabled. */
  private fun performToolbarAction(configurable: RunConfigurable, text: String): Boolean {
    val panel = ComponentUtil.findUltimateParent(configurable.tree) as JComponent
    val toolbar = checkNotNull(UIUtil.findComponentOfType(panel, CommonActionsPanel::class.java)) { "No toolbar" }.toolbar
    val action = (toolbar.actionGroup as DefaultActionGroup).childActionsOrStubs.single { it.templateText == text }
    val event = AnActionEvent.createEvent(action, DataContext.EMPTY_CONTEXT, null, "", ActionUiKind.NONE, null)
    action.update(event)
    if (event.presentation.isEnabled) {
      action.actionPerformed(event)
    }
    return event.presentation.isEnabled
  }

  /** Selects the configuration with the name [name] in the dialog, and types [newName] in its name field. */
  private fun rename(configurable: RunConfigurable, name: String, newName: String) {
    select(configurable, configurationNodes(configurable.root).single { configurationName(it) == name })
    checkNotNull(configurable.selectedConfiguration) { "No selected configuration" }.nameText = newName
  }

  private fun removeSelected(configurable: RunConfigurable) {
    val remove = ActionUtil.getActions(configurable.tree).single {
      it.templateText == ExecutionBundle.message("remove.run.configuration.action.name")
    }
    remove.actionPerformed(AnActionEvent.createEvent(remove, DataContext.EMPTY_CONTEXT, null, "", ActionUiKind.NONE, null))
  }

  /**
   * Runs [action] with [StartRecordingExecutionManager] as the execution manager of [project].
   * Gives the names of the configurations that [action] starts.
   */
  private suspend fun withRecordedStarts(project: Project, action: suspend () -> Unit): List<String> = coroutineScope {
    val managerScope = childScope("StartRecordingExecutionManager")
    val serviceDisposable = Disposer.newDisposable()
    try {
      val manager = StartRecordingExecutionManager(project, managerScope)
      project.replaceService(ExecutionManager::class.java, manager, serviceDisposable)
      action()
      manager.starts
    }
    finally {
      Disposer.dispose(serviceDisposable)
      managerScope.cancel()
    }
  }

  /** Runs [action] with the dialog that [create] gives, and disposes the dialog after it. */
  private suspend fun <D : EditConfigurationsDialog> withDialog(create: () -> D, action: suspend (D) -> Unit) {
    val dialog = edt { create() }
    try {
      action(dialog)
    }
    finally {
      withContext(NonCancellable + Dispatchers.EDT) { dialog.disposeIfNeeded() }
    }
  }

  /** Runs [action] with the configurable of the dialog for [project], and disposes the configurable after it. */
  private suspend fun withConfigurable(
    project: Project,
    initialSelection: RunnerAndConfigurationSettings? = null,
    action: suspend (RunConfigurable) -> Unit,
  ) {
    val configurable = edt {
      createRunConfigurationConfigurable(project, initialSelection).also { it.createComponent() }
    }
    try {
      action(configurable)
    }
    finally {
      withContext(NonCancellable + Dispatchers.EDT) { configurable.disposeUIResources() }
    }
  }

  private suspend fun <T> edt(action: () -> T): T = withContext(Dispatchers.EDT) { action() }

  private fun childrenOf(node: DefaultMutableTreeNode): List<DefaultMutableTreeNode> {
    return (0 until node.childCount).map { node.getChildAt(it) as DefaultMutableTreeNode }
  }

  /** The node of the run project with the name [projectName]. */
  private fun directory(configurable: RunConfigurable, projectName: String): DefaultMutableTreeNode {
    return childrenOf(configurable.root).single { it.userObject.toString() == projectName }
  }

  private fun configurationNodes(node: DefaultMutableTreeNode): List<DefaultMutableTreeNode> {
    val nodes = ArrayList<DefaultMutableTreeNode>()
    RunConfigurable.collectNodesRecursively(node, nodes, CONFIGURATION, TEMPORARY_CONFIGURATION)
    return nodes
  }

  private fun configurationNames(node: DefaultMutableTreeNode): List<String> = configurationNodes(node).map(::configurationName)

  private fun configurationNode(configurable: RunConfigurable, projectName: String, name: String): DefaultMutableTreeNode {
    return configurationNodes(directory(configurable, projectName)).single { configurationName(it) == name }
  }

  private fun folderNode(configurable: RunConfigurable, projectName: String, name: String): DefaultMutableTreeNode {
    val nodes = ArrayList<DefaultMutableTreeNode>()
    RunConfigurable.collectNodesRecursively(directory(configurable, projectName), nodes, FOLDER)
    return nodes.single { it.userObject == name }
  }

  private fun configurationName(node: DefaultMutableTreeNode): String {
    return when (val userObject = node.userObject) {
      is SingleConfigurationConfigurable<*> -> userObject.nameText
      is RunnerAndConfigurationSettings -> userObject.name
      else -> error("No configuration in $node")
    }
  }

  private fun select(configurable: RunConfigurable, node: DefaultMutableTreeNode) {
    configurable.tree.selectionPath = TreePath(node.path)
  }

  private fun parentOfSelected(configurable: RunConfigurable): Any? = configurable.tree.selectionPath?.parentPath?.lastPathComponent

  private fun rowOf(configurable: RunConfigurable, node: DefaultMutableTreeNode): Int = configurable.tree.getRowForPath(TreePath(node.path))

  private fun addConfiguration(project: Project, name: String): RunnerAndConfigurationSettings {
    return addConfiguration(project, name, FakeConfigurationFactory.INSTANCE)
  }

  /** Adds a configuration that the dialog can select: a selected node needs the settings editor, and the fake configuration has none. */
  private fun addEditableConfiguration(project: Project, name: String): RunnerAndConfigurationSettings {
    return addConfiguration(project, name, EditableConfigurationType.factory)
  }

  private fun addConfiguration(project: Project, name: String, factory: ConfigurationFactory): RunnerAndConfigurationSettings {
    val runManager = RunManager.getInstance(project)
    val configuration = runManager.createConfiguration(name, factory)
    runManager.addConfiguration(configuration)
    return configuration
  }

  /** Makes [owner] a frame owner without run configurations of its own, as the workspace host of JetBrains Focus. */
  private fun suppressRunConfigurationsOf(owner: Project) {
    ExtensionTestUtil.maskExtensions(ProjectFrameCapabilitiesService.EP_NAME, listOf(object : ProjectFrameCapabilitiesProvider {
      override fun getCapabilities(project: Project): Set<ProjectFrameCapability> {
        return if (project === owner) setOf(ProjectFrameCapability.SUPPRESS_OWN_RUN_CONFIGURATIONS) else emptySet()
      }

      override fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy? = null
    }), disposable)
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

/**
 * The "Run/Debug Configurations" dialog for a project that gives its Run button. With a factory, the dialog opens with a new configuration.
 * The super constructor creates the buttons, so the properties have no initializer.
 * The dialog shows the Run button only with a data context.
 */
private class RunButtonDialog : EditConfigurationsDialog {
  constructor(project: Project) : super(project, SimpleDataContext.getProjectContext(project))

  constructor(project: Project, factory: ConfigurationFactory) : super(project, factory, SimpleDataContext.getProjectContext(project))

  lateinit var runButton: JBOptionButton
    private set

  private lateinit var shortcutPanel: JComponent

  fun hasOkButton(): Boolean = getButton(okAction) != null

  override fun createJButtonForAction(action: Action): JButton {
    val button = super.createJButtonForAction(action)
    // the Run button is the only option button of the dialog
    if (button is JBOptionButton) {
      runButton = button
    }
    return button
  }

  // a headless dialog has no content panel, and the dialog registers the shortcuts of the Run button on that panel
  override fun getContentPanel(): JComponent {
    if (!::shortcutPanel.isInitialized) {
      shortcutPanel = JPanel()
    }
    return shortcutPanel
  }
}

/**
 * The "Run/Debug Configurations" dialog for [project] as the Run chooser opens it: the dialog has one executor, and OK starts
 * the selected configuration with it.
 */
private class OneExecutorDialog(project: Project) : EditConfigurationsDialog(project) {
  override fun init() {
    myExecutor = DefaultRunExecutor.getRunExecutorInstance()
    super.init()
  }

  fun ok() {
    doOKAction()
  }
}

private val CUSTOMIZER_EP_NAME: ExtensionPointName<EditConfigurationsDialogCustomizer> =
  ExtensionPointName("com.intellij.execution.editConfigurationsDialogCustomizer")

/** The execution manager that records the names of the configurations to start, and starts nothing. */
private class StartRecordingExecutionManager(project: Project, coroutineScope: CoroutineScope) :
  ExecutionManagerImpl(project, coroutineScope) {
  val starts: MutableList<String> = ArrayList()

  override fun restartRunProfile(environment: ExecutionEnvironment) {
    starts.add(checkNotNull(environment.runnerAndConfigurationSettings) { "No settings in $environment" }.name)
  }
}

/** The text, the icon and the option texts of the Run button. */
private data class RunButtonState(val text: String, val icon: Icon?, val options: List<String?>)

/** An executor in addition to the Run executor, so that the Run button has an option. */
private class OtherExecutor : DefaultRunExecutor() {
  companion object {
    const val START_ACTION_TEXT: String = "Start Other"
  }

  override fun getId(): String = "FrameRunConfigurableTestExecutor"

  override fun getContextActionId(): String = "FrameRunConfigurableTestContextAction"

  override fun getActionName(): String = "Other"

  override fun getStartActionText(): String = START_ACTION_TEXT
}

private object EditableConfigurationType : ConfigurationType {
  val factory: ConfigurationFactory = object : ConfigurationFactory(this) {
    override fun createTemplateConfiguration(project: Project): RunConfiguration = EditableConfiguration(project, this)

    override fun getId(): String = "FrameRunConfigurableTestFactory"
  }

  override fun getDisplayName(): String = "Editable"

  override fun getConfigurationTypeDescription(): String = "Editable"

  override fun getIcon(): Icon = EmptyIcon.ICON_16

  override fun getId(): String = "FrameRunConfigurableTestType"

  override fun getConfigurationFactories(): Array<ConfigurationFactory> = arrayOf(factory)
}

private class EditableConfiguration(project: Project, factory: ConfigurationFactory) : RunConfigurationBase<Any>(project, factory, "") {
  override fun getConfigurationEditor(): SettingsEditor<out RunConfiguration> {
    return object : SettingsEditor<EditableConfiguration>() {
      override fun resetEditorFrom(s: EditableConfiguration) {}

      override fun applyEditorTo(s: EditableConfiguration) {}

      override fun createEditor(): JComponent = JPanel()
    }
  }

  override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState? = null
}
