// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.quarantine.execution

import com.intellij.gradle.testFramework.GradleTestVersions
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.gradle.execution.assertCollection
import org.jetbrains.plugins.gradle.execution.gradleRunAnythingProviderFixture
import org.jetbrains.plugins.gradle.execution.not
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource(GradleTestVersions.BASE_GRADLE_VERSION)
class GradleRunAnythingProviderTest(gradleVersion: String) {

  private val importingFixture = gradleImportingFixture(gradleVersion) {
    it.assumeGradleVersion = GradleImportingFixtureOptions.NO_VERSION_CHECK
  }
  private val runAnything by importingFixture.gradleRunAnythingProviderFixture()

  @Test
  fun `test class completion`(): Unit = with(runAnything) {
    createTestJavaClass("ClassA")
    createTestJavaClass("ClassB")
    createTestJavaClass("ClassC")
    createTestJavaClass("ClassD")
    createTestJavaClass("ClassE")
    createTestJavaClass("ClassF")
    createTestJavaClass("ClassG")
    importing.importProject {
      withJavaPlugin()
      withJUnit4()
    }

    val wcCompletions = arrayOf(
      "gradle test --tests *ClassA",
      "gradle test --tests *ClassB",
      "gradle test --tests *ClassC",
      "gradle test --tests *ClassD",
      "gradle test --tests *ClassE",
      "gradle test --tests *ClassF",
      "gradle test --tests *ClassG"
    )
    val wcFqnCompletions = arrayOf(
      "gradle test --tests *.ClassA",
      "gradle test --tests *.ClassB",
      "gradle test --tests *.ClassC",
      "gradle test --tests *.ClassD",
      "gradle test --tests *.ClassE",
      "gradle test --tests *.ClassF",
      "gradle test --tests *.ClassG"
    )
    val fqnCompletions = arrayOf(
      "gradle test --tests org.jetbrains.ClassA",
      "gradle test --tests org.jetbrains.ClassB",
      "gradle test --tests org.jetbrains.ClassC",
      "gradle test --tests org.jetbrains.ClassD",
      "gradle test --tests org.jetbrains.ClassE",
      "gradle test --tests org.jetbrains.ClassF",
      "gradle test --tests org.jetbrains.ClassG"
    )
    withVariantsFor("gradle test ") { assertCollection(it, "gradle test --tests") }
    withVariantsFor("gradle test -") { assertCollection(it, "gradle test --tests") }
    withVariantsFor("gradle test --") { assertCollection(it, "gradle test --tests") }
    withVariantsFor("gradle test --t") { assertCollection(it, "gradle test --tests") }
    withVariantsFor("gradle test --tests ") { assertCollection(it, *wcCompletions) }
    withVariantsFor("gradle test --tests *") { assertCollection(it, *wcCompletions) }
    withVariantsFor("gradle test --tests *.") { assertCollection(it, *wcFqnCompletions) }
    withVariantsFor("gradle test --tests *.Class") { assertCollection(it, *wcFqnCompletions) }
    withVariantsFor("gradle test --tests org.jetbrains.") { assertCollection(it, *fqnCompletions) }
    withVariantsFor("gradle test --tests org.jetbrains.Class") { assertCollection(it, *fqnCompletions) }
  }

  @Test
  fun `test regular project`(): Unit = with(runAnything) {
    withVariantsFor("") {
      assertCollection(it, getGradleOptions(), !getCommonTasks(), !getCommonTasks(":"))
    }
  }

  @Test
  fun `test single project`(): Unit = with(runAnything) {
    importing.importProject {}
    withVariantsFor("") {
      assertCollection(it, getGradleOptions(), getCommonTasks(), getCommonTasks(":"))
    }
    importing.importProject { withTask("my-task") }
    withVariantsFor("") {
      assertCollection(it, getGradleOptions(), getCommonTasks(), getCommonTasks(":"))
      assertCollection(it, "my-task", ":my-task")
    }
    withVariantsFor("wrapper ") {
      assertCollection(it, "wrapper my-task", "wrapper :my-task")
    }
    withVariantsFor("my-task ") {
      assertCollection(it, getGradleOptions("my-task "), getCommonTasks("my-task "), getCommonTasks("my-task :"))
    }
    withVariantsFor(":my-task ") {
      assertCollection(it, getGradleOptions(":my-task "), getCommonTasks(":my-task "), getCommonTasks(":my-task :"))
    }
  }

