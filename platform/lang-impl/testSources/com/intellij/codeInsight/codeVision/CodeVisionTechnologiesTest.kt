// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.codeVision

import com.intellij.codeInsight.codeVision.ui.model.TextCodeVisionEntry
import com.intellij.codeInsight.codeVision.settings.CodeVisionInlaySettingProvider
import com.intellij.codeInsight.hints.OneModuleTechnologyFilter
import com.intellij.lang.Language
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.history.EditorHistoryManager
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.refactoring.RefactoringCodeVisionSupport
import com.intellij.util.ArrayUtilRt
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.registerOrReplaceServiceInstance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

/** The code vision host shows the lenses of the providers that apply to the project of the editor, see [TechnologyFilter]. */
@TestApplication
internal class CodeVisionTechnologiesTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val project by projectFixture
    private val psiFileFixture = projectFixture.moduleFixture().sourceRootFixture().psiFileFixture("test.txt", "some text")
    private val psiFile by psiFileFixture
  }

  private val providerModule = DefaultPluginDescriptor(PluginId.getId("technology.code.vision"), javaClass.classLoader)

  @Test
  fun `the host removes the lenses of a provider of a module that does not apply to the project`(@TestDisposable disposable: Disposable) {
    timeoutRunBlocking(60.seconds) {
      Registry.get("editor.codeVision.new").setValue(true, disposable)
      CodeVisionProvider.providersExtensionPoint.point.registerExtension(MarkingCodeVisionProvider(), providerModule, disposable)
      val filter = OneModuleTechnologyFilter(project, providerModule)
      ApplicationManager.getApplication().registerOrReplaceServiceInstance(TechnologyFilter::class.java, filter, disposable)
      AppCodeVisionInitializationHost.getInstance().runForProjectIfNotInitialized(project)
      val fileEditorManager = FileEditorManager.getInstance(project)
      val editor = withContext(Dispatchers.EDT) {
        // the host collected its providers before the registration
        project.service<CodeVisionHost>().recollectAndRearrangeProviders()
        fileEditorManager.openFile(psiFile.virtualFile, true).filterIsInstance<TextEditor>().single().editor
      }
      try {
        awaitLens(editor, present = true)

        changeApplicable(filter, false)
        assertThat(project.service<CodeVisionHost>().providers.map { it.id }).doesNotContain(MARKING_PROVIDER_ID)
        awaitLens(editor, present = false)

        changeApplicable(filter, true)
        awaitLens(editor, present = true)
      }
      finally {
        withContext(Dispatchers.EDT) {
          fileEditorManager.closeFile(psiFile.virtualFile)
          EditorHistoryManager.getInstance(project).removeFile(psiFile.virtualFile)
        }
      }
    }
  }

  @Test
  fun `the settings page skips a provider of a module that does not apply to the project`(@TestDisposable disposable: Disposable) {
    timeoutRunBlocking(60.seconds) {
      Registry.get("editor.codeVision.new").setValue(true, disposable)
      CodeVisionProvider.providersExtensionPoint.point.registerExtension(MarkingCodeVisionProvider(), providerModule, disposable)
      val filter = OneModuleTechnologyFilter(project, providerModule)
      ApplicationManager.getApplication().registerOrReplaceServiceInstance(TechnologyFilter::class.java, filter, disposable)
      val settingProvider = CodeVisionInlaySettingProvider()

      assertThat(settingProvider.createModels(project, Language.ANY).map { it.id }).contains(MARKING_PROVIDER_ID)

      filter.changeApplicable(false)
      assertThat(settingProvider.createModels(project, Language.ANY).map { it.id }).doesNotContain(MARKING_PROVIDER_ID)
    }
  }

  @Test
  fun `the refactoring lenses skip a support of a module that does not apply to the project`(@TestDisposable disposable: Disposable) {
    timeoutRunBlocking(60.seconds) {
      RefactoringCodeVisionSupport.EP_NAME.point.registerExtension(PlainTextRefactoringCodeVisionSupport(), providerModule, disposable)
      val filter = OneModuleTechnologyFilter(project, providerModule)
      ApplicationManager.getApplication().registerOrReplaceServiceInstance(TechnologyFilter::class.java, filter, disposable)
      val fileType = PlainTextFileType.INSTANCE

      assertThat(RefactoringCodeVisionSupport.isRenameCodeVisionEnabled(fileType, project)).isTrue()
      assertThat(RefactoringCodeVisionSupport.isChangeSignatureCodeVisionEnabled(fileType, project)).isTrue()

      filter.changeApplicable(false)
      assertThat(RefactoringCodeVisionSupport.isRenameCodeVisionEnabled(fileType, project)).isFalse()
      assertThat(RefactoringCodeVisionSupport.isChangeSignatureCodeVisionEnabled(fileType, project)).isFalse()
    }
  }

  /** Changes the tech of the project, then waits for the refresh that the listener queues on the EDT. */
  private suspend fun changeApplicable(filter: OneModuleTechnologyFilter, value: Boolean) {
    filter.changeApplicable(value)
    withContext(Dispatchers.EDT) {
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }
  }

  /** Runs the highlighting passes, which fill the lenses of the daemon-bound providers, then waits for the lens of the test provider. */
  private suspend fun awaitLens(editor: Editor, present: Boolean) {
    withContext(Dispatchers.EDT) {
      CodeInsightTestFixtureImpl.instantiateAndRun(psiFile, editor, ArrayUtilRt.EMPTY_INT_ARRAY, false, false)
      while (editor.lensContext?.hasProviderCodeVision(MARKING_PROVIDER_ID) != present) {
        delay(10)
      }
    }
  }
}

private const val MARKING_PROVIDER_ID = "technology.code.vision.marking"

/** Adds a lens to the start of each file. */
private class MarkingCodeVisionProvider : TestCodeVisionProvider() {
  override val id: String
    get() = MARKING_PROVIDER_ID

  override fun computeCodeVision(editor: Editor, uiData: Unit): CodeVisionState {
    return CodeVisionState.Ready(listOf(TextRange(0, 4) to TextCodeVisionEntry("marking", id)))
  }
}

/** Turns on the refactoring lenses in plain text files. */
private class PlainTextRefactoringCodeVisionSupport : RefactoringCodeVisionSupport() {
  override fun supportsRename(fileType: FileType): Boolean = fileType == PlainTextFileType.INSTANCE

  override fun supportsChangeSignature(fileType: FileType): Boolean = fileType == PlainTextFileType.INSTANCE
}
