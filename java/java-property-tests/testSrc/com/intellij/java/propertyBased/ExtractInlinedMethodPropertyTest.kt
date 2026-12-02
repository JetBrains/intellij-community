// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.propertyBased

import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.PsiStatement
import com.intellij.psi.impl.PsiDocumentManagerEx
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.refactoring.extractMethod.newImpl.ExtractMethodService
import com.intellij.refactoring.extractMethod.newImpl.MethodExtractor
import com.intellij.refactoring.inline.InlineMethodHandler
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.CompilerTester
import com.intellij.testFramework.SkipSlowTestLocally
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.propertyBased.MadTestingUtil
import com.intellij.testFramework.propertyBased.RandomActivityInterceptor
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.UiInterceptors
import kotlinx.coroutines.job
import org.jetbrains.jetCheck.Generator
import org.jetbrains.jetCheck.ImperativeCommand
import org.jetbrains.jetCheck.PropertyChecker
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.jetbrains.plugins.groovy.lang.psi.util.isWhiteSpaceOrNewLine
import java.util.concurrent.TimeUnit.SECONDS

@SkipSlowTestLocally
@TestApplication
class ExtractInlinedMethodPropertyTest {
  private val univocity = univocityProjectFixture()
  private val project: Project get() = univocity.get().project
  private val compilerTester: CompilerTester get() = checkNotNull(univocity.get().compilerTester)

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  @BeforeEach
  fun setUp() {
    (PsiDocumentManager.getInstance(project) as PsiDocumentManagerEx).disableBackgroundCommit(testRootDisposable)
    TemplateManagerImpl.setTemplateTesting(testRootDisposable)
  }

  @Test
  fun testInlineExtractMethodCompilation() {
    univocity.get().initCompiler()
    compilerTester.rebuild()

    val fileGenerator = univocity.get().psiJavaFiles()
    runInEdtAndWait {
      PropertyChecker.customized()
        .withIterationCount(30)
        .checkScenarios { inlineExtractMethodCompilation(fileGenerator) }
    }
  }

  private fun inlineExtractMethodCompilation(javaFiles: Generator<PsiJavaFile>) = ImperativeCommand { env ->
    val disposable = Disposer.newDisposable()
    try {
      UiInterceptors.register(RandomActivityInterceptor(env, disposable))
      val file = env.generateValue(javaFiles, null)
      if (compilerTester.make().isNotEmpty()) return@ImperativeCommand

      env.logMessage("Open file in editor: ${file.virtualFile.path}")
      val editor = FileEditorManager.getInstance(project)
                     .openTextEditor(OpenFileDescriptor(project, file.virtualFile), true)
                   ?: return@ImperativeCommand

      val methodCalls = methodCalls(file) ?: return@ImperativeCommand
      val methodCall = env.generateValue(methodCalls, null)
      val method = methodCall.resolveMethod() ?: return@ImperativeCommand
      if (method.isConstructor) return@ImperativeCommand
      if (method.body?.isEmpty != false) return@ImperativeCommand
      val parentStatement = PsiTreeUtil.getParentOfType(methodCall, PsiStatement::class.java) ?: return@ImperativeCommand
      val rangeToExtract = createGreedyMarker(editor.document, parentStatement)

      MadTestingUtil.changeAndRevert(project) {
        val caret = methodCall.methodExpression.textRange.endOffset
        val logicalPosition = editor.offsetToLogicalPosition(caret)
        env.logMessage("Move caret to ${logicalPosition.line + 1}:${logicalPosition.column + 1}")
        editor.caretModel.moveToOffset(caret)

        ignoreRefactoringErrorHints {
          env.logMessage("Inline method call: ${methodCall.text}")
          InlineMethodHandler.performInline(project, editor, method, true)
          PsiDocumentManager.getInstance(project).commitAllDocuments()
          val numberOfMethods = countMethodsInsideFile(file) + 1

          val range = rangeToExtract.textRange
          env.logMessage("Extract inlined lines: ${editor.document.getText(range)}")
          MethodExtractor().doExtract(file, range)
          val extractJob = ExtractMethodService.getInstance(file.project).scope.coroutineContext.job
          val deadline = System.currentTimeMillis() + SECONDS.toMillis(10)
          while (extractJob.children.any() && System.currentTimeMillis() < deadline) {
            // The extractor waits for committed documents, and setUp disables the background commit.
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
          }
          require(numberOfMethods == countMethodsInsideFile(file)) { "Method is not extracted" }
          PsiDocumentManager.getInstance(project).commitAllDocuments()

          univocity.get().checkCompiles(compilerTester.make())
        }
      }
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  private fun ignoreRefactoringErrorHints(runnable: Runnable) {
    try {
      runnable.run()
    }
    catch (_: CommonRefactoringUtil.RefactoringErrorHintException) {
    }
    catch (_: BaseRefactoringProcessor.ConflictsInTestsException) {
    }
  }

  private fun countMethodsInsideFile(file: PsiFile): Int {
    return PsiTreeUtil.findChildrenOfType(file, PsiMethod::class.java).size
  }

  private fun methodCalls(file: PsiFile): Generator<PsiMethodCallExpression>? {
    val methodCalls = PsiTreeUtil
      .findChildrenOfType(file, PsiMethodCallExpression::class.java)
      .filter { PsiTreeUtil.getParentOfType(it, PsiExpression::class.java) == null }
    if (methodCalls.isEmpty()) return null
    return Generator.sampledFrom(methodCalls)
  }

  private fun createGreedyMarker(document: Document, element: PsiElement): RangeMarker {
    val previousSibling = PsiTreeUtil.skipMatching(element, PsiElement::getPrevSibling, PsiElement::isWhiteSpaceOrNewLine)
    val nextSibling = PsiTreeUtil.skipMatching(element, PsiElement::getNextSibling, PsiElement::isWhiteSpaceOrNewLine)
    val start = (previousSibling ?: element.parent.firstChild).textRange.endOffset
    val end = (nextSibling ?: element.parent.lastChild).textRange.startOffset
    val rangeMarker = document.createRangeMarker(start, end)
    rangeMarker.isGreedyToLeft = true
    rangeMarker.isGreedyToRight = true
    return rangeMarker
  }
}