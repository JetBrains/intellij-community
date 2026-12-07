// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.relaxNG

import com.intellij.codeHighlighting.Pass
import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.impl.analysis.XmlUnresolvedReferenceInspection
import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.LocalQuickFixProvider
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.htmlInspections.RequiredAttributesInspection
import com.intellij.javaee.ExternalResourceManagerEx
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.ExpectedHighlightingData
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.runInEdtAndWait
import org.intellij.plugins.relaxNG.inspections.RngDomInspection
import org.intellij.plugins.testUtil.CopyFile
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import java.util.regex.Pattern

/**
 * Creates a [RelaxNgTestFixture] on [codeInsightFixture].
 *
 * The fixture sets the test data path to [RelaxNgTestFixture.getTestDataBasePath] plus [testDataPath], and enables the RELAX NG inspections.
 * When the test name contains "Inspection", it also enables the inspections of [RelaxNgMetaDataContributor].
 * It copies the files of the [CopyFile] annotation of the test method or of the test class to the temp directory.
 *
 * Declare the result as an instance property, so that each test gets its own fixture.
 *
 * @param testDataPath the test data directory, relative to [RelaxNgTestFixture.getTestDataBasePath]
 * @param ignoreUndefinedResource when true, the fixture adds "urn:test:undefined" to the ignored resources for the test
 */
@TestOnly
@JvmOverloads
fun relaxNgFixture(
  codeInsightFixture: TestFixture<CodeInsightTestFixture>,
  testDataPath: String,
  ignoreUndefinedResource: Boolean = true,
): TestFixture<RelaxNgTestFixture> = testFixture("relaxNgFixture") { context ->
  val fixture = codeInsightFixture.init()
  fixture.testDataPath = RelaxNgTestFixture.getTestDataBasePath() + testDataPath

  val inspectionClasses = mutableListOf<Class<out LocalInspectionTool>>(
    RngDomInspection::class.java,
    RequiredAttributesInspection::class.java,
    XmlUnresolvedReferenceInspection::class.java,
  )
  if (context.testName.contains("Inspection")) {
    inspectionClasses += RelaxNgMetaDataContributor.getInspectionClasses()
  }
  fixture.enableInspections(inspectionClasses)

  val disposable = Disposer.newDisposable("relaxNgFixture")
  WriteAction.runAndWait<Throwable> {
    context.findAnnotation(CopyFile::class.java)?.let { copyFiles(it, File(fixture.testDataPath), File(fixture.tempDirPath)) }
    if (ignoreUndefinedResource) {
      ExternalResourceManagerEx.getInstanceEx().addIgnoredResources(listOf("urn:test:undefined"), disposable)
    }
  }
  initialized(RelaxNgTestFixture(fixture)) {
    runInEdtAndWait { Disposer.dispose(disposable) }
  }
}

private fun copyFiles(annotation: CopyFile, root: File, temp: File) {
  for (pattern in annotation.value) {
    val files = ArrayList<File>()
    FileUtil.collectMatchedFiles(root, Pattern.compile(FileUtil.convertAntToRegexp(pattern)), files)

    val target = annotation.target
    if (target.isNotEmpty()) {
      assertEquals(files.size, 1)
      copyFile(files[0], File(temp, FileUtil.getRelativePath(root, File(root, target))!!))
    }
    else {
      for (file in files) {
        copyFile(file, File(temp, FileUtil.getRelativePath(root, file)!!))
      }
    }
  }
}

private fun copyFile(file: File, destFile: File) {
  FileUtil.copy(file, destFile)
  StandardFileSystems.local().refreshAndFindFileByPath(destFile.absolutePath)
}

/**
 * RELAX NG helpers for a JUnit 6 test: the highlighting, the completion, the rename, and the quick fixes.
 *
 * Call a helper off the EDT.
 */
@TestOnly
class RelaxNgTestFixture internal constructor(val fixture: CodeInsightTestFixture) {
  fun doHighlightingTest(name: String) {
    doCustomHighlighting(name, true, false)
  }

