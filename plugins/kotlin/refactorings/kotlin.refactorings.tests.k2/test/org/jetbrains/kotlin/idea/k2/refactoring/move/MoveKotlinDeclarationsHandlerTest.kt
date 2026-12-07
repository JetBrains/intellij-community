// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.refactoring.move

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.core.util.toPsiDirectory
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.test.extractMultipleMarkerOffsets
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleProjectFixture
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType
import org.junit.jupiter.api.Test

/**
 * Checks which elements [K2MoveHandler] can move. The tests of the class share one project.
 *
 * Before each test, the fixture removes the caret markers of all files of the test on the EDT, and keeps their offsets.
 * Then the test runs in one read action.
 */
@TestApplication
class MoveKotlinDeclarationsHandlerTest {
    private val fixture by kotlinMultiModuleFixture(projectFixture)

    private val project: Project
        get() = fixture.project

    private val caretOffsets = HashMap<VirtualFile, List<Int>>()

    private fun doTest(action: (rootDir: VirtualFile, handler: K2MoveHandler) -> Unit) {
        val path = KotlinRoot.DIR.resolve("refactorings/kotlin.refactorings.tests.k2/testData/moveHandler/declarations")
            .resolve(fixture.heavyFixture.getTestName(true)).path
        val rootDir = fixture.prepareTestDirectory(path, isMultiModule = false)
        runInEdtAndWait {
            VfsUtilCore.iterateChildrenRecursively(rootDir, null) { file ->
                val document = if (file.isDirectory) null else FileDocumentManager.getInstance().getDocument(file)
                if (document != null) caretOffsets[file] = document.extractMultipleMarkerOffsets(project)
                true
            }
        }
        runReadAction { action(rootDir, K2MoveHandler()) }
    }

    private fun getPsiDirectory(rootDir: VirtualFile, path: String) = rootDir.findFileByRelativePath(path)!!.toPsiDirectory(project)!!

    private fun getPsiFile(rootDir: VirtualFile, path: String) = rootDir.findFileByRelativePath(path)!!.toPsiFile(project)!!

    private fun getElementAtCaret(rootDir: VirtualFile, path: String) = getElementsAtCarets(rootDir, path).single()

    private fun getElementsAtCarets(rootDir: VirtualFile, path: String): List<PsiElement> {
        val file = getPsiFile(rootDir, path)
        return caretOffsets.getValue(file.virtualFile).map { file.findElementAt(it)!! }
    }

    @Test
    fun testObjectLiteral(): Unit = doTest { rootDir, handler ->
        val objectDeclaration = getElementAtCaret(rootDir, "test.kt").getNonStrictParentOfType<KtObjectDeclaration>()!!
        assert(handler.canMove(arrayOf<PsiElement>(objectDeclaration), null, null))
    }

    @Test
    fun testLocalClass(): Unit = doTest { rootDir, handler ->
        val klass = getElementAtCaret(rootDir, "test.kt").getNonStrictParentOfType<KtClass>()!!
        assert(handler.canMove(arrayOf<PsiElement>(klass), null, null))
    }

    @Test
    fun testLocalFun(): Unit = doTest { rootDir, handler ->
        val function = getElementAtCaret(rootDir, "test.kt").getNonStrictParentOfType<KtNamedFunction>()!!
        assert(handler.canMove(arrayOf<PsiElement>(function), null, null))
    }

    @Test
    fun testLocalVal(): Unit = doTest { rootDir, handler ->
        val property = getElementAtCaret(rootDir, "test.kt").getNonStrictParentOfType<KtProperty>()!!
        assert(handler.canMove(arrayOf<PsiElement>(property), null, null))
    }

    @Test
    fun testMemberFun(): Unit = doTest { rootDir, handler ->
        val function = getElementAtCaret(rootDir, "test.kt").getNonStrictParentOfType<KtNamedFunction>()!!
        assert(handler.canMove(arrayOf<PsiElement>(function), null, null))
    }

    @Test
    fun testMemberVal(): Unit = doTest { rootDir, handler ->
        val property = getElementAtCaret(rootDir, "test.kt").getNonStrictParentOfType<KtProperty>()!!
        assert(handler.canMove(arrayOf<PsiElement>(property), null, null))
    }

    @Test
    fun testNestedClass(): Unit = doTest { rootDir, handler ->
        val klass = getElementAtCaret(rootDir, "test.kt").getNonStrictParentOfType<KtClass>()!!
        assert(handler.canMove(arrayOf<PsiElement>(klass), null, null))
    }