  @Test
  fun `test multi-module project`(): Unit = with(runAnything) {
    importing.createBuildFile { withTask("taskP") }
    importing.createBuildFile("module") { withTask("taskM") }
    importing.createBuildFile("composite") { withTask("taskC") }
    importing.createBuildFile("composite/module") { withTask("taskCM") }
    importing.createSettingsFile { include("module").includeBuild("composite") }
    importing.createSettingsFile("composite") { include("module") }
    importing.importProject()
    withVariantsFor("") {
      assertCollection(it, getGradleOptions())
      assertCollection(it, getRootProjectTasks(), getRootProjectTasks(":"))
      assertCollection(it, !getRootProjectTasks("module:"), !getRootProjectTasks(":module:"))
      assertCollection(it, !getRootProjectTasks("composite:"), getRootProjectTasks(":composite:"))
      assertCollection(it, !getRootProjectTasks("composite:module:"), !getRootProjectTasks(":composite:module:"))
      assertCollection(it, getCommonTasks(), getCommonTasks(":"))
      assertCollection(it, getCommonTasks("module:"), getCommonTasks(":module:"))
      assertCollection(it, !getCommonTasks("composite:"), getCommonTasks(":composite:"))
      assertCollection(it, !getCommonTasks("composite:module:"), getCommonTasks(":composite:module:"))
      assertCollection(it, "taskP", ":taskP", !"module:taskP", !":module:taskP")
      assertCollection(it, "taskM", !":taskM", "module:taskM", ":module:taskM")
      assertCollection(it, !"taskC", !":taskC", !"module:taskC", !":module:taskC")
      assertCollection(it, !"taskCM", !":taskCM", !"module:taskCM", !":module:taskCM")
      assertCollection(it, !"composite:taskC", ":composite:taskC", !"composite:module:taskC", !":composite:module:taskC")
      assertCollection(it, !"composite:taskCM", !":composite:taskCM", !"composite:module:taskCM", ":composite:module:taskCM")
    }
    withVariantsFor("", "project") {
      assertCollection(it, getGradleOptions())
      assertCollection(it, getRootProjectTasks(), getRootProjectTasks(":"))
      assertCollection(it, !getRootProjectTasks("module:"), !getRootProjectTasks(":module:"))
      assertCollection(it, !getRootProjectTasks("composite:"), getRootProjectTasks(":composite:"))
      assertCollection(it, !getRootProjectTasks("composite:module:"), !getRootProjectTasks(":composite:module:"))
      assertCollection(it, getCommonTasks(), getCommonTasks(":"))
      assertCollection(it, getCommonTasks("module:"), getCommonTasks(":module:"))
      assertCollection(it, !getCommonTasks("composite:"), getCommonTasks(":composite:"))
      assertCollection(it, !getCommonTasks("composite:module:"), getCommonTasks(":composite:module:"))
      assertCollection(it, "taskP", ":taskP", !"module:taskP", !":module:taskP")
      assertCollection(it, "taskM", !":taskM", "module:taskM", ":module:taskM")
      assertCollection(it, !"taskC", !":taskC", !"module:taskC", !":module:taskC")
      assertCollection(it, !"taskCM", !":taskCM", !"module:taskCM", !":module:taskCM")
      assertCollection(it, !"composite:taskC", ":composite:taskC", !"composite:module:taskC", !":composite:module:taskC")
      assertCollection(it, !"composite:taskCM", !":composite:taskCM", !"composite:module:taskCM", ":composite:module:taskCM")
    }
    withVariantsFor("", "project.module") {
      assertCollection(it, getGradleOptions())
      assertCollection(it, !getRootProjectTasks(), getRootProjectTasks(":"))
      assertCollection(it, !getRootProjectTasks("module:"), !getRootProjectTasks(":module:"))
      assertCollection(it, !getRootProjectTasks("composite:"), getRootProjectTasks(":composite:"))
      assertCollection(it, !getRootProjectTasks("composite:module:"), !getRootProjectTasks(":composite:module:"))
      assertCollection(it, getCommonTasks(), getCommonTasks(":"))
      assertCollection(it, !getCommonTasks("module:"), getCommonTasks(":module:"))
      assertCollection(it, !getCommonTasks("composite:"), getCommonTasks(":composite:"))
      assertCollection(it, !getCommonTasks("composite:module:"), getCommonTasks(":composite:module:"))
      assertCollection(it, !"taskP", ":taskP", !"module:taskP", !":module:taskP")
      assertCollection(it, "taskM", !":taskM", !"module:taskM", ":module:taskM")
      assertCollection(it, !"taskC", !":taskC", !"module:taskC", !":module:taskC")
      assertCollection(it, !"taskCM", !":taskCM", !"module:taskCM", !":module:taskCM")
      assertCollection(it, !"composite:taskC", ":composite:taskC", !"composite:module:taskC", !":composite:module:taskC")
      assertCollection(it, !"composite:taskCM", !":composite:taskCM", !"composite:module:taskCM", ":composite:module:taskCM")
    }
    withVariantsFor("", "composite") {
      assertCollection(it, getGradleOptions())
      assertCollection(it, getRootProjectTasks(), getRootProjectTasks(":"))
      assertCollection(it, !getRootProjectTasks("module:"), !getRootProjectTasks(":module:"))
      assertCollection(it, !getRootProjectTasks("composite:"), !getRootProjectTasks(":composite:"))
      assertCollection(it, !getRootProjectTasks("composite:module:"), !getRootProjectTasks(":composite:module:"))
      assertCollection(it, getCommonTasks(), getCommonTasks(":"))
      assertCollection(it, getCommonTasks("module:"), getCommonTasks(":module:"))
      assertCollection(it, !getCommonTasks("composite:"), !getCommonTasks(":composite:"))
      assertCollection(it, !getCommonTasks("composite:module:"), !getCommonTasks(":composite:module:"))
      assertCollection(it, !"taskP", !":taskP", !"module:taskP", !":module:taskP")
      assertCollection(it, !"taskM", !":taskM", !"module:taskM", !":module:taskM")
      assertCollection(it, "taskC", ":taskC", !"module:taskC", !":module:taskC")
      assertCollection(it, "taskCM", !":taskCM", "module:taskCM", ":module:taskCM")
      assertCollection(it, !"composite:taskC", !":composite:taskC", !"composite:module:taskC", !":composite:module:taskC")
      assertCollection(it, !"composite:taskCM", !":composite:taskCM", !"composite:module:taskCM", !":composite:module:taskCM")
    }
    withVariantsFor("", "composite.module") {
      assertCollection(it, getGradleOptions())
      assertCollection(it, !getRootProjectTasks(), getRootProjectTasks(":"))
      assertCollection(it, !getRootProjectTasks("module:"), !getRootProjectTasks(":module:"))
      assertCollection(it, !getRootProjectTasks("composite:"), !getRootProjectTasks(":composite:"))
      assertCollection(it, !getRootProjectTasks("composite:module:"), !getRootProjectTasks(":composite:module:"))
      assertCollection(it, getCommonTasks(), getCommonTasks(":"))
      assertCollection(it, !getCommonTasks("module:"), getCommonTasks(":module:"))
      assertCollection(it, !getCommonTasks("composite:"), !getCommonTasks(":composite:"))
      assertCollection(it, !getCommonTasks("composite:module:"), !getCommonTasks(":composite:module:"))
      assertCollection(it, !"taskP", !":taskP", !"module:taskP", !":module:taskP")
      assertCollection(it, !"taskM", !":taskM", !"module:taskM", !":module:taskM")
      assertCollection(it, !"taskC", ":taskC", !"module:taskC", !":module:taskC")
      assertCollection(it, "taskCM", !":taskCM", !"module:taskCM", ":module:taskCM")
      assertCollection(it, !"composite:taskC", !":composite:taskC", !"composite:module:taskC", !":composite:module:taskC")
      assertCollection(it, !"composite:taskCM", !":composite:taskCM", !"composite:module:taskCM", !":composite:module:taskCM")
    }
  }

