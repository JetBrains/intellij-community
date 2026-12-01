package org.intellij.plugins.markdown.extensions

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.impl.LineMarkersPass.getDisplayedLineMarkers
import com.intellij.execution.Executor
import com.intellij.execution.RunManager
import com.intellij.execution.actions.ChooseRunConfigurationPopup.ItemWrapper
import com.intellij.execution.application.ApplicationConfigurationType
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.remote.RemoteConfigurationType
import com.intellij.icons.AllIcons
import com.intellij.ide.actions.runAnything.RunAnythingAction
import com.intellij.ide.actions.runAnything.activity.RunAnythingProvider
import com.intellij.ide.actions.runAnything.activity.RunAnythingProviderBase
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import kotlinx.coroutines.CompletableDeferred
import org.assertj.core.api.Assertions.assertThat
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.CommandRunnerExtension
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.RunnerPlace
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import javax.swing.Icon

@TestApplication
internal class MarkdownCodeSpanConfigurationRunnerTest {
  companion object {
    private val projectFixture = lightJavaProjectFixture()
  }

  private val myFixture by lightJavaCodeInsightFixture(projectFixture)

  @TestDisposable
  private lateinit var disposable: Disposable

  @Test
  fun `test code span starts debug-only run configuration with Debug executor`() {
    assertEquals(ToolWindowId.DEBUG, startedExecutor("Remote Debug", RemoteConfigurationType.getInstance())?.id)
  }

  @Test
  fun `test code span starts application run configuration with Run executor`() {
    assertEquals(DefaultRunExecutor.EXECUTOR_ID, startedExecutor("Application", ApplicationConfigurationType.getInstance())?.id)
  }

  @Test
  fun `test code span run marker is shown for existing run configuration`() {
    addRunConfiguration()
    configureMarkdown("`Smoke Tests Dev`")

    val markers = findRunMarkers(AllIcons.RunConfigurations.TestState.Run)
    assertEquals(1, markers.size)
    assertEquals(1, getPopupActionCount(markers))
  }

  @Test
  fun `test code span run marker is shown for Java class with main method`() {
    addJavaClassWithMainMethod("JavaClass")
    configureMarkdown("`JavaClass`")

    val markers = findRunMarkers()
    assertEquals(1, markers.size)
    assertEquals(1, getPopupActionCount(markers))
  }

  @Test
  fun `test code span run marker is not shown for non-runnable Java class`() {
    myFixture.addClass("public class JavaClass {}")
    configureMarkdown("`JavaClass`")

    val markers = findRunMarkers()
    assertThat(markers).isNullOrEmpty()
  }

  @Test
  fun `test code span run marker is not shown for nested class of runnable Java class`() {
    myFixture.addClass("""
      public class JavaClass {
        static void main(String[] args) {}
        static class Nested {}
      }
    """.trimIndent())
    configureMarkdown("`Nested`")

    val markers = findRunMarkers()
    assertThat(markers).isNullOrEmpty()
  }

  @Test
  fun `test code span run marker is shown for runnable nested Java class`() {
    myFixture.addClass("""
      public class JavaClass {
        static class Nested {
          static void main(String[] args) {}
        }
      }
    """.trimIndent())
    configureMarkdown("`Nested`")

    val markers = findRunMarkers()
    assertEquals(1, markers.size)
    assertEquals(1, getPopupActionCount(markers))
  }

  @Test
  fun `test code span run marker is not shown for temporary run configuration of nested class`() {
    myFixture.addClass("""
      public class JavaClass {
        static void main(String[] args) {}
        static class Nested {}
      }
    """.trimIndent())
    withTemporaryRunConfiguration("Nested") {
      configureMarkdown("`Nested`")

      assertThat(findRunMarkers(AllIcons.RunConfigurations.TestState.Run)).isEmpty()
      assertThat(findRunMarkers()).isEmpty()
    }
  }

