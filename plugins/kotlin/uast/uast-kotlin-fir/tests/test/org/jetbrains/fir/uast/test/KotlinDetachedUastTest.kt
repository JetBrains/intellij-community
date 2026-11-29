// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.fir.uast.test

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.platform.uast.testFramework.env.findUElementByTextFromPsi
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.impl.JavaPsiFacadeEx
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.rename.RenameProcessor
import com.intellij.refactoring.rename.RenamePsiElementProcessor
import com.intellij.testFramework.ModPlanRenameTestSupport
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.analysis.decompiled.light.classes.KtLightClassForDecompiledDeclaration
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.psiUtil.findDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.findFunctionByName
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UObjectLiteralExpression
import org.jetbrains.uast.asRecursiveLogString
import org.jetbrains.uast.getParentOfType
import org.jetbrains.uast.test.common.kotlin.orFail
import org.jetbrains.uast.test.env.kotlin.assertEqualsToFile
import org.jetbrains.uast.test.kotlin.TEST_KOTLIN_MODEL_DIR
import org.jetbrains.uast.toUElement
import org.jetbrains.uast.toUElementOfType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

@TestApplication
class KotlinDetachedUastTest {
    companion object {
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(descriptor)
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)


    @Test
    fun testLiteralInAnnotation() {

        val psiFile = myFixture.configureByText("AnnotatedClass.kt", """
            class AnnotatedClass {
                    @JvmName(name = "")
                    fun bar(param: String) = null
            }
        """.trimIndent())

        fun psiElement(file: PsiFile): PsiElement = file.findElementAt(file.text.indexOf("\"\"")).orFail("literal")
                .getParentOfType<PsiLanguageInjectionHost>(false).orFail("host")
                .toUElement().orFail("uElement").getParentOfType<UClass>(false)
                .orFail("UClass").javaPsi.orFail("psi")

        runReadAction {
            psiElement(psiFile).let {
                // Otherwise following asserts have no sense
                assertTrue(it is KtLightElement<*, *>, "psi element should be light ")
            }
            val copied = psiFile.copied()
            assertNull(copied.virtualFile, "virtual file for copy should be null")
            assertNotNull(psiElement(copied), "psi element in copy")
            assertSame(copied.originalFile, psiFile, "copy.originalFile should be psiFile")
            assertSame(psiElement(copied).containingFile.originalFile.virtualFile,
                       copied.originalFile.virtualFile,
                       "virtualFiles of element and file itself should be the same")
        }
    }

    // KTIJ-38517
    fun _testDetachedResolve() {
        val psiFile = myFixture.configureByText(
            "AnnotatedClass.kt", """
            class AnnotatedClass {
                    @JvmName(name = "")
                    fun bar(param: String) { unknownFunc(param) }
            }
        """.trimIndent()
        ) as KtFile

        runReadAction {
            val detachedCall = psiFile.findDescendantOfType<KtCallExpression>()!!.copied()
            val uCallExpression = detachedCall.toUElementOfType<UCallExpression>()!!
            // at least it should not throw exceptions
            assertNull(uCallExpression.methodName)
        }
    }

    @Test
    fun testCapturedTypeInExtensionReceiverOfCall() {
        val psiFile = myFixture.configureByText(
            "foo.kt", """
            class Foo<T>

            fun <K> K.extensionFunc() {}

            fun test(f: Foo<*>) {
                f.extensionFunc()
            }
        """.trimIndent()
        ) as KtFile

        runReadAction {
            val extensionFunctionCall = psiFile.findDescendantOfType<KtCallExpression>()!!
            val uCallExpression = extensionFunctionCall.toUElementOfType<UCallExpression>()!!

            assertNotNull(uCallExpression.receiverType)
            assertNotNull(uCallExpression.methodName)
        }
    }

    @Test
    fun testParameterInAnnotationClassFromFactory() {
        runReadAction {
            val detachedClass = KtPsiFactory(myFixture.project).createClass("""
        annotation class MyAnnotation(val myParam: String = "default")
        """)

            detachedClass.findUElementByTextFromPsi<UElement>("default")
                    .getParentOfType<UExpression>().let {
                assertNotNull(it, "it should return something at least")
            }
        }

    }

