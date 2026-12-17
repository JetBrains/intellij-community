// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.uast.test.common.kotlin

import com.intellij.platform.uast.testFramework.env.findElementByTextFromPsi
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiParameter
import org.jetbrains.kotlin.asJava.elements.KtLightMethod
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.uast.UAnnotation
import org.jetbrains.uast.UBinaryExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UCallableReferenceExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UFile
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UPrefixExpression
import org.jetbrains.uast.UReferenceExpression
import org.jetbrains.uast.UThisExpression
import org.jetbrains.uast.getParentOfType
import org.jetbrains.uast.toUElement
import org.jetbrains.uast.visitor.AbstractUastVisitor
import org.junit.jupiter.api.Assertions

interface UastResolveApiTestBase {

    fun checkCallbackForDoWhile(filePath: String, uFile: UFile) {
        val facade = uFile.findFacade()
            ?: throw IllegalStateException("No facade found at ${uFile.asRefNames()}")
        val test = facade.methods.find { it.name == "test" }
            ?: throw IllegalStateException("Target function not found at ${uFile.asRefNames()}")
        val resolvedBinaryOperators: MutableList<PsiMethod> = mutableListOf()
        test.accept(object : AbstractUastVisitor() {
            override fun visitBinaryExpression(node: UBinaryExpression): Boolean {
                node.resolveOperator()?.let { resolvedBinaryOperators.add(it) }
                return super.visitBinaryExpression(node)
            }
        })
        Assertions.assertEquals(1, resolvedBinaryOperators.size, "Expect != (String.equals)")
        val op = resolvedBinaryOperators.single()
        Assertions.assertEquals("equals", op.name)

        val kt44412 = facade.methods.find { it.name == "kt44412" }
            ?: throw IllegalStateException("Target function not found at ${uFile.asRefNames()}")
        resolvedBinaryOperators.clear()
        val resolvedUnaryOperators: MutableList<PsiMethod> = mutableListOf()
        kt44412.accept(object : AbstractUastVisitor() {
            override fun visitBinaryExpression(node: UBinaryExpression): Boolean {
                node.resolveOperator()?.let { resolvedBinaryOperators.add(it) }
                return super.visitBinaryExpression(node)
            }

            override fun visitPrefixExpression(node: UPrefixExpression): Boolean {
                node.resolveOperator()?.let { resolvedUnaryOperators.add(it) }
                return super.visitPrefixExpression(node)
            }
        })
        Assertions.assertEquals(0, resolvedBinaryOperators.size, "Kotlin built-in >= (int.compareTo) and == (int.equals) are not resolvable")
        Assertions.assertEquals(0, resolvedUnaryOperators.size, "Kotlin built-in ++ (int.inc), ++i and ++j are not resolvable")
    }

    fun checkCallbackForIf(filePath: String, uFile: UFile) {
        val facade = uFile.findFacade()
            ?: throw IllegalStateException("No facade found at ${uFile.asRefNames()}")
        val test = facade.methods.find { it.name == "test" }
            ?: throw IllegalStateException("Target function not found at ${uFile.asRefNames()}")
        val resolvedOperators: MutableList<PsiMethod> = mutableListOf()
        test.accept(object : AbstractUastVisitor() {
            override fun visitBinaryExpression(node: UBinaryExpression): Boolean {
                node.resolveOperator()?.let { resolvedOperators.add(it) }
                return super.visitBinaryExpression(node)
            }
        })
        Assertions.assertEquals(0, resolvedOperators.size, "Kotlin built-in * (int.times) and + (int.plus) are not resolvable")
    }

    fun checkCallbackForMethodReference(filePath: String, uFile: UFile) {
        val facade = uFile.findFacade()
            ?: throw IllegalStateException("No facade found at ${uFile.asRefNames()}")
        // val x = Foo::bar
        val x = facade.fields.single()
        var barReference: PsiElement? = null
        x.accept(object : AbstractUastVisitor() {
            override fun visitCallableReferenceExpression(node: UCallableReferenceExpression): Boolean {
                barReference = node.resolve()
                return super.visitCallableReferenceExpression(node)
            }
        })
        Assertions.assertNotNull(barReference, "Foo::bar is not resolved")
        val barReferenceOrigin = (barReference as KtLightMethod).kotlinOrigin
        Assertions.assertTrue(barReferenceOrigin is KtNamedFunction, "Foo::bar is not a function")
        Assertions.assertEquals("Foo.bar", (barReferenceOrigin as KtNamedFunction).fqName?.asString())
    }

    fun checkCallbackForImports(filePath: String, uFile: UFile) {
        uFile.imports.forEach { uImport ->
            if ((uImport.sourcePsi as? KtImportDirective)?.text?.endsWith("sleep") == true) {
                // There are two static [sleep] in [java.lang.Thread], so the import (w/o knowing its usage) can't be resolved to
                // a single function, hence `null` (as [resolve] result).
                // TODO: make [UImportStatement] a subtype of [UMultiResolvable], instead of [UResolvable]?
                return@forEach
            }
            val resolvedImport = uImport.resolve()
                ?: throw IllegalStateException("Unresolved import: ${uImport.asRenderString()}")

            val expected = when (resolvedImport) {
                is PsiClass -> {
                    // import java.lang.Thread.*
                    resolvedImport.name == "Thread" || resolvedImport.name == "UncaughtExceptionHandler"
                }

                is PsiMethod -> {
                    // import java.lang.Thread.currentThread
                    resolvedImport.name == "currentThread" || resolvedImport.name == "emptyList"
                }

                is PsiField -> {
                    // import java.lang.Thread.NORM_PRIORITY
                    resolvedImport.name == "NORM_PRIORITY"
                }

                is KtNamedFunction -> {
                    // import kotlin.collections.emptyList
                    resolvedImport.isTopLevel && resolvedImport.name == "emptyList"
                }

                is KtProperty -> {
                    // import kotlin.Int.Companion.SIZE_BYTES
                    resolvedImport.name == "SIZE_BYTES"
                }

                else -> false
            }
            Assertions.assertTrue(expected, "Unexpected import: $resolvedImport")
        }
    }

