// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.execution.GradleRunConfigurationProducerTestFixture.DeclarationWithMethod
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleGroovyScriptRunConfigurationProducerTest(gradleVersion: String) {

  private val importingFixture = gradleImportingFixture(gradleVersion)
  private val importing by importingFixture
  private val producer by importingFixture.gradleRunConfigurationProducerFixture()

  @Test
  fun `test base task declarations`() {
    val declaredWithMethods = listOf(
      DeclarationWithMethod(methodCall = "tasks.create", taskName = "nameTasksCreate"),
      DeclarationWithMethod(methodCall = "getTasks().create", taskName = "nameGetTasksCreate"),
      DeclarationWithMethod(methodCall = "project.tasks.create", taskName = "nameProjectTasksCreate"),
      DeclarationWithMethod(methodCall = "getProject().getTasks().create", taskName = "nameGetProjectGetTasksCreate"),
      DeclarationWithMethod(methodCall = "myTasks.create", taskName = "nameMyTasksCreate"),

      DeclarationWithMethod(methodCall = "project.task", taskName = "nameProjectTask"),
      DeclarationWithMethod(methodCall = "getProject().task", taskName = "nameGetProjectTask"),
      DeclarationWithMethod(methodCall = "myProject.task", taskName = "nameMyProjectTask"),
    )

    val taskNameNoParentheses = "nameTaskNoParentheses"
    val buildFile = importing.createBuildFile {
      withPostfix {
        code("def myProject = getProject()")
        code("def myTasks = myProject.getTasks()")
        for ((methodCall, taskName) in declaredWithMethods) {
          call(methodCall, taskName) {
            call("doFirst") {
              call("println", "$taskName task created with $methodCall")
            }
          }
        }
        call("task $taskNameNoParentheses") {
          call("doFirst") {
            call("println('$taskNameNoParentheses task created as task taskName')")
          }
        }
      }
    }
    importing.importProject()

    val expectedTaskNames = declaredWithMethods
      .map(DeclarationWithMethod::taskName)
      .toMutableSet()
      .apply { add(taskNameNoParentheses) }
    val taskDataMap = producer.getTaskData(buildFile)
    producer.assertAllTasksHaveConfiguration(expectedTaskNames, taskDataMap)
  }

  @Test
  fun `test tasks registering`() {
    val declaredWithMethods = listOf(
      DeclarationWithMethod(methodCall = "tasks.register", taskName = "nameTasksRegister"),
      DeclarationWithMethod(methodCall = "getTasks().register", taskName = "nameGetTasksRegister"),
      DeclarationWithMethod(methodCall = "project.tasks.register", taskName = "nameProjectTasksRegister"),
      DeclarationWithMethod(methodCall = "myProject.getTasks().register", taskName = "nameVarProjectGetTasksRegister"),
      DeclarationWithMethod(methodCall = "myTasks.register", taskName = "nameVarTasksRegister"),
    )

    val buildFile = importing.createBuildFile {
      withPostfix {
        code("def myProject = getProject()")
        code("def myTasks = myProject.getTasks()")
        for ((methodCall, taskName) in declaredWithMethods) {
          call(methodCall, taskName) {
            call("doFirst") {
              call("println", "$taskName task created with $methodCall")
            }
          }
        }
      }
    }
    importing.importProject()
    val taskDataMap = producer.getTaskData(buildFile)
    val expectedTaskNames = declaredWithMethods.map(DeclarationWithMethod::taskName).toSet()
    producer.assertAllTasksHaveConfiguration(expectedTaskNames, taskDataMap)
  }

  @Test
  fun `test tasks named`() {
    val declaredWithMethods = listOf(
      DeclarationWithMethod(methodCall = "tasks.named", taskName = "taskForNamed"),
      DeclarationWithMethod(methodCall = "getTasks().named", taskName = "taskForNamed"),
      DeclarationWithMethod(methodCall = "project.tasks.named", taskName = "taskForNamed"),
      DeclarationWithMethod(methodCall = "myProject.getTasks().named", taskName = "taskForNamed"),
      DeclarationWithMethod(methodCall = "myTasks.named", taskName = "taskForNamed"),
    )

    val buildFile = importing.createBuildFile {
      withPostfix {
        code("def myProject = getProject()")
        code("def myTasks = myProject.getTasks()")
        withTask("taskForNamed")
        for ((methodCall, taskName) in declaredWithMethods) {
          call(methodCall, taskName) {
            call("doFirst") {
              call("println", "$taskName task configured with $methodCall")
            }
          }
        }
      }
    }
    importing.importProject()
    val taskDataMap = producer.getTaskData(buildFile)
    val expectedTaskNames = declaredWithMethods.map(DeclarationWithMethod::taskName).toSet()
    producer.assertAllTasksHaveConfiguration(expectedTaskNames, taskDataMap)
  }
}