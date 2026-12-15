// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeInsight.gradle

import com.intellij.codeHighlighting.Pass
import com.intellij.codeInsight.EditorInfo
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerEx
import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.impl.HighlightInfoType
import com.intellij.codeInsight.daemon.impl.LineMarkersPass.getDisplayedLineMarkers
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileFilter
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.testFramework.ExpectedHighlightingData
import com.intellij.testFramework.FileTreeAccessFilter
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.TagsTestDataUtil
import org.jetbrains.kotlin.idea.test.TagsTestDataUtil.TagInfo
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File

/**
 * Checks the highlighting and the line markers of an editor against the markup in its test data file.
 * It does the highlighting check of `DaemonAnalyzerTestCase` on a project that another fixture opens.
 * The expected text holds the line markers and the highlighting together, and [sanitizer] cleans the actual text before the compare.
 */
abstract class GradleDaemonAnalyzer(
    val testLineMarkers: Boolean,
    val checkWarnings: Boolean,
    val checkInfos: Boolean,
    private val rootDisposable: Disposable,
    private val sanitizer: (String) -> String = { it }
) {
    private val virtualFileFilter = FileTreeAccessFilter()

    fun checkHighlighting(project: Project, editor: Editor) {
        runInEdtAndWait {
            val psiFile = checkNotNull(PsiDocumentManager.getInstance(project).getPsiFile(editor.document)) {
                "No PSI file for the document of $editor"
            }
            val data = ExpectedHighlightingData(editor.document, checkWarnings, false, checkInfos)
            data.init()
            PsiDocumentManager.getInstance(project).commitAllDocuments()

            // The highlighting fails when it loads the tree of a Java file, as in DaemonAnalyzerTestCase
            PsiManagerEx.getInstanceEx(project).setAssertOnFileLoadingFilter(virtualFileFilter, rootDisposable)
            try {
                val infos = doHighlighting(project, psiFile, editor)
                val text = editor.document.text
                performGenericHighlightingAndLineMarkersChecks(project, psiFile, infos, text)
                performAdditionalChecksAfterHighlighting(editor)
            } finally {
                PsiManagerEx.getInstanceEx(project).setAssertOnFileLoadingFilter(VirtualFileFilter.NONE, rootDisposable)
            }
        }
    }

    private fun doHighlighting(project: Project, psiFile: PsiFile, editor: Editor): List<HighlightInfo> {
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        val toIgnore = if (testLineMarkers) intArrayOf() else intArrayOf(Pass.LINE_MARKERS, Pass.SLOW_LINE_MARKERS)
        val infos = CodeInsightTestFixtureImpl.instantiateAndRun(psiFile, editor, toIgnore, false, true)
        val document = checkNotNull(PsiDocumentManager.getInstance(project).getDocument(psiFile))
        DaemonCodeAnalyzerEx.getInstanceEx(project).fileStatusMap.assertAllDirtyScopesAreNull(document)
        return infos
    }

    // The check of DaemonAnalyzerTestCase has a few flaws:
    // - overlapping line markers lead to crash in 193 (fixed in later versions)
    // - it checks line markers and rest of highlighting *separately*, which means that we can't put both in
    //   expected test data
    // - no API to sanitize error descriptions (in particular, we have to remove endlines in diagnostic messages,
    //   otherwise parser in testdata goes completely insane)
    private fun performGenericHighlightingAndLineMarkersChecks(
        project: Project,
        psiFile: PsiFile,
        infos: Collection<HighlightInfo>,
        text: String,
    ) {
        val lineMarkersTags: List<TagInfo<*>> = if (testLineMarkers) {
            val document = checkNotNull(PsiDocumentManager.getInstance(project).getDocument(psiFile))
            TagsTestDataUtil.toLineMarkerTagPoints(
                getDisplayedLineMarkers(document, project),
                /* withDescription = */ true
            )
        } else {
            emptyList()
        }

        val filteredHighlights = infos.filterNot {
            (it.severity == HighlightSeverity.INFORMATION || it.severity == HighlightInfoType.SYMBOL_TYPE_SEVERITY) && !checkInfos ||
             it.severity == HighlightSeverity.WARNING && !checkWarnings
        }
        val highlightsTags: List<TagInfo<*>> = TagsTestDataUtil.toHighlightTagPoints(filteredHighlights)

        val allTags = lineMarkersTags + highlightsTags
        val actualTextWithTags = TagsTestDataUtil.insertTagsInText(allTags, text) { renderAdditionalAttributeForTag(it) }

        val physicalFileWithExpectedTestData = psiFile.testDataFileByUserData
        KotlinTestUtils.assertEqualsToFile(physicalFileWithExpectedTestData, actualTextWithTags, sanitizer)
    }

    protected open fun performAdditionalChecksAfterHighlighting(editor: Editor) {}

    protected open fun renderAdditionalAttributeForTag(tag: TagInfo<*>): String? = null
}

