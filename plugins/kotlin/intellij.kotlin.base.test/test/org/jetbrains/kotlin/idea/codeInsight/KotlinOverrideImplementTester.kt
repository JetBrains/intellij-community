// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight

import com.intellij.codeInsight.generation.ClassMember
import com.intellij.codeInsight.generation.MemberChooserObjectBase
import com.intellij.codeInsight.generation.OverrideImplementUtil
import com.intellij.codeInsight.generation.PsiMethodMember
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClassOwner
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiSubstitutor
import com.intellij.psi.impl.source.PostprocessReformattingAspect
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import com.intellij.ui.SimpleTextAttributes
import com.intellij.util.SmartList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.core.overrideImplement.AbstractGenerateMembersHandler
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.dumpErrorLines
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.idea.util.application.executeCommand
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import java.awt.Color
import java.io.File
import java.nio.charset.StandardCharsets
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the override and implement members tests on [fixture], with the handlers and the member names of [mixIn].
 *
 * The test file is `<test name>.kt`, or the directory `<test name>` with the file `foo/Impl.kt`, in the test data path of [fixture].
 * The test checks the members of the chooser against the `// MEMBER:` and `// MEMBER_K2:` directives of the test file.
 * Then it generates the members and compares the file with the `.kt.after` file. The errors of the file go to its first lines.
 * With the `IGNORE_K2` directive in the `.kt.after` file, the test does not check the result.
 *
 * [targetClass] gets the class at the caret and returns the class to generate the members in. It runs in a read action.
 * The PSI reads run in read actions. The member collection, the member generation and the result check run on the EDT.
 */