  fun doExternalToolHighlighting(name: String) {
    doCustomHighlighting(name, true, true)
  }

  fun doCustomHighlighting(name: String, checkWeakWarnings: Boolean, includeExternalToolPass: Boolean?) {
    fixture.configureByFile(name)
    doCustomHighlighting(checkWeakWarnings, includeExternalToolPass)
  }

  /**
   * Checks the highlighting of the configured file against its markup.
   * When [includeExternalToolPass] is false, the highlighting skips the external tool pass. Otherwise, it runs only the passes that the
   * markup can check.
   */
  fun doCustomHighlighting(checkWeakWarnings: Boolean, includeExternalToolPass: Boolean?) {
    val file = fixture.file
    val doc = fixture.editor.document
    val data = ExpectedHighlightingData(doc, true, checkWeakWarnings, false)
    data.init()
    commitAllDocuments()

    val highlights = doHighlighting(includeExternalToolPass)

    ReadAction.run<Throwable> { data.checkResult(file, highlights, doc.text) }
  }

  private fun doHighlighting(externalToolPass: Boolean?): Collection<HighlightInfo> {
    commitAllDocuments()
    val ignore = if (externalToolPass == null || externalToolPass) {
      intArrayOf(
        Pass.LINE_MARKERS,
        Pass.LOCAL_INSPECTIONS,
        Pass.SLOW_LINE_MARKERS,
        Pass.POPUP_HINTS,
        Pass.UPDATE_ALL,
        Pass.UPDATE_FOLDING,
      )
    }
    else {
      intArrayOf(Pass.EXTERNAL_TOOLS)
    }
    return CodeInsightTestFixtureImpl.instantiateAndRun(fixture.file, fixture.editor, ignore, false)
  }

  private fun commitAllDocuments() {
    runInEdtAndWait { PsiDocumentManager.getInstance(fixture.project).commitAllDocuments() }
  }

  fun doTestCompletion(name: String, ext: String) {
    fixture.testCompletion("$name.$ext", "${name}_after.$ext")
  }

  fun doTestCompletion(before: String, vararg variants: String) {
    fixture.testCompletionVariants(before, *variants)
  }

  fun doTestCompletion(before: String) {
    doTestCompletion(before, "xml")
  }

  fun doTestRename(name: String, ext: String, newName: String) {
    runInEdtAndWait { fixture.testRename("$name.$ext", "${name}_after.$ext", newName) }
  }

  /**
   * Checks that the reference at the caret does not resolve and has one quick fix.
   * Then applies the quick fix and checks the result against the file with the "_after" suffix.
   */
  fun doTestQuickFix(file: String, ext: String) {
    @Suppress("DEPRECATION")
    val psiReference = fixture.getReferenceAtCaretPositionWithAssertion("$file.$ext")
    val project = fixture.project
    val (fixes, problemDescriptor) = ReadAction.compute<_, Throwable> {
      assertNull(psiReference.resolve(), "Reference")
      assertTrue(psiReference is LocalQuickFixProvider, psiReference.javaClass.name + " is not a QuickFixProvider")

      val fixes = (psiReference as LocalQuickFixProvider).quickFixes
      assertTrue(fixes != null && fixes.size == 1, "One action expected")

      fixes!! to InspectionManager.getInstance(project).createProblemDescriptor(psiReference.element, "Foo", fixes,
                                                                               ProblemHighlightType.GENERIC_ERROR_OR_WARNING, true)
    }
    WriteCommandAction.writeCommandAction(project, fixture.file).run<Throwable> { fixes[0].applyFix(project, problemDescriptor) }
    fixture.checkResultByFile("${file}_after.$ext")
  }

  companion object {
    @JvmStatic
    fun getTestDataBasePath(): String = PlatformTestUtil.getCommunityPath() + "/xml/relaxng/testData/"

    @JvmStatic
    fun toAbsolutePath(relativeTestDataPath: String): String =
      FileUtil.toSystemDependentName(getTestDataBasePath() + relativeTestDataPath)
  }
}