fun checkFiles(
    files: List<VirtualFile>,
    project: Project,
    analyzer: GradleDaemonAnalyzer
) {
    var atLeastOneFile = false

    // We have to first load all files into the project and only then start
    // highlighting, otherwise cross-file references might not work
    val editors = files.map { file ->
        atLeastOneFile = true

        val originalText = VfsUtil.loadText(file)
        val textWithoutTags = textWithoutTags(originalText)

        configureEditorByExistingFile(file, project, textWithoutTags)
    }

    try {
        editors.forEach {
            analyzer.checkHighlighting(project, it)
        }
    } finally {
        files.forEach {
            runInEdtAndWait {
                FileEditorManager.getInstance(project).closeFile(it)
            }
        }
    }

    assertTrue(atLeastOneFile)
}

@ApiStatus.Internal
fun textWithoutTags(text: String): String {
    val regex = "</?(error|warning|lineMarker).*?>".toRegex()
    return regex.replace(text, "")
}

private fun createEditor(file: VirtualFile, project: Project): Editor {
    val instance = FileEditorManager.getInstance(project)
    PsiDocumentManager.getInstance(project).commitAllDocuments()
    val editor = instance.openTextEditor(OpenFileDescriptor(project, file, 0), false)
    (editor as EditorImpl).setCaretActive()
    PsiDocumentManager.getInstance(project).commitAllDocuments()
    DaemonCodeAnalyzerEx.getInstanceEx(project).restart("GradleDaemonAnalyzerKt.createEditor");
    return editor
}

internal fun configureEditorByExistingFile(
    virtualFile: VirtualFile,
    project: Project,
    contentToSet: String
): Editor {
    var result: Editor? = null
    runInEdtAndWait {
        val editor = createEditor(virtualFile, project)
        val document = editor.document
        val editorInfo = EditorInfo(document.text)
        ApplicationManager.getApplication().runWriteAction {
            if (document.text != contentToSet) {
                document.setText(contentToSet)
            }

            editorInfo.applyToEditor(editor)
        }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        result = editor
    }
    return result!!
}

/**
 * Returns original physical file with expected test data, i.e. something like 'kotlin/idea/testData/gradle/runConfigurations/myTest/Foo.kt'
 *
 * Note that it's different from physical file used in project during test run (which is usually a copy in temporary folder)
 *
 * All inheritors of GradleImportingTestCase should normally have PsiFiles with properly attached UserData to them
 * (see [org.jetbrains.kotlin.idea.codeInsight.gradle.KotlinGradleImportingTestCase.configureByFiles])
 */
internal val VirtualFile.testDataFileByUserData: File
    get() {
        val physicalFileWithExpectedTestData = File(this.getUserData(VfsTestUtil.TEST_DATA_FILE_PATH)!!)
        assertTrue(
            physicalFileWithExpectedTestData.exists(),
            "Can't find file with expected test data by absolute path ${physicalFileWithExpectedTestData.absolutePath}"
        )
        return physicalFileWithExpectedTestData
    }

internal val PsiFile.testDataFileByUserData: File
    get() = virtualFile.testDataFileByUserData