@TestOnly
class KotlinOverrideImplementTester<T : ClassMember>(
    private val fixture: LightJavaCodeInsightTestFixture,
    private val mixIn: OverrideImplementTestMixIn<T>,
    private val targetClass: (KtClassOrObject) -> KtClassOrObject = { it },
) {
    private val testName: String
        get() = fixture.getTestName(true)

    fun doImplementFileTest(memberToOverride: String? = null) {
        doFileTest(mixIn.createImplementMembersHandler(), memberToOverride)
    }

    fun doOverrideFileTest(memberToOverride: String? = null) {
        doFileTest(mixIn.createOverrideMembersHandler(), memberToOverride)
    }

    fun doMultiImplementFileTest() {
        doMultiFileTest(mixIn.createImplementMembersHandler())
    }

    fun doMultiOverrideFileTest() {
        doMultiFileTest(mixIn.createOverrideMembersHandler())
    }

    fun doImplementDirectoryTest(memberToOverride: String? = null) {
        doDirectoryTest(mixIn.createImplementMembersHandler(), memberToOverride)
    }

    fun doOverrideDirectoryTest(memberToImplement: String? = null) {
        doDirectoryTest(mixIn.createOverrideMembersHandler(), memberToImplement)
    }

    fun doMultiImplementDirectoryTest() {
        doMultiDirectoryTest(mixIn.createImplementMembersHandler())
    }

    fun doMultiOverrideDirectoryTest() {
        doMultiDirectoryTest(mixIn.createOverrideMembersHandler())
    }

    /**
     * Copies the directory `<test name>` to the project, implements the method [methodName] of the class [className]
     * in `foo/JavaClass.java`, and compares the file with `foo/JavaClass.java.after`.
     */
    fun doImplementJavaDirectoryTest(className: String, methodName: String) {
        fixture.copyDirectoryToProject(testName, "")
        fixture.configureFromTempProjectFile("foo/JavaClass.java")

        val project = fixture.project

        val method = runReadAction {
            val aClass = JavaPsiFacade.getInstance(project).findClass(className, GlobalSearchScope.allScope(project))
                ?: error("Can't find class: $className")

            aClass.findMethodsByName(methodName, false)[0]
                ?: error("Can't find method '$methodName' in class $className")
        }

        generateImplementation(method)

        fixture.checkResultByFile("$testName/foo/JavaClass.java.after")
    }

    private fun doFileTest(handler: AbstractGenerateMembersHandler<T>, memberToOverride: String? = null) {
        fixture.configureByFile("$testName.kt")

        val fileText = runReadAction { fixture.file.text }
        withCustomCompilerOptions(fileText, fixture.project, fixture.module) {
            val fileNameWithoutExtension = testName
            doOverrideImplement(handler, memberToOverride, fileNameWithoutExtension)
            checkResultByFile(fileNameWithoutExtension)
        }
    }

    private fun doMultiFileTest(handler: AbstractGenerateMembersHandler<T>) {
        fixture.configureByFile("$testName.kt")

        val fileNameWithoutExtension = testName
        doMultiOverrideImplement(handler, fileNameWithoutExtension)
        checkResultByFile(fileNameWithoutExtension)
    }

    private fun doDirectoryTest(handler: AbstractGenerateMembersHandler<T>, memberToOverride: String? = null) {
        val testName = testName
        fixture.copyDirectoryToProject(testName, "")
        fixture.configureFromTempProjectFile("foo/Impl.kt")

        val filePathWithoutExtension = "$testName/foo/Impl"
        doOverrideImplement(handler, memberToOverride, filePathWithoutExtension)
        val editorFileName = runOnEdt { FileEditorManager.getInstance(fixture.project).currentFile?.nameWithoutExtension } ?: "Impl"
        checkResultByFile("$testName/foo/$editorFileName")
    }

    private fun doMultiDirectoryTest(handler: AbstractGenerateMembersHandler<T>) {
        fixture.copyDirectoryToProject(testName, "")
        fixture.configureFromTempProjectFile("foo/Impl.kt")

        val filePathWithoutExtension = "$testName/foo/Impl"
        doMultiOverrideImplement(handler, filePathWithoutExtension)
        checkResultByFile(filePathWithoutExtension)
    }

    private fun classAtCaret(): KtClassOrObject = runReadAction {
        val elementAtCaret = fixture.file.findElementAt(fixture.editor.caretModel.offset)
        PsiTreeUtil.getParentOfType(elementAtCaret, KtClassOrObject::class.java)
            ?: error("Caret should be inside class or object")
    }

    private fun doOverrideImplement(
        handler: AbstractGenerateMembersHandler<T>,
        memberToOverride: String?,
        fileNameWithoutExtension: String,
    ) {
        val classOrObject = runReadAction { targetClass(classAtCaret()) }
        val objects = collectAndCheckChooserObjects(fileNameWithoutExtension, handler, classOrObject)

        val singleToOverride = runReadAction {
            if (memberToOverride == null) {
                val filtered = objects.filter { !mixIn.isMemberOfAny(classOrObject, it) }
                assertEquals(1, filtered.size, "Invalid number of available chooserObjects for override")
                filtered.single()
            } else {
                objects.single { chooserObject ->
                    mixIn.getMemberName(classOrObject, chooserObject) == memberToOverride
                }
            }
        }

        performGenerateCommand(handler, classOrObject, listOf(singleToOverride))
    }

    private fun doMultiOverrideImplement(handler: AbstractGenerateMembersHandler<T>, fileNameWithoutExtension: String) {
        if (InTextDirectivesUtils.isDirectiveDefined(runReadAction { fixture.file.text }, IgnoreTests.DIRECTIVES.IGNORE_K2)) {
            return
        }
        val classOrObject = classAtCaret()

        val chooserObjects = collectAndCheckChooserObjects(fileNameWithoutExtension, handler, classOrObject)
        val sortedObjects = runReadAction {
            chooserObjects.sortedBy {
                mixIn.getMemberName(classOrObject, it) + " in " + mixIn.getContainingClassName(classOrObject, it)
            }
        }
        performGenerateCommand(handler, classOrObject, sortedObjects)
    }

    private fun generateImplementation(method: PsiMethod) {
        runOnEdt {
            fixture.project.executeWriteCommand("") {
                val aClass = (fixture.file as PsiClassOwner).classes[0]

                val methodMember = PsiMethodMember(method, PsiSubstitutor.EMPTY)

                OverrideImplementUtil.overrideOrImplementMethodsInRightPlace(fixture.editor, aClass, SmartList(methodMember), false)

                PostprocessReformattingAspect.getInstance(fixture.project).doPostponedFormatting()
            }
        }
    }

    private fun performGenerateCommand(
        handler: AbstractGenerateMembersHandler<T>,
        classOrObject: KtClassOrObject,
        selectedElements: List<T>
    ) {
        val copyDoc = runReadAction { InTextDirectivesUtils.isDirectiveDefined(classOrObject.containingFile.text, "// COPY_DOC") }
        runOnEdt {
            fixture.project.executeCommand("") {
                handler.generateMembers(fixture.editor, classOrObject, selectedElements, copyDoc)
            }
        }
    }

    private fun checkResultByFile(fileNameWithoutExtension: String) {
        val resultFile = File(fixture.testDataPath, "$fileNameWithoutExtension.kt.after")
        if (InTextDirectivesUtils.isDirectiveDefined(
                resultFile.readText(StandardCharsets.UTF_8),
                IgnoreTests.DIRECTIVES.IGNORE_K2
            )
        ) {
            return
        }

        assertTrue(resultFile.exists())
        runOnEdt {
            val errorLines = fixture.dumpErrorLines()
            val currentFile = FileEditorManager.getInstance(fixture.project).currentFile!!
            if (fixture.file.virtualFile != currentFile) {
                fixture.openFileInEditor(currentFile)
            }
            val file = fixture.file as KtFile
            val fileLines = file.text.lines()

            // Ensure the directive is the first line
            val fileLinesWithoutFirIdentical = fileLines.filter { it != IgnoreTests.DIRECTIVES.FIR_IDENTICAL }
            val newTextContent = (errorLines + fileLinesWithoutFirIdentical).joinToString("\n")
            fixture.project.executeWriteCommand("") {
                val document = fixture.getDocument(file)
                document.replaceString(0, document.textLength, newTextContent)
            }

            try {
                fixture.checkResultByFile(resultFile.relativeTo(File(fixture.testDataPath)).path)
            } catch (_: AssertionError) {
                KotlinTestUtils.assertEqualsToFile(resultFile, fixture.editor.document.text)
            }
        }
    }

    private fun collectAndCheckChooserObjects(
        fileNameWithoutExtension: String,
        handler: AbstractGenerateMembersHandler<T>,
        classOrObject: KtClassOrObject,
    ): Collection<T> {
        // The handler reads the project of the class outside its read action, as on the EDT in the IDE.
        val chooserObjects = runOnEdt { handler.collectMembersToGenerateUnderProgress(classOrObject) }

        val testFile = File(fixture.testDataPath, "$fileNameWithoutExtension.kt")

        val actualMemberTexts = runReadAction {
            chooserObjects.map {
                val text = it.text
                val textStyle = (it as? MemberChooserObjectBase)?.textStyle ?: 0
                if (textStyle == 0) {
                    text
                } else {
                    val textAttributes = SimpleTextAttributes(textStyle, Color.BLACK)
                    when {
                        textAttributes.isStrikeout -> "~${text}~"
                        else -> "$text [$textStyle]"
                    }
                }
            }.toSet()
        }
        val expectedMemberTexts =
            InTextDirectivesUtils.findListWithPrefixes(testFile.readText(), MEMBER_DIRECTIVE_PREFIX).map { it.replace("\\n", "\n") }.toSet() +
            InTextDirectivesUtils.findListWithPrefixes(testFile.readText(), MEMBER_K2_DIRECTIVE_PREFIX)

        expectedMemberTexts.minus(actualMemberTexts).firstOrNull()?.let { missingMemberText ->
            fail<Unit>("Expected '${missingMemberText}' not found in:\n${actualMemberTexts.joinToString(separator = "\n")}")
        }

        return chooserObjects
    }

    private fun <R> runOnEdt(action: () -> R): R = timeoutRunBlocking(timeout = 1.minutes) {
        withContext(Dispatchers.EDT) { action() }
    }

    private companion object {
        const val MEMBER_TEXT = "MEMBER"
        const val MEMBER_DIRECTIVE_PREFIX = "// $MEMBER_TEXT:"
        const val MEMBER_K2_DIRECTIVE_PREFIX = "// ${MEMBER_TEXT}_K2:"
    }
}