  @Test
  fun `test running commands with build options and tasks arguments`(): Unit = with(runAnything) {
    importing.importProject {
      withTask("taskWithArgs", "ArgsTask") {
        call("doLast") {
          call("println", code("myArgs"))
        }
      }
      addPostfix("""
        class ArgsTask extends DefaultTask {
            @Input
            @Option(option = 'my_args', description = '')
            String myArgs
        }
      """.trimIndent())
    }
    executeAndWait("help")
      .assertExecutionTree {
        assertNode("successful") {
          assertNode(":help")
        }
      }

    if (importing.isGradleAtLeast("9.6.0")) {
      executeAndWait("--unknown-option help")
        .assertExecutionTree {
          assertNode("failed") {
            assertNode("Selection failed")
          }
        }
        .assertExecutionTreeNode("Selection failed") {
          assertThat(it).contains("Task '--unknown-option' not found in root project 'project'.")
        }
    } else {
      executeAndWait("--unknown-option help")
        .assertExecutionTree {
          assertNode("failed") {
            assertNode("Task '--unknown-option' not found in root project 'project'.")
          }
        }
    }

    if (importing.isGradleAtLeast("7.0")) {
      executeAndWait("taskWithArgs")
        .assertExecutionTree {
          assertNode("failed") {
            assertNode(":taskWithArgs")
            assertNode("A problem was found with the configuration of task ':taskWithArgs' (type 'ArgsTask').")
          }
        }
    }
    else {
      executeAndWait("taskWithArgs")
        .assertExecutionTree {
          assertNode("failed") {
            assertNode(":taskWithArgs")
            assertNode("No value has been specified for property 'myArgs'")
          }
        }
    }

    // test known build CLI option before tasks and with task quoted argument with apostrophe (')
    // (<build_option> <task> <arg>='<arg_value>')
    executeAndWait("-q taskWithArgs --my_args='test args'")
      .assertExecutionTree {
        assertNode("successful") {
          assertNode(":taskWithArgs")
        }
      }
      .assertExecutionTreeNode("successful") {
        assertThat(it).matches(getExecutionOutputRegexString("taskWithArgs --my_args='test args' -q", "test args"))
      }
      .assertExecutionTreeNode(":taskWithArgs") {
        assertThat(it).isNullOrEmpty() // tasks output routing is not available for quiet mode
      }

    // test known build CLI option before tasks and with task quoted argument with quote (")
    // (<build_option> <task> <arg>="<arg_value>")
    executeAndWait("--info taskWithArgs --my_args=\"test args\"")
      .assertExecutionTree {
        assertNode("successful") {
          assertNode(":taskWithArgs")
        }
      }
      .assertExecutionTreeNode(":taskWithArgs") {
        assertThat(it).matches("""
          |> Task :taskWithArgs
          |Caching disabled for task ':taskWithArgs' because:
          | {2}Build cache is disabled
          |Task ':taskWithArgs' is not up-to-date because:
          | {2}Task has not declared any outputs despite executing actions.
          |test args
          |
          |
        """.trimMargin())
      }

    // test with task argument and known build CLI option after tasks
    // (<task> <arg>=<arg_value> <build_option>)
    executeAndWait("taskWithArgs --my_args=test_args --quiet")
      .assertExecutionTree {
        assertNode("successful") {
          assertNode(":taskWithArgs")
        }
      }
      .assertExecutionTreeNode("successful") {
        assertThat(it).matches(getExecutionOutputRegexString("taskWithArgs --my_args=test_args --quiet", "test_args"))
      }

    // test with task argument and known build CLI option after tasks
    // (<task> <arg> <arg_value> <build_option>)
    executeAndWait("taskWithArgs --my_args test_args --quiet")
      .assertExecutionTree {
        assertNode("successful") {
          assertNode(":taskWithArgs")
        }
      }
      .assertExecutionTreeNode("successful") {
        assertThat(it).matches(getExecutionOutputRegexString("taskWithArgs --my_args test_args --quiet", "test_args"))
      }
  }

  private fun getExecutionOutputRegexString(command: String, args: String): String {
    return """
          |\d+:\d+:\d+(\p{javaSpaceChar}(AM|PM))?: Executing '$command'…
          |
          |(?:Starting Gradle Daemon...
          |Gradle Daemon started in .* ms
          |)?$args
          |\d+:\d+:\d+(\p{javaSpaceChar}(AM|PM))?: Execution finished '$command'.
          |
        """.trimMargin()
  }
}