    fun checkCallbackForReceiverFun(filePath: String, uFile: UFile) {
        val facade = uFile.findFacade()
            ?: throw IllegalStateException("No facade found at ${uFile.asRefNames()}")
        // ... String.foo() = this.length
        val foo = facade.methods.find { it.name == "foo" }
            ?: throw IllegalStateException("Target function not found at ${uFile.asRefNames()}")
        var thisReference: PsiElement? = foo
        foo.accept(object : AbstractUastVisitor() {
            override fun visitThisExpression(node: UThisExpression): Boolean {
                thisReference = node.resolve()
                return super.visitThisExpression(node)
            }
        })
        Assertions.assertNotNull(thisReference, "plain `this` has `null` label, but resolved to extension receiver")
        Assertions.assertEquals("java.lang.String", (thisReference as PsiParameter).type.canonicalText)
    }

    fun checkCallbackForResolve(uFilePath: String, uFile: UFile) {
        fun UElement.assertResolveCall(callText: String, methodName: String = callText.substringBefore("(")) {
            this.findElementByTextFromPsi<UCallExpression>(callText).let {
                val resolve = it.resolve() ?: throw AssertionError("resolving '$callText'")
                Assertions.assertEquals(methodName, resolve.name)
            }
        }

        uFile.findElementByTextFromPsi<UElement>("bar").getParentOfType<UMethod>()!!.let { barMethod ->
            barMethod.assertResolveCall("foo()")
            barMethod.assertResolveCall("inlineFoo()")
            barMethod.assertResolveCall("forEach { println(it) }", "forEach")
            barMethod.assertResolveCall("joinToString()")
            barMethod.assertResolveCall("last()")
            barMethod.assertResolveCall("setValue(\"123\")")
            barMethod.assertResolveCall("contains(2 as Int)", "longRangeContains")
            barMethod.assertResolveCall("IntRange(1, 2)")
        }

        uFile.findElementByTextFromPsi<UElement>("barT").getParentOfType<UMethod>()!!.assertResolveCall("foo()")

        uFile.findElementByTextFromPsi<UElement>("listT").getParentOfType<UMethod>()!!.let { barMethod ->
            barMethod.assertResolveCall("isEmpty()")
            barMethod.assertResolveCall("foo()")
        }
    }

    fun checkCallbackForRetention(uFilePath: String, uFile: UFile) {

        fun checkRetentionAndResolve(uAnnotation: UAnnotation) {
            if (uAnnotation.qualifiedName?.endsWith("Retention") == true) {
                val value = uAnnotation.findAttributeValue("value")
                val reference = value as? UReferenceExpression
                Assertions.assertNotNull(reference, "Can't find the reference to @Retention value")
                // Resolve @Retention value
                val resolvedValue = reference!!.resolve()
                Assertions.assertNotNull(resolvedValue, "Can't resolve @Retention value")
                Assertions.assertEquals("SOURCE", (resolvedValue as? PsiNamedElement)?.name)
            }
        }

        // Lookup @Anno directly from the source file
        val anno = uFile.classes.find { it.name == "Anno" }
            ?: throw IllegalStateException("Target class not found at ${uFile.asRefNames()}")
        Assertions.assertTrue(anno.isAnnotationType, "@Anno is not an annotation?!")
        anno.uAnnotations.forEach(::checkRetentionAndResolve)

        // Lookup @Anno indirectly from an annotated test class
        val testClass = uFile.classes.find { it.name == "TestClass" }
            ?: throw IllegalStateException("Target class not found at ${uFile.asRefNames()}")
        val annoOnTestClass = testClass.uAnnotations.find { it.qualifiedName?.endsWith("Anno") == true }
            ?: throw IllegalStateException("Target annotation not found at ${testClass.asSourceString()}")
        // Resolve @Anno to PsiClass
        val resolvedAnno = annoOnTestClass.resolve()
        Assertions.assertNotNull(resolvedAnno, "Can't resolve @Anno on TestClass")
        for (psi in resolvedAnno!!.annotations) {
            val uAnnotation = anno.uAnnotations.find { it.javaPsi == psi } ?: continue
            val rebuiltAnnotation = psi.toUElement(UAnnotation::class.java)
            Assertions.assertNotNull(rebuiltAnnotation, "Should be able to rebuild UAnnotation from $psi")
            Assertions.assertEquals(uAnnotation.qualifiedName, rebuiltAnnotation!!.qualifiedName)
            // Check Retention on a rebuilt UAnnotation
            checkRetentionAndResolve(rebuiltAnnotation)
        }
    }

    fun checkThreadSafe(uFilePath: String, uFile: UFile) {
        val safeClass = uFile.classes.find { it.name == "SafeClass" }
            ?: throw IllegalStateException("Target class not found at ${uFile.asRefNames()}")
        val k_delegate = safeClass.fields.find { it.name == "k\$delegate" }
            ?: throw IllegalStateException("Target field not found at ${safeClass.name}")
        // Without retrieving delegate expression type, it would be just "Lazy" (w/o type argument).
        Assertions.assertEquals("kotlin.Lazy<? extends SimpleSafeClass>", k_delegate.type.canonicalText)
    }
}