    @Test
    fun testLiteralInClassInitializerFromFactory() {
        runReadAction {
            val detachedClass = KtPsiFactory(myFixture.project).createClass("""
        class MyAnnotation(){
            init {
                "default"
            }
        }
        """)

            val literalInside = detachedClass.findUElementByTextFromPsi<UElement>("default")
            generateSequence(literalInside) { it.uastParent }.count().let {
                assertTrue(it > 1, "it should have some parents $it actually")
            }
        }

    }

    @Test
    fun testAnonymousInnerClassWithIDELightClasses() {

        val detachedClass = myFixture.configureByText(
            "MyClass.kt", """
            class MyClass() {
              private val obj = object : MyClass() {}
            }
        """
        )

        runReadAction {
            val anonymousClass = detachedClass.findUElementByTextFromPsi<UObjectLiteralExpression>("object : MyClass() {}").declaration
            assertEquals(
                "UClass (name = null), UObjectLiteralExpression, UField (name = obj), UClass (name = MyClass), UFile (package = )",
                generateSequence<UElement>(anonymousClass) { it.uastParent }.joinToString { it.asLogString() })
        }

    }

    @Test
    fun testDontConvertDetachedFunctions() {
        val ktFile = myFixture.configureByText(
            "MyClass.kt", """
            class MyClass() {
              fun foo1() = 42
            }
        """
        ) as KtFile
        val (ktClass, ktFunctionDetached) = runReadAction {
            val ktClass = ktFile.declarations.filterIsInstance<KtClass>().single()//.copied()
            ktClass to ktClass.findFunctionByName("foo1")!!
        }
        WriteCommandAction.runWriteCommandAction(myFixture.project) { ktClass.delete() }
        runReadAction {
            assertNull(ktFunctionDetached.toUElementOfType<UMethod>())
        }
    }

    @Test
    fun testRenameHandlers() {
        myFixture.configureByText(
            "JavaClass.java", """
            class JavaClass {
              void foo(){
                 new MyClass().getBar();
              }
            }
        """
        )

        myFixture.configureByText(
            "MyClass.kt", """
            class MyClass() {
              val b<caret>ar = 42
            }
        """
        )

        val linkedMapOf = linkedMapOf<PsiElement, String>()
        runReadAction {
            val element = myFixture.elementAtCaret

            val substitution =
                RenamePsiElementProcessor.forElement(element).substituteElementToRename(element, myFixture.editor).orFail("no element")
            RenameProcessor(myFixture.project, substitution, "newName", false, false)
                .prepareRenaming(element, "newName", linkedMapOf)
        }

        assertTrue(linkedMapOf.any())
    }

    /** The test of [testRenameHandlers] on the ModPlan engine: the rename of the property also renames the call of its getter in Java. */
    @Test
    fun testRenameHandlersOnModPlan() {
        val javaFile = myFixture.configureByText(
            "JavaClass.java", """
            class JavaClass {
              void foo(){
                 new MyClass().getBar();
              }
            }
        """
        )

        myFixture.configureByText(
            "MyClass.kt", """
            class MyClass() {
              val b<caret>ar = 42
            }
        """
        )

        runInEdtAndWait {
            ModPlanRenameTestSupport.renameOnModPlan(myFixture.project, myFixture.elementAtCaret, "newName", ModPlanOptionValues.EMPTY)
        }

        assertTrue(javaFile.text.contains("new MyClass().getNewName();"))
    }

    @Test
    fun testConvertCompiledClass() {
        runReadAction {
            val rClass = JavaPsiFacadeEx.getInstanceEx(myFixture.project).findClass("kotlin.text.Regex")
            assertInstanceOf(KtLightClassForDecompiledDeclaration::class.java, rClass)
            val uClass = rClass.toUElementOfType<UClass>()!!
            assertEqualsToFile(
                "compiled \"kotlin.text.Regex\" rendered",
                File(TEST_KOTLIN_MODEL_DIR, "Regex.compiled.log"),
                uClass.asRecursiveLogString()
            )
        }
    }

    private inline fun <reified T : PsiElement> T.copied(): T = copy() as T
}