  @Test
  fun `test code span run marker is not shown for temporary run configuration of outer class`() {
    myFixture.addClass("""
      public class JavaClass {
        static class Nested {
          static void main(String[] args) {}
        }
      }
    """.trimIndent())
    withTemporaryRunConfiguration("JavaClass") {
      configureMarkdown("`JavaClass`")

      assertThat(findRunMarkers(AllIcons.RunConfigurations.TestState.Run)).isEmpty()
      assertThat(findRunMarkers()).isEmpty()
    }
  }

  @Test
  fun `test duplicate code spans on one line produce one Java run action`() {
    addJavaClassWithMainMethod("JavaClass")
    configureMarkdown("`JavaClass` `JavaClass` `JavaClass`")

    val markers = findRunMarkers()
    assertEquals(1, markers.size)
    assertEquals(1, getPopupActionCount(markers))
  }

  @Test
  fun `test different code spans on one line produce separate Java run actions`() {
    addJavaClassWithMainMethod("JavaClass1")
    addJavaClassWithMainMethod("JavaClass2")
    configureMarkdown("`JavaClass1` `JavaClass2`")

    val markers = findRunMarkers()
    assertEquals(1, markers.size)
    assertEquals(2, getPopupActionCount(markers))
  }

  private fun configureMarkdown(text: String) {
    myFixture.configureByText("a.md", text)
    myFixture.checkHighlighting()
  }

  private fun addJavaClassWithMainMethod(name: String) {
    myFixture.addClass("""
      public class $name {
        static void main(String[] args) {}
      }
    """.trimIndent())
  }

  private fun addRunConfiguration() {
    val runManager = RunManager.getInstance(myFixture.project)
    runManager.addConfiguration(
      runManager.createConfiguration("Smoke Tests Dev", ApplicationConfigurationType.getInstance().configurationFactories.single())
    )
  }

  private fun withTemporaryRunConfiguration(name: String, block: () -> Unit) {
    val runManager = RunManager.getInstance(myFixture.project)
    val settings = runManager.createConfiguration(name, ApplicationConfigurationType.getInstance().configurationFactories.single())
    runManager.setTemporaryConfiguration(settings)
    try {
      block()
    }
    finally {
      runManager.removeConfiguration(settings)
    }
  }

  private fun startedExecutor(name: String, type: ConfigurationType): Executor? {
    val project = myFixture.project
    val settings = RunManager.getInstance(project).createConfiguration(name, type.configurationFactories.single())
    val executor = CompletableDeferred<Executor?>()
    ExtensionTestUtil.maskExtensions(RunAnythingProvider.EP_NAME, listOf(object : RunAnythingProviderBase<ItemWrapper<*>>() {
      override fun findMatchingValue(dataContext: DataContext, pattern: String): ItemWrapper<*>? =
        if (pattern == name) ItemWrapper.wrap(project, settings) else null

      override fun getCommand(value: ItemWrapper<*>): String = value.text

      override fun execute(dataContext: DataContext, value: ItemWrapper<*>) {
        executor.complete(RunAnythingAction.EXECUTOR_KEY.getData(dataContext))
      }
    }), disposable)

    assertTrue(CommandRunnerExtension.execute(project, null, true, name, DefaultRunExecutor.getRunExecutorInstance(), RunnerPlace.EDITOR))
    return timeoutRunBlocking { executor.await() }
  }

  private fun findRunMarkers(icon: Icon = AllIcons.RunConfigurations.TestState.Run_run): List<LineMarkerInfo<*>> {
    return getDisplayedLineMarkers(myFixture.editor.document, myFixture.project)
      .filter { it.icon == icon }
  }

  private fun getPopupActionCount(markers: List<LineMarkerInfo<*>>): Int {
    val renderer = markers.single().createGutterRenderer() as GutterIconRenderer
    return (renderer.popupMenuActions as? DefaultActionGroup)?.childActionsOrStubs?.count { it !is Separator } ?: 0
  }
}