    @Test
    fun testInnerClass(): Unit = doTest { rootDir, handler ->
        val klass = getElementAtCaret(rootDir, "test.kt").getNonStrictParentOfType<KtClass>()!!
        assert(handler.canMove(arrayOf<PsiElement>(klass), null, null))
    }

    @Test
    fun testTopLevelClass(): Unit = doTest { rootDir, handler ->
        val klass = getElementAtCaret(rootDir, "test.kt").getNonStrictParentOfType<KtClass>()!!
        assert(handler.canMove(arrayOf<PsiElement>(klass), null, null))
    }

    @Test
    fun testTopLevelFun(): Unit = doTest { rootDir, handler ->
        val function = getElementAtCaret(rootDir, "test.kt").getNonStrictParentOfType<KtNamedFunction>()!!
        assert(handler.canMove(arrayOf<PsiElement>(function), null, null))
    }

    @Test
    fun testTopLevelVal(): Unit = doTest { rootDir, handler ->
        val property = getElementAtCaret(rootDir, "test.kt").getNonStrictParentOfType<KtProperty>()!!
        assert(handler.canMove(arrayOf<PsiElement>(property), null, null))
    }

    @Test
    fun testMultipleNestedClasses(): Unit = doTest { rootDir, handler ->
        val classes = getElementsAtCarets(rootDir, "test.kt").map { it.getNonStrictParentOfType<KtClass>()!! }
        assert(handler.canMove(classes.toTypedArray(), null, null))
    }

    @Test
    fun testNestedAndTopLevelClass(): Unit = doTest { rootDir, handler ->
        val classes = getElementsAtCarets(rootDir, "test.kt").map { it.getNonStrictParentOfType<KtClass>()!! }
        assert(handler.canMove(classes.toTypedArray(), null, null))
    }

    @Test
    fun testMultipleTopLevelDeclarations(): Unit = doTest { rootDir, handler ->
        val declarations = getElementsAtCarets(rootDir, "test.kt").map { it.getNonStrictParentOfType<KtNamedDeclaration>()!! }
        assert(handler.canMove(declarations.toTypedArray(), null, null))
    }

    @Test
    fun testMultipleTopLevelDeclarationsInDifferentFiles(): Unit = doTest { rootDir, handler ->
        val declarations = listOf("test.kt", "test2.kt").flatMap { getElementsAtCarets(rootDir, it) }
            .map { it.getNonStrictParentOfType<KtNamedDeclaration>()!! }
        assert(handler.canMove(declarations.toTypedArray(), null, null))

        val files = listOf("test.kt", "test2.kt").map { getPsiFile(rootDir, it) }
        assert(handler.canMove(files.toTypedArray(), null, null))
    }

    @Test
    fun testMultipleTopLevelDeclarationsInDifferentDirs(): Unit = doTest { rootDir, handler ->
        val declarations = listOf("test1/test.kt", "test2/test2.kt").flatMap { getElementsAtCarets(rootDir, it) }
            .map { it.getNonStrictParentOfType<KtNamedDeclaration>()!! }
        assert(handler.canMove(declarations.toTypedArray(), null, null))

        val files = listOf("test1/test.kt", "test2/test2.kt").map { getPsiFile(rootDir, it) }
        assert(handler.canMove(files.toTypedArray(), null, null))
    }

    @Test
    fun testFileAndTopLevelDeclarations(): Unit = doTest { rootDir, handler ->
        val elements = getElementsAtCarets(rootDir, "test.kt").map { it.getNonStrictParentOfType<KtNamedDeclaration>()!! } + getPsiFile(
            rootDir,
            "test2.kt"
        )
        assert(handler.canMove(elements.toTypedArray<PsiElement>(), null, null))
    }

    @Test
    fun testCommonTargets(): Unit = doTest { rootDir, handler ->
        val elementsToMove = arrayOf<PsiElement>(getElementAtCaret(rootDir, "test.kt").getNonStrictParentOfType<KtClass>()!!)

        val targetPackage = JavaPsiFacade.getInstance(project).findPackage("pack")!!
        assert(handler.canMove(elementsToMove, targetPackage, null))

        val targetDirectory = getPsiDirectory(rootDir, "pack")
        assert(handler.canMove(elementsToMove, targetDirectory, null))

        val targetFile = getPsiFile(rootDir, "pack/test2.kt")
        assert(handler.canMove(elementsToMove, targetFile, null))
    }

