// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleRunAnythingProviderFixtures")

package org.jetbrains.plugins.gradle.execution

import com.intellij.build.BuildDuration
import com.intellij.build.BuildTreeConsoleView
import com.intellij.build.BuildTreeNode
import com.intellij.build.BuildView
import com.intellij.execution.ExecutionListener
import com.intellij.execution.ExecutionManager
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.ide.actions.runAnything.RunAnythingContext
import com.intellij.ide.actions.runAnything.activity.RunAnythingProvider
import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.util.Ref
import com.intellij.platform.testFramework.assertion.BuildViewAssertions.assertBuildViewNode
import com.intellij.platform.testFramework.assertion.BuildViewAssertions.assertBuildViewTree
import com.intellij.platform.testFramework.assertion.BuildViewNodeAssertion
import com.intellij.platform.testFramework.assertion.consoleText
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.TimeoutUtil
import com.intellij.util.concurrency.Semaphore
import org.apache.commons.cli.Option
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.gradle.service.execution.cmd.GradleCommandLineOptionsProvider
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import java.util.concurrent.TimeUnit
import javax.swing.tree.DefaultMutableTreeNode

/**
 * Adds the setup of a Run Anything provider test: a [GradleRunAnythingProvider] and a project data context.
 * Run the test on [com.intellij.gradle.testFramework.importing.GradleImportingTestFixture.BASE_GRADLE_VERSION] only,
 * without the version check:
 * `@GradleImportingVersionsSource(GradleTestVersions.BASE_GRADLE_VERSION)` and
 * [com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions.NO_VERSION_CHECK].
 */
@TestOnly
fun TestFixture<GradleImportingTestFixture>.gradleRunAnythingProviderFixture(): TestFixture<GradleRunAnythingProviderTestFixture> =
  testFixture("gradleRunAnythingProviderFixture") {
    val importing = this@gradleRunAnythingProviderFixture.init()
    val fixture = GradleRunAnythingProviderTestFixture(
      importing,
      GradleRunAnythingProvider(),
      SimpleDataContext.getProjectContext(importing.project),
    )
    initialized(fixture) { }
  }

/**
 * The helpers of a Run Anything provider test: the expected tasks, the completion and the execution checks.
 */
