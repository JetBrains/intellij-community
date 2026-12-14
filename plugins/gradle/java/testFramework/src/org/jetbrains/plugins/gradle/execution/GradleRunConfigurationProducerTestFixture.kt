// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleRunConfigurationProducerFixtures")

package org.jetbrains.plugins.gradle.execution

import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.ConfigurationFromContextImpl
import com.intellij.gradle.java.groovy.execution.GradleGroovyRunnerUtil
import com.intellij.gradle.java.groovy.execution.GradleGroovyScriptRunConfigurationProducer
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.openapi.actionSystem.LangDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.util.Ref
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.assertj.core.api.Assertions
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.gradle.execution.test.runner.GradleTestRunConfigurationProducer
import org.jetbrains.plugins.gradle.execution.test.runner.PatternGradleConfigurationProducer
import org.jetbrains.plugins.gradle.service.execution.GradleRunConfiguration
import org.jetbrains.plugins.gradle.util.runReadActionAndWait
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Adds the helpers of the JUnit 4 `GradleRunConfigurationProducerTestCase` and `GradleGroovyScriptRunConfigurationProducerTestCase`.
 * These bases had no setup of their own.
 */
@TestOnly
fun TestFixture<GradleImportingTestFixture>.gradleRunConfigurationProducerFixture(): TestFixture<GradleRunConfigurationProducerTestFixture> =
  testFixture("gradleRunConfigurationProducerFixture") {
    val importing = this@gradleRunConfigurationProducerFixture.init()
    initialized(GradleRunConfigurationProducerTestFixture(importing)) { }
  }

/**
 * Replaces the members of `GradleRunConfigurationProducerTestCase` and `GradleGroovyScriptRunConfigurationProducerTestCase`.
 */
open class GradleRunConfigurationProducerTestFixture internal constructor(val importing: GradleImportingTestFixture) {

  inline fun <reified P : GradleRunConfigurationProducer> verifyRunConfigurationProducer(
    expectedSettings: String,
    vararg elements: PsiElement,
    noinline configureProducer: P.() -> Unit = {},
  ): Unit = verifyRunConfigurationProducer(expectedSettings, { getContextByLocation(*elements) }, configureProducer)

  inline fun <reified P : GradleRunConfigurationProducer> verifyRunConfigurationProducer(
    expectedSettings: String,
    noinline context: () -> ConfigurationContext,
    noinline configureProducer: P.() -> Unit = {},
  ): Unit = runReadActionAndWait {
    val resContext = context()
    val configurationFromContext = getConfigurationFromContext(resContext)
    val producer = configurationFromContext.configurationProducer as P
    producer.configureProducer()
    val configuration = configurationFromContext.configuration as GradleRunConfiguration
    if (producer is GradleTestRunConfigurationProducer) {
      assertTrue(configuration.isRunAsTest, "Configuration created from context must force test re-execution")
    }
    assertTrue(producer.setupConfigurationFromContext(configuration, resContext, Ref(resContext.psiLocation)),
               "Configuration can be setup by producer from his context")
    if (producer !is PatternGradleConfigurationProducer) {
      assertTrue(producer.isConfigurationFromContext(configuration, resContext),
                 "Producer have to identify configuration that was created by him")
    }
    producer.onFirstRun(configurationFromContext, resContext, Runnable {})
    assertEquals(expectedSettings, configuration.settings.toString())
  }

  fun getContextByLocation(vararg elements: PsiElement): ConfigurationContext {
    assertTrue(elements.isNotEmpty())
    return object : ConfigurationContext(elements[0]) {
      override fun getDataContext() = SimpleDataContext.getSimpleContext(LangDataKeys.PSI_ELEMENT_ARRAY, elements, super.getDataContext())
      override fun containsMultipleSelection() = elements.size > 1
    }
  }

  fun getConfigurationFromContext(context: ConfigurationContext): ConfigurationFromContextImpl {
    val fromContexts = context.configurationsFromContext
    val fromContext = fromContexts?.firstOrNull()
    assertNotNull(fromContext, "Gradle configuration from context not found")
    return fromContext as ConfigurationFromContextImpl
  }

  // GradleGroovyScriptRunConfigurationProducerTestCase

  class TaskData(
    val name: String,
    val nameElement: LeafPsiElement,
  )

  data class DeclarationWithMethod(
    val methodCall: String,
    val taskName: String,
  )

  fun getTaskData(buildScriptFile: VirtualFile): Map<String, TaskData> = runReadActionAndWait {
    val psiManager = PsiManager.getInstance(importing.project)
    val psiFile = psiManager.findFile(buildScriptFile)!!
    val leafs = PsiTreeUtil.findChildrenOfType(psiFile, LeafPsiElement::class.java)
    leafs.mapNotNull { leaf ->
      val taskName = GradleGroovyRunnerUtil.getTaskNameIfContains(leaf)
      taskName?.let { TaskData(it, leaf) }
    }.associateBy(TaskData::name)
  }

  fun assertAllTasksHaveConfiguration(expectedTaskNames: Set<String>, taskDataMap: Map<String, TaskData>) {
    Assertions.assertThat(taskDataMap.keys)
      .describedAs("The set of task names extracted from build script is different to expected")
      .containsExactlyInAnyOrderElementsOf(expectedTaskNames)
    for (taskName in expectedTaskNames) {
      val task = taskDataMap[taskName]!!
      verifyRunConfigurationProducer<GradleGroovyScriptRunConfigurationProducer>(expectedSettings = task.name, task.nameElement)
    }
  }
}