    @Test
    fun testTopLevelClassToClass(): Unit = doTest { rootDir, handler ->
        val elementsToMove = arrayOf<PsiElement>(getElementAtCaret(rootDir, "test.kt").getNonStrictParentOfType<KtClass>()!!)
        val targetFile = getPsiFile(rootDir, "test2.kt") as KtFile

        val topLevelTarget = targetFile.declarations.firstNotNullOf { it as? KtClass }
        assert(topLevelTarget.name == "B")
        assert(handler.canMove(elementsToMove, topLevelTarget, null))

        val annotationTarget = targetFile.declarations.first { it.name == "Ann" } as KtClass
        assert(handler.canMove(elementsToMove, annotationTarget, null))

        val nestedTarget = topLevelTarget.declarations.firstNotNullOf { it as? KtClass }
        assert(nestedTarget.name == "C")
        assert(handler.canMove(elementsToMove, nestedTarget, null))
    }

    @Test
    fun testNestedClassToClass(): Unit = doTest { rootDir, handler ->
        val elementsToMove = arrayOf<PsiElement>(getElementAtCaret(rootDir, "test.kt").getNonStrictParentOfType<KtClass>()!!)
        val targetFile = getPsiFile(rootDir, "test2.kt") as KtFile

        val topLevelTarget = targetFile.declarations.firstNotNullOf { it as? KtClass }
        assert(topLevelTarget.name == "B")
        assert(handler.canMove(elementsToMove, topLevelTarget, null))

        val annotationTarget = targetFile.declarations.first { it.name == "Ann" } as KtClass
        assert(handler.canMove(elementsToMove, annotationTarget, null))

        val nestedTarget = topLevelTarget.declarations.firstNotNullOf { it as? KtClass }
        assert(nestedTarget.name == "C")
        assert(handler.canMove(elementsToMove, nestedTarget, null))
    }

    @Test
    fun testTypeAlias(): Unit = doTest { rootDir, handler ->
        val typeAlias = getElementAtCaret(rootDir, "test.kt").getNonStrictParentOfType<KtTypeAlias>()!!
        assert(handler.canMove(arrayOf<PsiElement>(typeAlias), null, null))
    }

    @Test
    fun testTopLevelClassInScript(): Unit = doTest { rootDir, handler ->
        val klass = getElementAtCaret(rootDir, "test.kts").getNonStrictParentOfType<KtClass>()!!
        assert(handler.canMove(arrayOf<PsiElement>(klass), null, null))
    }

    @Test
    fun testTopLevelFunInScript(): Unit = doTest { rootDir, handler ->
        val function = getElementAtCaret(rootDir, "test.kts").getNonStrictParentOfType<KtNamedFunction>()!!
        assert(handler.canMove(arrayOf<PsiElement>(function), null, null))
    }

    @Test
    fun testTopLevelValInScript(): Unit = doTest { rootDir, handler ->
        val property = getElementAtCaret(rootDir, "test.kts").getNonStrictParentOfType<KtProperty>()!!
        assert(handler.canMove(arrayOf<PsiElement>(property), null, null))
    }

    @Test
    fun testJavaFile(): Unit = doTest { rootDir, handler ->
        val javaFile = getElementAtCaret(rootDir, "JavaClass.java").getNonStrictParentOfType<PsiFile>()!!
        assert(!handler.canMove(arrayOf<PsiElement>(javaFile), null, null))
    }

    @Test
    fun testJavaClass(): Unit = doTest { rootDir, handler ->
        val javaClass = getElementAtCaret(rootDir, "JavaClass.java")
        assert(!handler.canMove(arrayOf(javaClass), null, null))
    }

    @Test
    fun testKotlinAndJavaFiles(): Unit = doTest { rootDir, handler ->
        val javaFile = getElementAtCaret(rootDir, "pkg/JavaClass.java").getNonStrictParentOfType<PsiFile>()!!
        val kotlinFile = getElementAtCaret(rootDir, "pkg/test.kt").getNonStrictParentOfType<PsiFile>()!!
        assert(handler.canMove(arrayOf<PsiElement>(javaFile, kotlinFile), null, null))
    }

    @Test
    fun testKotlinAndPython(): Unit = doTest { rootDir, handler ->
        val pythonFun = getElementAtCaret(rootDir, "test.py")
        val kotlinClass = getElementAtCaret(rootDir, "test.kt")
        assert(!handler.canMove(arrayOf<PsiElement>(pythonFun, kotlinClass), null, null))
    }

    companion object {
        private val projectFixture = kotlinMultiModuleProjectFixture()
    }
}
