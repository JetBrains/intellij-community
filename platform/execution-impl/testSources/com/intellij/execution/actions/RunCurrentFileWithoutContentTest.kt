// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.actions

import com.intellij.execution.ExecutionBundle
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.UnknownConfigurationType
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.Ref
import com.intellij.openapi.vfs.VirtualFileWithoutContent
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@RegistryKey(key = "run.current.file.item.in.run.configurations.combobox", value = "true")
class RunCurrentFileWithoutContentTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private val project get() = myFixture.project
  private val producer = CountingProducer()

  @TestDisposable
  lateinit var disposable: Disposable

  @BeforeEach
  fun setUp() {
    RunConfigurationProducer.EP_NAME.point.registerExtension(producer, disposable)
  }

  @Test
  fun testFileWithoutContentIsNotRunnableAndAsksNoProducer(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      myFixture.openFileInEditor(object : LightVirtualFile("tab", "text"), VirtualFileWithoutContent {})
    }

    assertNotRunnable(update())
    assertEquals(0, producer.askCount)
  }

  @Test
  fun testPsiOfFileWithoutContentGivesNoRunConfigurations() {
    val file = object : LightVirtualFile("tab", "text"), VirtualFileWithoutContent {}
    val psiFile = runReadAction { PsiManager.getInstance(project).findFile(file) }!!

    assertThat(runReadAction { ExecutorAction.getRunConfigsForCurrentFile(psiFile, true) }).isEmpty()
    assertEquals(0, producer.askCount)
  }

  @Test
  fun testFileWithContentAsksProducer() {
    myFixture.configureByText("README.txt", "text")

    assertNotRunnable(update())
    assertEquals(1, producer.askCount)
  }

  private fun update(): Presentation {
    val action = object : ExecutorAction(DefaultRunExecutor.getRunExecutorInstance()) {}
    val event = TestActionEvent.createTestEvent(action, SimpleDataContext.getProjectContext(project))
    runReadAction { action.update(event) }
    return event.presentation
  }

  private fun assertNotRunnable(presentation: Presentation) {
    assertFalse(presentation.isEnabled)
    assertEquals(ExecutionBundle.message("run.button.on.toolbar.tooltip.current.file.not.runnable"), presentation.text)
    assertSame(DefaultRunExecutor.getRunExecutorInstance().icon, presentation.icon)
  }

  private class CountingProducer : LazyRunConfigurationProducer<RunConfiguration>() {
    var askCount: Int = 0

    override fun getConfigurationFactory(): ConfigurationFactory = UnknownConfigurationType.getInstance().configurationFactories.single()

    override fun setupConfigurationFromContext(
      configuration: RunConfiguration,
      context: ConfigurationContext,
      sourceElement: Ref<PsiElement>,
    ): Boolean {
      askCount++
      return false
    }

    override fun isConfigurationFromContext(configuration: RunConfiguration, context: ConfigurationContext): Boolean = false
  }
}
