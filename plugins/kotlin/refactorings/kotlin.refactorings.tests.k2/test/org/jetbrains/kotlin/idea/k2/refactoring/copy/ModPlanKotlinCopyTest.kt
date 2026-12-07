// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.copy

import com.intellij.model.SymbolPointer
import com.intellij.modcommand.FutureVirtualFile
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPointerManager
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanChain
import com.intellij.refactoring.modplan.ModPlanChainBuilder
import com.intellij.refactoring.modplan.ModPlanExecutionResult
import com.intellij.refactoring.modplan.ModPlanExecutor
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.modplan.copy.ModPlanCopyOptions
import com.intellij.refactoring.modplan.copy.ModPlanCopyProvider.Copy
import com.intellij.refactoring.modplan.copy.ModPlanCopyRefactoring
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.ModPlanTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The copy of Kotlin files and declarations on the ModPlan engine, in the cases that the data of the generated tests cannot express: the
 * questions and the answers of the run, the conflicts, the qualified names of a copy, dumb mode, and the copy of a declaration together
 * with another file. The text cases are generated: `testData/copy` runs with the legacy copy too, `testData/copyOnModPlan` runs only on
 * the ModPlan engine.
 */
@TestApplication
class ModPlanKotlinCopyTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private val project get() = myFixture.project

    /** The generated case `copyClassToSamePackageWithRename` is not enabled in K2. */
    @Test
    fun testCopyClassToSamePackageWithRename() {
        val original = addSource().let { runReadAction { it.declarations.first() } }

        copy(listOf(original), optionsTo("foo").with(ModPlanCopyOptions.NEW_NAME, "X"))

        assertEquals(expectedCopy("foo", "X", ""), textOf("foo/X.kt").trim())
    }

    /** The legacy copy asks "Append", "Overwrite" or "Cancel" for an existing Kotlin file; the overwrite replaces its text. */
    @Test
    fun testCopyClassOverwritesTheChosenExistingKotlinFile() {
        val original = addSource().let { runReadAction { it.declarations.first() } }
        val existing = myFixture.addFileToProject("bar/test.kt", "package bar\n\nfun foo() {}\n").virtualFile
        val optionValues = optionsTo("bar")
            .withChosenKeys(ModPlanCopyOptions.APPENDED_FILES, listOf(existing.path), emptyList())
            .withChosenKeys(ModPlanCopyOptions.OVERWRITTEN_FILES, listOf(existing.path), listOf(existing.path))

        copy(listOf(original), optionValues)

        assertEquals(expectedCopy("bar", "A", "\nimport foo.B\n"), textOf("bar/test.kt").trim())
    }

    /** The existing Kotlin file that a declaration is copied onto is asked about for the append and for the overwrite. */
    @Test
    fun testExistingKotlinFileIsAskedForTheAppendAndTheOverwrite() {
        val original = addSource().let { runReadAction { it.declarations.first() } }
        myFixture.addFileToProject("bar/test.kt", "package bar\n\nfun foo() {}\n")
        val questions = ArrayList<ModPlanQuestion>()
        val optionValues = optionsTo("bar")

        inBackground {
            val request = ModPlanRequest(project, listOf(SymbolPointer.of(original)), optionValues)
            val chain = { chainBuilder: ModPlanChainBuilder -> ModPlanCopyRefactoring.getInstance().chain(chainBuilder) }
            ModPlanTestUtil.runAnswering(request, chain) { question, values -> values.also { questions.add(question) } }
        }

        val question = questions.filterIsInstance<ModPlanQuestion.Form>().single()
        assertEquals(listOf(ModPlanCopyOptions.APPENDED_FILES, ModPlanCopyOptions.OVERWRITTEN_FILES), question.options)
    }

    /** The Java class is copied too: its copy is in no index, so the Kotlin reference cannot resolve it. */
    @Test
    fun testReferenceToCopiedJavaClass() {
        val javaFile = myFixture.addFileToProject("foo/J.java", "package foo;\n\npublic class J {}\n")
        val kotlinFile = myFixture.addFileToProject(
            "foo/test.kt", "package foo\n\nclass A {\n    val j: J = J()\n}\n\nclass Other\n") as KtFile

        copy(listOf(runReadAction { kotlinFile.declarations.first() }, javaFile), optionsTo("bar"))

        assertEquals("package bar\n\nclass A {\n    val j: J = J()\n}", textOf("bar/test.kt").trim())
        assertTrue(textOf("bar/J.java").contains("package bar;"), textOf("bar/J.java"))
    }

    /** The qualifier of a copied Java class is removed also where the class is the receiver of a member, not a call or a type. */
    @Test
    fun testReferenceToMemberOfCopiedJavaClass() {
        val javaFile = myFixture.addFileToProject("foo/J.java", "package foo;\n\npublic class J {\n  public static final int CONST = 1;\n}\n")
        val kotlinFile = myFixture.addFileToProject(
            "foo/test.kt", "package foo\n\nclass A {\n    val c = J.CONST\n}\n\nclass Other\n") as KtFile

        copy(listOf(runReadAction { kotlinFile.declarations.first() }, javaFile), optionsTo("bar"))

        assertEquals("package bar\n\nclass A {\n    val c = J.CONST\n}", textOf("bar/test.kt").trim())
    }

    /** The file is copied whole, because its only declaration is copied: the import that the retargeting adds points to the copy. */
    @Test
    fun testReferenceToCopiedJavaClassInWholeFile() {
        val javaFile = myFixture.addFileToProject("foo/J.java", "package foo;\n\npublic class J {}\n")
        val kotlinFile = myFixture.addFileToProject("foo/test.kt", "package foo\n\nclass A {\n    val j: J = J()\n}\n") as KtFile

        copy(listOf(runReadAction { kotlinFile.declarations.single() }, javaFile), optionsTo("bar"))

        assertEquals("package bar\n\nclass A {\n    val j: J = J()\n}", textOf("bar/test.kt").trim())
    }

    /** The copy of one declaration of a file refers to the copy of another copied Kotlin file, in another package. */
    @Test
    fun testCopiedDeclarationRefersToCopyOfOtherKotlinFile() {
        val foo = myFixture.addFileToProject("foo/Foo.kt", "package foo\n\nclass Foo\n") as KtFile
        val user = myFixture.addFileToProject(
            "other/User.kt", "package other\n\nimport foo.Foo\n\nclass User(val foo: Foo)\n\nclass Other\n") as KtFile

        copy(listOf(foo, runReadAction { user.declarations.first() }), optionsTo("bar"))

        assertEquals("package bar\n\nclass User(val foo: Foo)", textOf("bar/User.kt").trim())
    }

    /** As the legacy copy, the white space at the caret, out of the declarations, copies the whole file with all its declarations. */
    @Test
    fun testWhiteSpaceOutOfTheDeclarationsCopiesTheWholeFile() {
        val text = "package foo\n\nclass CopyFile1\n\nclass CopyFile2\n"
        val file = myFixture.addFileToProject("foo/test.kt", text)
        val whiteSpace = runReadAction { file.findElementAt(text.indexOf("\n\n") + 1)!! }

        copy(listOf(whiteSpace), optionsTo("bar"))

        assertEquals("package bar\n\nclass CopyFile1\n\nclass CopyFile2", textOf("bar/test.kt").trim())
    }

    @Test
    fun testVisibilityConflict() {
        val file = myFixture.addFileToProject(
            "foo/test.kt", "package foo\n\nprivate fun secret() = 1\n\nclass A {\n    val s = secret()\n}\n") as KtFile

        val plan = plan(listOf(runReadAction { file.declarations.last() }), optionsTo("bar"))

        assertEquals(1, (plan as ModPlan.AcceptedPlan).conflicts.conflicts.size)
    }

    @Test
    fun testCopyFileWithoutConflictsHasNoneForPrivateDeclarations() {
        val file = myFixture.addFileToProject(
            "foo/test.kt", "package foo\n\nprivate fun secret() = 1\n\nclass A {\n    val s = secret()\n}\n") as KtFile

        val plan = plan(listOf(file), optionsTo("bar"))

        assertTrue((plan as ModPlan.AcceptedPlan).conflicts.conflicts.isEmpty())
    }

    /** The fallback form of the question answers the path and the name, and the question of one declaration is asked. */
    @Test
    fun testQuestionOfDeclarationAnswersPathAndName() {
        val original = addSource().let { runReadAction { it.declarations.first() } }
        val questions = ArrayList<ModPlanQuestion>()
        var answers = ModPlanOptionValues.EMPTY
        val targetPath = ModPlanCopyOptions.getTargetPath(project, myFixture.tempDirFixture.getFile("")!!.url + "/bar")

        val plan = inBackground {
            val request = ModPlanRequest(project, listOf(SymbolPointer.of(original)), ModPlanOptionValues.EMPTY)
            val chain = { chainBuilder: ModPlanChainBuilder -> ModPlanCopyRefactoring.getInstance().chain(chainBuilder) }
            val step = ModPlanTestUtil.runAnswering(request, chain) { question, values ->
                questions.add(question)
                values.with(ModPlanCopyOptions.TARGET_PATH, targetPath).with(ModPlanCopyOptions.NEW_NAME, "X").also { answers = it }
            }
            step.run(ModPlanChain.withOptionValues(request, answers))
        }

        val question = questions.single() as ModPlanQuestion.Custom
        assertNotNull(question.fallback())
        execute(plan)
        assertEquals(expectedCopy("bar", "X", "\nimport foo.B\n"), textOf("bar/X.kt").trim())
    }

    @Test
    fun testCopiedQualifiedNamesOfFile() {
        val file = myFixture.addFileToProject("foo/test.kt", "package foo\n\nclass A\n\nfun f() = 1\n") as KtFile
        val target = myFixture.tempDirFixture.findOrCreateDir("bar")
        val copy = runReadAction {
            Copy(SmartPointerManager.createPointer(file), emptyList(), FutureVirtualFile(target, "test.kt", file.fileType), null, false)
        }

        val newQualifiedNames = runReadAction { ModPlanKotlinCopyProvider().getCopiedQualifiedNames(copy) }

        assertEquals(mapOf("foo.A" to "bar.A", "foo.f" to "bar.f", "foo.TestKt" to "bar.TestKt"), newQualifiedNames)
    }

    @Test
    fun testCopiedQualifiedNamesOfRenamedDeclaration() {
        val file = addSource()
        val target = myFixture.tempDirFixture.findOrCreateDir("bar")
        val copy = runReadAction {
            Copy(SmartPointerManager.createPointer(file), listOf(SymbolPointer.of(file.declarations.first())),
                 FutureVirtualFile(target, "X.kt", file.fileType), "X", false)
        }

        val newQualifiedNames = runReadAction { ModPlanKotlinCopyProvider().getCopiedQualifiedNames(copy) }

        assertEquals(mapOf("foo.A" to "bar.X"), newQualifiedNames)
    }

    /**
     * The analysis of a Kotlin copy needs the indexes, so the provider is not dumb aware, as the legacy copy handler of Kotlin. A directory
     * goes to a dumb-aware legacy handler, which copies the files without an analysis.
     */
    @Test
    fun testDirectoryWithKotlinFileGoesToLegacyCopyInDumbMode() {
        val directory = myFixture.addFileToProject("foo/Foo.kt", "package foo\n\nclass Foo\n").let { runReadAction { it.containingDirectory } }
        val request = runReadAction { ModPlanRequest(project, listOf(SymbolPointer.of(directory)), ModPlanOptionValues.EMPTY) }
        val isSupported = { inBackground { ModPlanCopyRefactoring.getInstance().isSupported(request) } }

        assertTrue(isSupported())
        assertFalse(DumbModeTestUtils.computeInDumbModeSynchronously(project) { isSupported() })
    }

    private fun addSource(): KtFile = myFixture.addFileToProject("foo/test.kt", """
        package foo

        class A {
            val a: A = A()
            val b: B = B()
        }

        class B {
            val a: A = A()
            val b: B = B()
        }
    """.trimIndent()) as KtFile

    private fun expectedCopy(packageName: String, name: String, imports: String): String =
        "package $packageName\n$imports\nclass $name {\n    val a: $name = $name()\n    val b: B = B()\n}"

    private fun optionsTo(directory: String): ModPlanOptionValues {
        val rootUrl = myFixture.tempDirFixture.getFile("")!!.url
        return ModPlanOptionValues.EMPTY.with(ModPlanCopyOptions.TARGET_PATH, "$rootUrl/$directory")
    }

    private fun copy(subjects: List<PsiElement>, optionValues: ModPlanOptionValues) {
        execute(plan(subjects, optionValues))
    }

    private fun execute(plan: ModPlan) {
        val execution = (plan as? ModPlan.AcceptedPlan)?.execution ?: error("refused: ${(plan as ModPlan.RefusedPlan).reason}")
        runInEdtAndWait {
            assertEquals(ModPlanExecutionResult.Applied, ModPlanExecutor.execute(execution, true))
            FileDocumentManager.getInstance().saveAllDocuments()
        }
    }

    private fun plan(subjects: List<PsiElement>, optionValues: ModPlanOptionValues): ModPlan {
        return inBackground {
            val request = ModPlanRequest(project, subjects.map { SymbolPointer.of(it) }, optionValues)
            assertTrue(ModPlanCopyRefactoring.getInstance().isSupported(request))
            ModPlanCopyRefactoring.getInstance().plan(request)
        }
    }

    private fun textOf(path: String): String {
        val file: VirtualFile = myFixture.tempDirFixture.getFile(path) ?: error("No file $path")
        return runReadAction { FileDocumentManager.getInstance().getDocument(file)!!.text }
    }

    private fun <T> inBackground(action: () -> T): T =
        ProgressManager.getInstance().runProcess<T>({ runReadAction(action) }, EmptyProgressIndicator())

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
