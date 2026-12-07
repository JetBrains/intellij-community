// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.changeSignature

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.refactoring.BaseRefactoringProcessor.ConflictsInTestsException
import com.intellij.refactoring.RefactoringBundle
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.k2.refactoring.checkSuperMethods
import org.jetbrains.kotlin.idea.refactoring.changeSignature.KotlinValVar
import org.jetbrains.kotlin.idea.test.extractMarkerOffset
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleProjectFixture
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.jupiter.api.Test

/**
 * Changes the signature of an expected or an actual declaration in several modules.
 * The tests of the class share one project. The marker extraction and the processor run on the EDT, and the PSI reads run in a read action.
 */
@TestApplication
class KotlinMultiModuleChangeSignatureTest {
    private val fixture by kotlinMultiModuleFixture(projectFixture)

    private val project: Project
        get() = fixture.project

    private fun doTest(filePath: String, configure: KotlinChangeInfo.() -> Unit) {
        val testDirectory = KotlinRoot.DIR.resolve("refactorings/kotlin.refactorings.tests.k2/testData/changeSignatureMultiModule")
            .resolve(fixture.heavyFixture.getTestName(true)).path
        fixture.doTest(testDirectory) { rootDir, _ ->
            val (psiFile, doc) = runReadAction {
                val psiFile = rootDir.findFileByRelativePath(filePath)!!.toPsiFile(project)!!
                psiFile to PsiDocumentManager.getInstance(project).getDocument(psiFile)!!
            }
            val marker = runInEdtAndGet { doc.extractMarkerOffset(project) }
            assert(marker != -1)
            val changeInfo = runReadAction {
                val element = KotlinChangeSignatureHandler.findTargetMember(psiFile.findElementAt(marker)!!)?.unwrapped as KtElement
                val targetElement = KotlinChangeSignatureHandler.findDeclaration(element, element, project, null) as KtNamedDeclaration
                val superMethod = checkSuperMethods(targetElement, emptyList(), RefactoringBundle.message("to.refactor")).first() as KtNamedDeclaration
                KotlinChangeInfo(KotlinMethodDescriptor(superMethod)).apply { configure() }
            }
            runInEdtAndWait { KotlinChangeSignatureProcessor(project, changeInfo).run() }
        }
    }

    private fun KotlinChangeInfo.addParameter(name: String, type: String, defaultValue: String) {
        addParameter(
            KotlinParameterInfo(
                name = name,
                originalType = KotlinTypeInfo(type, method),
                valOrVar = defaultValOrVar(method),
                defaultValue = null,
                defaultValueForCall = KtPsiFactory(project).createExpression(defaultValue),
                defaultValueAsDefaultParameter = false,
                context = method
            )
        )
    }

    @Test
    fun testHeadersAndImplsByHeaderFun(): Unit = doTest("Common/src/test/test.kt") {
        newName = "baz"
    }

    @Test
    fun testHeadersAndImplsByImplFun(): Unit = doTest("JS/src/test/test.kt") {
        newName = "baz"
    }

    @Test
    fun testHeadersAndImplsByHeaderClassMemberFun(): Unit = doTest("Common/src/test/test.kt") {
        newName = "baz"
    }

    @Test
    fun testHeadersAndImplsByImplClassMemberFun(): Unit = doTest("JS/src/test/test.kt") {
        newName = "baz"
    }

    @Test
    fun testHeaderPrimaryConstructorNoParams(): Unit = doTest("Common/src/test/test.kt") {
        addParameter("n", "Int", "1")
    }

    @Test
    fun testHeaderPrimaryConstructor(): Unit = doTest("Common/src/test/test.kt") {
        addParameter("b", "Boolean", "false")
    }

    @Test
    fun testHeaderSecondaryConstructor(): Unit = doTest("Common/src/test/test.kt") {
        addParameter("b", "Boolean", "false")
    }

    @Test
    fun testJavaUsage(): Unit = ConflictsInTestsException.withIgnoredConflicts<Throwable> {
        doTest("Common/src/test/test.kt") {
            addParameter("b", "Boolean", "false")
        }
    }

    @Test
    fun testJavaConstructorUsage(): Unit = ConflictsInTestsException.withIgnoredConflicts<Throwable> {
        doTest("Common/src/test/test.kt") {
            addParameter("b", "Boolean", "false")
        }
    }

    //have explicit primary constructor in common and only implicit constructor in jvm
    @Test
    fun testJavaConstructorUsage1(): Unit = ConflictsInTestsException.withIgnoredConflicts<Throwable> {
        doTest("Common/src/test/test.kt") {
            addParameter("b", "Boolean", "false")
        }
    }

    @Test
    fun testKeepValVarInPlatform(): Unit = doTest("Common/src/test/test.kt") {
        newParameters[0].valOrVar = KotlinValVar.None
        newParameters[0].currentType = KotlinTypeInfo("Boolean", method)
    }

    @Test
    fun testImplPrimaryConstructorNoParams(): Unit = doTest("JVM/src/test/test.kt") {
        addParameter("n", "Int", "1")
    }

    @Test
    fun testImplPrimaryConstructor(): Unit = doTest("JVM/src/test/test.kt") {
        addParameter("b", "Boolean", "false")
    }

    @Test
    fun testImplSecondaryConstructor(): Unit = doTest("JS/src/test/test.kt") {
        addParameter("b", "Boolean", "false")
    }

    @Test
    fun testSuspendImpls(): Unit = doTest("Common/src/test/test.kt") {
        addParameter("n", "Int", "0")
    }

    companion object {
        private val projectFixture = kotlinMultiModuleProjectFixture()
    }
}