class GradleRunAnythingProviderTestFixture internal constructor(
  val importing: GradleImportingTestFixture,
  private val provider: GradleRunAnythingProvider,
  private val projectDataContext: DataContext,
) {

  @JvmOverloads
  fun getRootProjectTasks(prefix: String = ""): List<String> = listOf("init", "wrapper").map { prefix + it }

  @JvmOverloads
  fun getCommonTasks(prefix: String = ""): List<String> {
    val tasks = mutableListOf(
      "projects", "buildEnvironment", "dependencyInsight",
      "dependencies", "help", "properties", "tasks"
    )
    if (importing.isGradleOlderThan("9.0")) {
      // The model and component tasks report on the structure of legacy software model objects configured for the project.
      // Previously, these tasks were automatically added to the project for every build.
      // These tasks are now only added to a project when a rule-based plugin is applied
      // (such as those provided by Gradle’s support for building native software).
      tasks.add("components")
      tasks.add("model")
    }
    return tasks.map { prefix + it }
  }

  @JvmOverloads
  fun getGradleOptions(prefix: String = ""): List<String> {
    val options = GradleCommandLineOptionsProvider.getSupportedOptions().options.filterIsInstance<Option>()
    val longOptions = options.mapNotNull { it.longOpt }.map { "--$it" }
    val shortOptions = options.mapNotNull { it.opt }.map { "-$it" }
    return (longOptions + shortOptions).map { prefix + it }
  }

  fun withVariantsFor(command: String, moduleName: String, action: (List<String>) -> Unit) {
    val moduleManager = ModuleManager.getInstance(importing.project)
    val module = moduleManager.findModuleByName(moduleName)
    requireNotNull(module) { "Module '$moduleName' not found at ${moduleManager.modules.map { it.name }}" }
    withVariantsFor(RunAnythingContext.ModuleContext(module), command, action)
  }

  fun withVariantsFor(command: String, action: (List<String>) -> Unit) {
    withVariantsFor(RunAnythingContext.ProjectContext(importing.project), command, action)
  }

  fun executeAndWait(command: String): BuildView {
    return executeAndWait(RunAnythingContext.ProjectContext(importing.project), command)
  }

  private fun withVariantsFor(context: RunAnythingContext, command: String, action: (List<String>) -> Unit) {
    val dataContext = SimpleDataContext.getSimpleContext(RunAnythingProvider.EXECUTING_CONTEXT, context, projectDataContext)
    val variants = provider.getValues(dataContext, "gradle $command")
    action(variants.map { it.removePrefix("gradle ") })
  }

  private fun executeAndWait(context: RunAnythingContext, command: String): BuildView {
    val project = importing.project
    val notificationRef = Ref<Notification>()
    project.messageBus.connect(importing.testRootDisposable).subscribe(
      Notifications.TOPIC,
      object : Notifications {
        override fun notify(notification: Notification) {
          notificationRef.set(notification)
        }
      }
    )
    val targetDone = Semaphore(1)
    val result = Ref<BuildView>()
    project.messageBus.connect(importing.testRootDisposable).subscribe(
      ExecutionManager.EXECUTION_TOPIC,
      object : ExecutionListener {
        override fun processStartScheduled(executorIdLocal: String, environmentLocal: ExecutionEnvironment) = Unit
        override fun processNotStarted(executorIdLocal: String, environmentLocal: ExecutionEnvironment) = targetDone.up()
        override fun processTerminated(
          executorIdLocal: String,
          environmentLocal: ExecutionEnvironment,
          handler: ProcessHandler,
          exitCode: Int,
        ) {
          val executionConsole = environmentLocal.contentToReuse!!.executionConsole as BuildView
          result.set(executionConsole)
          targetDone.up()
        }
      }
    )
    val dataContext = SimpleDataContext.getSimpleContext(RunAnythingProvider.EXECUTING_CONTEXT, context, projectDataContext)
    provider.execute(dataContext, "gradle $command")
    for (i in 0..5000) {
      if (targetDone.waitFor(1)) break
    }
    assertTrue(targetDone.waitFor(1))
    val buildView = result.get()!!
    val eventView = buildView.getView(BuildTreeConsoleView::class.java.name, BuildTreeConsoleView::class.java)
    val tree = eventView!!.tree
    runInEdtAndWait {
      dispatchAllEventsInIdeEventQueue()
      PlatformTestUtil.waitWhileBusy(tree)
    }
    val buildNode = Ref<BuildTreeNode>()
    for (i in 0..5000) {
      eventView.invokeLater {
        val treeModel = tree.model
        val rootNode = treeModel.root
        assertThat(treeModel.getChildCount(rootNode)).isEqualTo(1)
        buildNode.set((treeModel.getChild(rootNode, 0) as DefaultMutableTreeNode).userObject as BuildTreeNode)
      }.blockingGet(5, TimeUnit.SECONDS)
      if (buildNode.get().duration !is BuildDuration.InProgress) break
      TimeoutUtil.sleep(5)
      runInEdtAndWait {
        dispatchAllEventsInIdeEventQueue()
        PlatformTestUtil.waitWhileBusy(tree)
      }
    }
    assertFalse(buildNode.get().duration is BuildDuration.InProgress, "The tree node is still in Running state")
    return buildView
  }

  fun createTestJavaClass(name: String) {
    importing.createProjectSubFile(
      "src/test/java/org/jetbrains/$name.java",
      """
      package org.jetbrains;
      import org.junit.Test;
      public class $name {
        @Test public void test() {}
      }
    """.trimIndent()
    )
  }

  fun BuildView.assertExecutionTree(assert: BuildViewNodeAssertion.() -> Unit): BuildView = apply {
    assertBuildViewTree(this, assert)
  }

  fun BuildView.assertExecutionTreeNode(nodeText: String, assert: (String) -> Unit): BuildView = apply {
    assertBuildViewNode(this, nodeText) { assert(it.consoleText) }
  }
}
