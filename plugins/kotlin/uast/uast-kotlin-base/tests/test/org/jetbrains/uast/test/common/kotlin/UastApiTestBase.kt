// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.uast.test.common.kotlin

import com.intellij.openapi.application.ApplicationManager
import com.intellij.platform.uast.testFramework.env.findElementByText
import com.intellij.platform.uast.testFramework.env.findElementByTextFromPsi
import com.intellij.psi.LambdaUtil
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiArrayInitializerMemberValue
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiType
import com.intellij.psi.PsiTypes
import org.jetbrains.kotlin.asJava.toLightAnnotation
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.uast.UAnchorOwner
import org.jetbrains.uast.UAnnotation
import org.jetbrains.uast.UBlockExpression
import org.jetbrains.uast.UBreakExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UContinueExpression
import org.jetbrains.uast.UDeclarationsExpression
import org.jetbrains.uast.UDoWhileExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.UFile
import org.jetbrains.uast.UForEachExpression
import org.jetbrains.uast.UForExpression
import org.jetbrains.uast.UIdentifier
import org.jetbrains.uast.UIfExpression
import org.jetbrains.uast.UJumpExpression
import org.jetbrains.uast.ULabeledExpression
import org.jetbrains.uast.ULambdaExpression
import org.jetbrains.uast.ULiteralExpression
import org.jetbrains.uast.ULocalVariable
import org.jetbrains.uast.ULoopExpression
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UNamedExpression
import org.jetbrains.uast.UParameter
import org.jetbrains.uast.UReferenceExpression
import org.jetbrains.uast.UReturnExpression
import org.jetbrains.uast.USwitchClauseExpressionWithBody
import org.jetbrains.uast.USwitchExpression
import org.jetbrains.uast.UVariable
import org.jetbrains.uast.UWhileExpression
import org.jetbrains.uast.UYieldExpression
import org.jetbrains.uast.expressions.UInjectionHost
import org.jetbrains.uast.getAsJavaPsiElement
import org.jetbrains.uast.getContainingAnnotationEntry
import org.jetbrains.uast.getContainingUMethod
import org.jetbrains.uast.getParentOfType
import org.jetbrains.uast.getUastParentOfType
import org.jetbrains.uast.kotlin.BaseKotlinUastResolveProviderService
import org.jetbrains.uast.kotlin.KotlinUFunctionCallExpression
import org.jetbrains.uast.sourcePsiElement
import org.jetbrains.uast.toUElement
import org.jetbrains.uast.toUElementOfType
import org.jetbrains.uast.visitor.AbstractUastVisitor
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.fail
import kotlin.test.fail as kfail

interface UastApiTestBase {

    fun checkCallbackForAnnotationParameters(uFilePath: String, uFile: UFile) {
        val annotation = uFile.findElementByText<UAnnotation>("@IntRange(from = 10, to = 0)")
        Assertions.assertEquals(10L, annotation.findAttributeValue("from")?.evaluate())
        val toAttribute = annotation.findAttributeValue("to")!!
        Assertions.assertEquals(0L, toAttribute.evaluate())
        KotlinTestUtils.assertInstanceOf(annotation.psi.toUElement(), UAnnotation::class.java)
        KotlinTestUtils.assertInstanceOf(
            (annotation.psi as KtAnnotationEntry).toLightAnnotation().toUElement(),
            UAnnotation::class.java
        )
        KotlinTestUtils.assertInstanceOf(toAttribute.uastParent, UNamedExpression::class.java)
        KotlinTestUtils.assertInstanceOf(toAttribute.psi.toUElement()?.uastParent, UNamedExpression::class.java)

        checkFindAttributeDefaultValue(uFile)
        checkLiteralArraysTypes(uFile)
    }

    private fun checkFindAttributeDefaultValue(uFile: UFile) {
        val witDefaultValue = uFile.findElementByText<UAnnotation>("@WithDefaultValue")
        Assertions.assertEquals(42, witDefaultValue.findAttributeValue("value")!!.evaluate())
        Assertions.assertEquals(42, witDefaultValue.findAttributeValue(null)!!.evaluate())
    }

    private fun checkLiteralArraysTypes(uFile: UFile) {
        uFile.findElementByTextFromPsi<UCallExpression>("intArrayOf(1, 2, 3)").let { field ->
            Assertions.assertEquals("int[]", field.returnType?.canonicalText)
        }
        uFile.findElementByTextFromPsi<UCallExpression>("[1, 2, 3]").let { field ->
            Assertions.assertEquals("int[]", field.returnType?.canonicalText)
            Assertions.assertEquals("int", field.typeArguments.single().canonicalText)
        }
        uFile.findElementByTextFromPsi<UCallExpression>("[\"a\", \"b\", \"c\"]").let { field ->
            Assertions.assertEquals("java.lang.String[]", field.returnType?.canonicalText)
            Assertions.assertEquals("java.lang.String", field.typeArguments.single().canonicalText)
        }
    }

    fun checkCallbackForStringTemplateInClass(uFilePath: String, uFile: UFile) {
        val literalExpression = uFile.findElementByText<ULiteralExpression>("lorem")
        val psi = literalExpression.psi!!
        Assertions.assertTrue(psi is KtLiteralStringTemplateEntry)
        val literalExpressionAgain = psi.toUElement()
        Assertions.assertTrue(literalExpressionAgain is ULiteralExpression)
    }

    fun checkCallbackForStringTemplateWithVar(uFilePath: String, uFile: UFile) {
        val index = uFile.psi.text.indexOf("foo")
        val stringTemplate = uFile.psi.findElementAt(index)!!.getParentOfType<KtStringTemplateExpression>(false)
        val uLiteral = stringTemplate.toUElementOfType<ULiteralExpression>()
        Assertions.assertNull(uLiteral)
    }

    fun checkCallbackForNameContainingFile(uFilePath: String, uFile: UFile) {
        val foo = uFile.findElementByText<UClass>("class Foo")
        Assertions.assertEquals(uFile.psi, foo.nameIdentifier!!.containingFile)

        val bar = uFile.findElementByText<UMethod>("fun bar() {}")
        Assertions.assertEquals(uFile.psi, bar.nameIdentifier!!.containingFile)

        val xyzzy = uFile.findElementByText<UVariable>("val xyzzy: Int = 0")
        Assertions.assertEquals(uFile.psi, xyzzy.nameIdentifier!!.containingFile)
    }

    fun checkCallbackForDefaultImpls(uFilePath: String, uFile: UFile) {
        val bar = uFile.findElementByText<UMethod>("fun bar() = \"Hello!\"")
        Assertions.assertFalse(bar.psi.modifierList.hasExplicitModifier(PsiModifier.DEFAULT), bar.containingFile.text!!)
        Assertions.assertTrue(bar.psi.modifierList.hasModifierProperty(PsiModifier.DEFAULT), bar.containingFile.text!!)
    }

    fun checkCallbackForParameterPropertyWithAnnotation(uFilePath: String, uFile: UFile) {
        val test1 = uFile.classes.find { it.name == "Test1" }!!

        val constructor1 = test1.methods.find { it.name == "Test1" }!!
        Assertions.assertTrue(constructor1.uastParameters.first().annotations.any { it.qualifiedName == "MyAnnotation" })

        val getter1 = test1.methods.find { it.name == "getBar" }!!
        Assertions.assertFalse(getter1.annotations.any { it.qualifiedName == "MyAnnotation" })

        val setter1 = test1.methods.find { it.name == "setBar" }!!
        Assertions.assertFalse(setter1.annotations.any { it.qualifiedName == "MyAnnotation" })
        Assertions.assertFalse(setter1.uastParameters.first().annotations.any { it.qualifiedName == "MyAnnotation" })

        val test2 = uFile.classes.find { it.name == "Test2" }!!
        val constructor2 = test2.methods.find { it.name == "Test2" }!!
        Assertions.assertFalse(constructor2.uastParameters.first().annotations.any { it.qualifiedName?.startsWith("MyAnnotation") ?: false })

        val getter2 = test2.methods.find { it.name == "getBar" }!!
        getter2.annotations.single { it.qualifiedName == "MyAnnotation" }

        val setter2 = test2.methods.find { it.name == "setBar" }!!
        setter2.annotations.single { it.qualifiedName == "MyAnnotation2" }
        setter2.uastParameters.first().annotations.single { it.qualifiedName == "MyAnnotation3" }

        test2.fields.find { it.name == "bar" }!!.annotations.single { it.qualifiedName == "MyAnnotation5" }
    }

    fun checkCallbackForTypeInAnnotation(uFilePath: String, uFile: UFile) {
        val index = uFile.psi.text.indexOf("Test")
        val element = uFile.psi.findElementAt(index)!!.getParentOfType<KtUserType>(false)!!
        Assertions.assertNotNull(element.getUastParentOfType(UAnnotation::class.java))
    }

    fun checkCallbackForElvisType(uFilePath: String, uFile: UFile) {
        val elvisExpression = uFile.findElementByText<UExpression>("text ?: return")
        Assertions.assertEquals("String", elvisExpression.getExpressionType()!!.presentableText)
    }

    fun checkCallbackForIfStatement(uFilePath: String, uFile: UFile) {
        val psiFile = uFile.psi
        val element = psiFile.findElementAt(psiFile.text.indexOf("\"abc\""))!!
        val binaryExpression = element.getParentOfType<KtBinaryExpression>(false)!!
        val uBinaryExpression = uFile.languagePlugin.convertElementWithParent(binaryExpression, null)!!
        Assertions.assertInstanceOf(UIfExpression::class.java, uBinaryExpression.uastParent)
    }

    fun checkCallbackForWhenStringLiteral(uFilePath: String, uFile: UFile) {
        uFile.findElementByTextFromPsi<UInjectionHost>("\"abc\"").let { literalExpression ->
            val psi = literalExpression.psi!!
            Assertions.assertTrue(psi is KtStringTemplateExpression)
            Assertions.assertInstanceOf(USwitchClauseExpressionWithBody::class.java, literalExpression.uastParent)
        }

        uFile.findElementByTextFromPsi<UInjectionHost>("\"def\"").let { literalExpression ->
            val psi = literalExpression.psi!!
            Assertions.assertTrue(psi is KtStringTemplateExpression)
            Assertions.assertInstanceOf(USwitchClauseExpressionWithBody::class.java, literalExpression.uastParent)
        }

        uFile.findElementByTextFromPsi<UInjectionHost>("\"def1\"").let { literalExpression ->
            val psi = literalExpression.psi!!
            Assertions.assertTrue(psi is KtStringTemplateExpression)
            Assertions.assertInstanceOf(UBlockExpression::class.java, literalExpression.uastParent)
        }
    }

    fun checkCallbackForWhenAndDestructing(uFilePath: String, uFile: UFile) {
        uFile.findElementByTextFromPsi<UExpression>("val (bindingContext, statementFilter) = arr").let { e ->
            val uBlockExpression = e.getParentOfType<UBlockExpression>()
            Assertions.assertNotNull(uBlockExpression)
            val uMethod = uBlockExpression!!.getParentOfType<UMethod>()
            Assertions.assertNotNull(uMethod)
        }
    }

    fun checkCallbackForBrokenMethod(uFilePath: String, uFile: UFile) {
        uFile.accept(object : AbstractUastVisitor() {
            override fun visitCallExpression(node: UCallExpression): Boolean {
                node.returnType
                return false
            }
        })
    }

    fun checkCallbackForEnumValuesConstructors(uFilePath: String, uFile: UFile) {
        val enumEntry = uFile.findElementByTextFromPsi<UElement>("(\"system\")")
        enumEntry.accept(object : AbstractUastVisitor() {
            override fun visitCallExpression(node: UCallExpression): Boolean {
                val methodIdentifier = node.methodIdentifier
                Assertions.assertEquals("SYSTEM", methodIdentifier?.name)
                return super.visitCallExpression(node)
            }
        })
    }

    fun checkCallbackForEnumValueMembers(uFilePath: String, uFile: UFile) {
        val enumEntry = uFile.findElementByTextFromPsi<UElement>("(\"foo\")")
        enumEntry.accept(object : AbstractUastVisitor() {
            override fun visitCallExpression(node: UCallExpression): Boolean {
                val methodIdentifier = node.methodIdentifier
                Assertions.assertEquals("SHEET", methodIdentifier?.name)
                return super.visitCallExpression(node)
            }
        })
    }

    private fun <T, R> Iterable<T>.assertedFind(value: R, transform: (T) -> R): T =
        find { transform(it) == value }
            ?: throw AssertionError("'$value' not found, only ${this.joinToString { transform(it).toString() }}")

    private fun UFile.checkUastSuperTypes(refText: String, superTypes: List<String>) {
        findElementByTextFromPsi<UClass>(refText, false).let {
            Assertions.assertEquals(superTypes, it.uastSuperTypes.map { it.getQualifiedName() }, "base classes")
        }
    }

    fun checkCallbackForSuperCalls(uFilePath: String, uFile: UFile) {
        uFile.checkUastSuperTypes("class B", listOf("A"))
        uFile.checkUastSuperTypes("object O", listOf("A"))
        uFile.checkUastSuperTypes("InnerClass", listOf("A"))
        uFile.checkUastSuperTypes("object : A(\"textForAnon\")", listOf("A"))
    }

    fun checkCallbackForAnonymous(uFilePath: String, uFile: UFile) {
        uFile.checkUastSuperTypes("object : Runnable { override fun run() {} }", listOf("java.lang.Runnable"))
        uFile.checkUastSuperTypes(
            "object : Runnable, Closeable { override fun close() {} override fun run() {} }",
            listOf("java.lang.Runnable", "java.io.Closeable")
        )
        uFile.checkUastSuperTypes(
            "object : InputStream(), Runnable { override fun read(): Int = 0; override fun run() {} }",
            listOf("java.io.InputStream", "java.lang.Runnable")
        )
    }

    fun checkCallbackForTypeAliases(uFilePath: String, uFile: UFile) {
        val g = (uFile.psi as KtFile).declarations.single { it.name == "G" } as KtTypeAlias
        val originalType = g.getTypeReference()!!.typeElement as KtFunctionType
        val originalTypeParameters = originalType.parameterList.toUElement() as UDeclarationsExpression
        Assertions.assertTrue((originalTypeParameters.declarations.single() as UParameter).type.isValid)
    }

    fun checkCallbackForAnnotationComplex(uFilePath: String, uFile: UFile) {
        checkNestedAnnotation(uFile)
        checkNestedAnnotationParameters(uFile)
    }

    private fun checkNestedAnnotation(uFile: UFile) {
        uFile.findElementByTextFromPsi<UElement>("@AnnotationArray(value = Annotation(\"sv1\", \"sv2\"))", strict = true)
            .findElementByTextFromPsi<UElement>("Annotation(\"sv1\", \"sv2\")", strict = true)
            .sourcePsiElement
            .let { referenceExpression ->
                val convertedUAnnotation = (referenceExpression as KtReferenceExpression)
                    .toUElementOfType<UAnnotation>()
                    ?: throw AssertionError("haven't got annotation from $referenceExpression(${referenceExpression?.javaClass})")

                checkLeak(convertedUAnnotation)
                Assertions.assertEquals("Annotation", convertedUAnnotation.qualifiedName)
                val lightAnnotation = convertedUAnnotation.getAsJavaPsiElement(PsiAnnotation::class.java)
                    ?: throw AssertionError("can't get lightAnnotation from $convertedUAnnotation")
                Assertions.assertEquals("Annotation", lightAnnotation.qualifiedName)
                Assertions.assertEquals("Annotation", (convertedUAnnotation as UAnchorOwner).uastAnchor?.sourcePsi?.text)
            }
    }

    fun checkLeak(convertedUAnnotation: UAnnotation) {}

    private fun checkNestedAnnotationParameters(uFile: UFile) {
        fun UFile.annotationAndParam(refText: String, check: (PsiAnnotation, String?) -> Unit) {
            findElementByTextFromPsi<UElement>(refText)
                .let { expression ->
                    val (annotation: PsiAnnotation, paramname: String?) =
                        getContainingAnnotationEntry(expression) ?: kfail("annotation not found for '$refText' ($expression)")
                    check(annotation, paramname)
                }
        }

        uFile.annotationAndParam("sv1") { annotation, paramname ->
            Assertions.assertEquals("Annotation", annotation.qualifiedName)
            Assertions.assertEquals(null, paramname)
        }
        uFile.annotationAndParam("sv2") { annotation, paramname ->
            Assertions.assertEquals("Annotation", annotation.qualifiedName)
            Assertions.assertEquals(null, paramname)
        }
        uFile.annotationAndParam("sar1") { annotation, paramname ->
            Assertions.assertEquals("Annotation", annotation.qualifiedName)
            Assertions.assertEquals("strings", paramname)
        }
        uFile.annotationAndParam("sar2") { annotation, paramname ->
            Assertions.assertEquals("Annotation", annotation.qualifiedName)
            Assertions.assertEquals("strings", paramname)
        }
        uFile.annotationAndParam("[sar]1") { annotation, paramname ->
            Assertions.assertEquals("Annotation", annotation.qualifiedName)
            Assertions.assertEquals("strings", paramname)
            val attributeValue = annotation.findAttributeValue(paramname)!!
            val uastAnnotationParamValue = annotation.toUElementOfType<UAnnotation>()!!.findAttributeValue(paramname)!!

            fun assertEqualUast(expected: UElement, psiElement: PsiElement, converter: (PsiElement) -> UElement? = { it.toUElement() }) {
                Assertions.assertEquals(expected, converter(psiElement), "${psiElement.javaClass} should have been converted to ${expected}")
            }
            assertEqualUast(uastAnnotationParamValue, attributeValue)
            assertEqualUast(
                (uastAnnotationParamValue as UCallExpression).valueArguments[0],
                (attributeValue as PsiArrayInitializerMemberValue).initializers[0]
            )
            assertEqualUast(
                (uastAnnotationParamValue as UCallExpression).valueArguments[0],
                (attributeValue as PsiArrayInitializerMemberValue).initializers[0]
            ) { it.toUElementOfType<UInjectionHost>() }
        }
        uFile.annotationAndParam("[sar]2") { annotation, paramname ->
            Assertions.assertEquals("Annotation", annotation.qualifiedName)
            Assertions.assertEquals("strings", paramname)
        }
    }

    fun checkCallbackForParametersDisorder(uFilePath: String, uFile: UFile) {
        fun assertArguments(argumentsInPositionalOrder: List<String?>?, refText: String) =
            uFile.findElementByTextFromPsi<UCallExpression>(refText).let { call ->
                Assertions.assertEquals(
                    argumentsInPositionalOrder,
                    call.resolve()?.let { psiMethod ->
                        (0 until psiMethod.parameterList.parametersCount).map {
                            call.getArgumentForParameter(it)?.asRenderString()
                        }
                    }
                )
            }

        assertArguments(listOf("2", "2.2"), "global(b = 2.2F, a = 2)")
        assertArguments(listOf(null, "\"bbb\""), "withDefault(d = \"bbb\")")
        assertArguments(listOf("1.3", "3.4"), "atan2(1.3, 3.4)")
        assertArguments(null, "unresolvedMethod(\"param1\", \"param2\")")
        assertArguments(listOf("\"%i %i %i\"", "varargs 1 : 2 : 3"), "format(\"%i %i %i\", 1, 2, 3)")
        assertArguments(listOf("\"%i %i %i\"", "varargs arrayOf(1, 2, 3)"), "format(\"%i %i %i\", arrayOf(1, 2, 3))")
        assertArguments(
            listOf("\"%i %i %i\"", "varargs arrayOf(1, 2, 3) : arrayOf(4, 5, 6)"),
            "format(\"%i %i %i\", arrayOf(1, 2, 3), arrayOf(4, 5, 6))"
        )
        assertArguments(listOf("\"%i %i %i\"", "\"\".chunked(2).toTypedArray()"), "format(\"%i %i %i\", *\"\".chunked(2).toTypedArray())")
        assertArguments(listOf("\"def\"", "8", "7.0"), "with2Receivers(8, 7.0F)")
    }

    fun checkCallbackForLambdas(uFilePath: String, uFile: UFile) {
        checkUtilsStreamLambda(uFile)
        checkLambdaParamCall(uFile)
        checkLocalLambdaCall(uFile)
    }

    private fun checkUtilsStreamLambda(uFile: UFile) {
        val lambda = uFile.findElementByTextFromPsi<ULambdaExpression>("{ it.isEmpty() }")
        Assertions.assertEquals(
            "java.util.function.Predicate<? super java.lang.String>",
            lambda.functionalInterfaceType?.canonicalText
        )
        Assertions.assertEquals(
            "kotlin.jvm.functions.Function1<? super java.lang.String,? extends java.lang.Boolean>",
            lambda.getExpressionType()?.canonicalText
        )
        val uCallExpression = lambda.uastParent as? UCallExpression ?: throw AssertionError("UCallExpression expected")
        Assertions.assertTrue(uCallExpression.valueArguments.contains(lambda))
    }

    private fun checkLambdaParamCall(uFile: UFile) {
        val lambdaCall = uFile.findElementByTextFromPsi<UCallExpression>("selectItemFunction()")
        Assertions.assertEquals(
            "UIdentifier (Identifier (selectItemFunction))",
            lambdaCall.methodIdentifier?.asLogString()
        )
        Assertions.assertEquals(
            "selectItemFunction",
            lambdaCall.methodIdentifier?.name
        )
        Assertions.assertEquals(
            "invoke",
            lambdaCall.methodName
        )
        val receiver = lambdaCall.receiver ?: kfail("receiver expected")
        Assertions.assertEquals("UReferenceExpression", receiver.asLogString())
        val uParameter = (receiver as UReferenceExpression).resolve().toUElement() ?: kfail("UElement expected")
        Assertions.assertEquals("UParameter (name = selectItemFunction)", uParameter.asLogString())
    }

    private fun checkLocalLambdaCall(uFile: UFile) {
        val lambdaCall = uFile.findElementByTextFromPsi<UCallExpression>("baz()")
        Assertions.assertEquals(
            "UIdentifier (Identifier (baz))",
            lambdaCall.methodIdentifier?.asLogString()
        )
        Assertions.assertEquals(
            "baz",
            lambdaCall.methodIdentifier?.name
        )
        Assertions.assertEquals(
            "invoke",
            lambdaCall.methodName
        )
        val receiver = lambdaCall.receiver ?: kfail("receiver expected")
        Assertions.assertEquals("UReferenceExpression", receiver.asLogString())
        val uParameter = (receiver as UReferenceExpression).resolve().toUElement() ?: kfail("UElement expected")
        Assertions.assertEquals("ULocalVariable (name = baz)", uParameter.asLogString())
    }

    fun checkCallbackForLocalDeclarations(uFilePath: String, uFile: UFile) {
        checkLocalDeclarationCall(uFile)
        checkLocalConstructorCall(uFile)
    }

    private fun checkLocalDeclarationCall(uFile: UFile) {
        val localFunction =
            uFile.findElementByTextFromPsi<UElement>("bar() == Local()", strict = true).findElementByText<UCallExpression>("bar()")
        Assertions.assertEquals(
            "UIdentifier (Identifier (bar))",
            localFunction.methodIdentifier?.asLogString()
        )
        Assertions.assertEquals(
            "bar",
            localFunction.methodIdentifier?.name
        )
        Assertions.assertEquals(
            "bar",
            localFunction.methodName
        )
        val localFunctionResolved = localFunction.resolve()
        Assertions.assertNotNull(localFunctionResolved)
        val receiver = localFunction.receiver ?: kfail("receiver expected")
        Assertions.assertEquals("UReferenceExpression", receiver.asLogString())
        val uVariable = (receiver as UReferenceExpression).resolve().toUElement() ?: kfail("UElement expected")
        Assertions.assertEquals("ULocalVariable (name = bar)", uVariable.asLogString())
        Assertions.assertEquals((uVariable as ULocalVariable).uastInitializer, localFunctionResolved.toUElement())
    }

    private fun checkLocalConstructorCall(uFile: UFile) {
        val localFunction =
            uFile.findElementByTextFromPsi<UElement>("bar() == Local()", strict = true).findElementByText<UCallExpression>("Local()")
        Assertions.assertEquals(
            "UIdentifier (Identifier (Local))",
            localFunction.methodIdentifier?.asLogString()
        )
        Assertions.assertEquals(
            "Local",
            localFunction.methodIdentifier?.name
        )
        Assertions.assertEquals(
            "<init>",
            localFunction.methodName
        )
        val localFunctionResolved = localFunction.resolve()
        Assertions.assertNotNull(localFunctionResolved)
        val classReference = localFunction.classReference ?: kfail("classReference expected")
        Assertions.assertEquals(
            "USimpleNameReferenceExpression (identifier = Local, resolvesTo = PsiClass: Local)",
            classReference.asLogString()
        )
        val localClass = classReference.resolve().toUElement() ?: kfail("UElement expected")
        Assertions.assertEquals("UClass (name = Local)", localClass.asLogString())
        val localPrimaryConstructor = localFunctionResolved.toUElementOfType<UMethod>() ?: kfail("constructor expected")
        Assertions.assertTrue(localPrimaryConstructor.isConstructor)
        Assertions.assertEquals(localClass.javaPsi, (localPrimaryConstructor.javaPsi as PsiMethod).containingClass)
    }

    fun checkCallbackForElvis(uFilePath: String, uFile: UFile) {
        Assertions.assertEquals(
            "UTypeReferenceExpression (name = java.lang.String)",
            uFile.findElementByTextFromPsi<UMethod>("fun foo(bar: String): String? = null").returnTypeReference?.asLogString()
        )
        Assertions.assertEquals(
            null,
            uFile.findElementByTextFromPsi<UMethod>("fun bar() = 42").returnTypeReference?.asLogString()
        )
    }

    fun checkCallbackForTypeReferences(uFilePath: String, uFile: UFile) {
        run {
            val localVariable = uFile.findElementByTextFromPsi<UVariable>("val varWithType: String? = \"Not Null\"")
            val typeReference = localVariable.typeReference
            Assertions.assertEquals("java.lang.String", typeReference?.getQualifiedName())
            val sourcePsi = typeReference?.sourcePsi ?: kfail("no sourcePsi")
            Assertions.assertTrue(sourcePsi.isPhysical, "sourcePsi = $sourcePsi should be physical")
            Assertions.assertEquals("String?", sourcePsi.text)
        }

        run {
            val localVariable = uFile.findElementByTextFromPsi<UVariable>("val varWithoutType = \"lorem ipsum\"")
            val typeReference = localVariable.typeReference
            Assertions.assertEquals("java.lang.String", typeReference?.getQualifiedName())
            Assertions.assertNull(typeReference?.sourcePsi)
        }

        run {
            val localVariable = uFile.findElementByTextFromPsi<UVariable>("parameter: Int")
            val typeReference = localVariable.typeReference
            Assertions.assertEquals("int", typeReference?.type?.presentableText)
            val sourcePsi = typeReference?.sourcePsi ?: kfail("no sourcePsi")
            Assertions.assertTrue(sourcePsi.isPhysical, "sourcePsi = $sourcePsi should be physical")
            Assertions.assertEquals("Int", sourcePsi.text)
        }
    }

    fun checkCallbackForReifiedReturnType(uFilePath: String, uFile: UFile) {
        val methods = uFile.classes.flatMap { it.methods.asIterable() }
        Assertions.assertEquals("""
                function1 -> PsiType:void
                function2 -> PsiType:T
                function2CharSequence -> PsiType:T extends PsiType:CharSequence
                copyWhenGreater -> PsiType:B extends PsiType:T extends PsiType:CharSequence, PsiType:Comparable<? super T>
                function3 -> PsiType:void
                function4 -> PsiType:T
                function5 -> PsiType:int
                function6 -> PsiType:T
                function7 -> PsiType:T
                function8 -> PsiType:T
                function9 -> PsiType:T
                function10 -> PsiType:T
                function11 -> PsiType:T
                function11CharSequence -> PsiType:T extends PsiType:CharSequence
                function12CharSequence -> PsiType:B extends PsiType:T extends PsiType:CharSequence
                Foo -> null
                foo -> PsiType:Z extends PsiType:T
            """.trimIndent(), methods.joinToString("\n") { m ->
            buildString {
                append(m.name).append(" -> ")
                fun PsiType.typeWithExtends(): String = buildString {
                    append(this@typeWithExtends)
                    (this@typeWithExtends as? PsiClassType)?.resolve()?.extendsList?.referencedTypes?.takeIf { it.isNotEmpty() }
                        ?.let { e ->
                            append(" extends ")
                            append(e.joinToString(", ") { it.typeWithExtends() })
                        }
                }
                append(m.returnType?.typeWithExtends())
            }
        })
        for (method in methods.drop(3)) {
            Assertions.assertEquals(method.returnType, method.returnType, "assert return types comparable for '${method.name}'")
        }
    }

    fun checkCallbackForReifiedParameters(uFilePath: String, uFile: UFile) {
        val methods = uFile.classes.flatMap { it.methods.asIterable() }

        for (method in methods) {
            Assertions.assertNotNull(method.sourcePsi, "method ${method.name} should have source")
            Assertions.assertEquals(
                method,
                method.sourcePsi.toUElement(),
                "method ${method.name} should be equals to converted from sourcePsi"
            )
            Assertions.assertEquals(method, method.javaPsi.toUElement(), "method ${method.name} should be equals to converted from javaPsi")

            for (parameter in method.uastParameters) {
                Assertions.assertNotNull(parameter.sourcePsi, "parameter ${parameter.name} should have source")
                Assertions.assertEquals(
                    parameter,
                    parameter.sourcePsi.toUElementOfType<UParameter>(),
                    "parameter ${parameter.name} of method ${method.name} should be equals to converted from sourcePsi"
                )
                Assertions.assertEquals(
                    parameter,
                    parameter.javaPsi.toUElement(),
                    "parameter ${parameter.name} of method ${method.name} should be equals to converted from javaPsi"
                )
            }
        }
    }

    fun checkCallbackForLambdaParameters(uFilePath: String, uFile: UFile) {
        val errors = mutableListOf<String>()
        uFile.accept(object : AbstractUastVisitor() {
            override fun visitLambdaExpression(node: ULambdaExpression): Boolean {
                kotlin.runCatching {
                    val classResolveResult =
                        (node.getExpressionType() as? PsiClassType)?.resolveGenerics() ?: kfail("cannot resolve lambda")
                    val psiMethod =
                        LambdaUtil.getFunctionalInterfaceMethod(classResolveResult.element) ?: kfail("cannot get method signature")
                    val methodParameters = psiMethod.getSignature(classResolveResult.substitutor).parameterTypes.toList()
                    val lambdaParameters = node.parameters.map { it.type }

                    Assertions.assertEquals(methodParameters.size, lambdaParameters.size, "parameter lists size are different")
                    methodParameters.zip(lambdaParameters).forEachIndexed { index, (interfaceParamType, lambdaParamType) ->
                        Assertions.assertTrue(
                            interfaceParamType.isAssignableFrom(lambdaParamType),
                            "unexpected types for param $index: $lambdaParamType cannot be assigned to $interfaceParamType"
                        )
                    }
                }.onFailure {
                    errors += "${node.getContainingUMethod()?.name}: ${it.message}"
                }

                return super.visitLambdaExpression(node)
            }
        })

        Assertions.assertTrue(
            errors.isEmpty(),
            errors.joinToString(separator = "\n", postfix = "", prefix = "") { it }
        )
    }

    fun checkCallbackForComplicatedTypes(uFilePath: String, uFile: UFile) {
        val render = StringBuilder()
        uFile.accept(object : AbstractUastVisitor() {
            override fun visitCallExpression(node: UCallExpression): Boolean {
                render.appendLine("${node.asRenderString()} -> typeArguments: ${node.typeArguments}")
                return super.visitCallExpression(node)
            }
        })
        Assertions.assertEquals(
            """
                TypeBase() -> typeArguments: [PsiType:T]
                getGenericSuperclass() -> typeArguments: []
                getActualTypeArguments() -> typeArguments: []
                first() -> typeArguments: []
            """.trimIndent(), render.toString().trimEnd()
        )
    }

    fun checkCallbackForSAM(uFilePath: String, uFile: UFile, t: String, v: String) {
        Assertions.assertNull(uFile.findElementByText<ULambdaExpression>("{ /* Not SAM */ }").functionalInterfaceType)
        Assertions.assertEquals(
            "java.lang.Runnable",
            uFile.findElementByText<ULambdaExpression>("{/* Variable */}").functionalInterfaceType?.canonicalText
        )
        Assertions.assertEquals(
            "java.lang.Runnable",
            uFile.findElementByText<ULambdaExpression>("{/* Assignment */}").functionalInterfaceType?.canonicalText
        )
        Assertions.assertEquals(
            "java.lang.Runnable",
            uFile.findElementByText<ULambdaExpression>("{/* Type Cast */}").functionalInterfaceType?.canonicalText
        )
        Assertions.assertEquals(
            "java.lang.Runnable",
            uFile.findElementByText<ULambdaExpression>("{/* Argument */}").functionalInterfaceType?.canonicalText
        )
        Assertions.assertEquals(
            "java.lang.Runnable",
            uFile.findElementByText<ULambdaExpression>("{/* Return */}").functionalInterfaceType?.canonicalText
        )
        Assertions.assertEquals(
            "java.lang.Runnable",
            uFile.findElementByText<ULambdaExpression>("{ /* SAM */ }").functionalInterfaceType?.canonicalText
        )
        Assertions.assertEquals(
            "java.lang.Runnable",
            uFile.findElementByText<ULambdaExpression>("{ return@Runnable }").functionalInterfaceType?.canonicalText
        )
        Assertions.assertEquals(
            "java.lang.Runnable",
            uFile.findElementByText<ULambdaExpression>("{ return@l }").functionalInterfaceType?.canonicalText
        )
        Assertions.assertEquals(
            "java.lang.Runnable",
            uFile.findElementByText<ULambdaExpression>("{ println(\"hello1\") }").functionalInterfaceType?.canonicalText
        )
        Assertions.assertEquals(
            "java.lang.Runnable",
            uFile.findElementByText<ULambdaExpression>("{ println(\"hello2\") }").functionalInterfaceType?.canonicalText
        )
        val call = uFile.findElementByText<UCallExpression>("Runnable { println(\"hello2\") }")
        Assertions.assertEquals(
            "java.lang.Runnable",
            (call.classReference?.resolve() as? PsiClass)?.qualifiedName
        )
        Assertions.assertEquals(
            "java.util.function.Supplier<$t>",
            uFile.findElementByText<ULambdaExpression>("{ \"Supplier\" }").functionalInterfaceType?.canonicalText
        )
        Assertions.assertEquals(
            "java.util.concurrent.Callable<$v>",
            uFile.findElementByText<ULambdaExpression>("{ \"Callable\" }").functionalInterfaceType?.canonicalText
        )
    }

    fun checkCallbackForSimple(uFilePath: String, uFile: UFile) {
        val simpleClass = uFile.classes.find { it.name == "Simple" }
            ?: throw IllegalStateException("Target class not found at ${uFile.asRefNames()}")

        val m = simpleClass.methods.find { it.name == "method" }
            ?: throw IllegalStateException("Target function not found at ${uFile.asRefNames()}")
        // type delegated from LC
        Assertions.assertEquals(PsiTypes.voidType(), m.returnType)
        // type through the base service
        val service = ApplicationManager.getApplication().getService(BaseKotlinUastResolveProviderService::class.java)
        Assertions.assertEquals(PsiTypes.voidType(), service.getType(m.sourcePsi as KtDeclaration, m as UElement))

        val functionCall = m.findElementByText<UElement>("println").uastParent as KotlinUFunctionCallExpression
        // type through the base service: KotlinUElementWithType#getExpressionType
        Assertions.assertEquals("kotlin.Unit", functionCall.getExpressionType()?.canonicalText)
    }

    fun checkSwitchYieldTargets(uFilePath: String, uFile: UFile) {
        uFile.accept(object : AbstractUastVisitor() {
            private val switches: MutableList<USwitchExpression> = mutableListOf()

            override fun visitSwitchExpression(node: USwitchExpression): Boolean {
                switches.add(node)
                return super.visitSwitchExpression(node)
            }

            override fun afterVisitSwitchExpression(node: USwitchExpression) {
                switches.remove(node)
                super.afterVisitSwitchExpression(node)
            }

            override fun visitYieldExpression(node: UYieldExpression): Boolean {
                Assertions.assertNotNull(node.jumpTarget)
                Assertions.assertTrue(node.jumpTarget in switches)
                return super.visitYieldExpression(node)
            }
        })
    }

    fun checkCallbackForRetention(uFilePath: String, uFile: UFile) {
        val anno = uFile.classes.find { it.name == "Anno" }
            ?: throw IllegalStateException("Target class not found at ${uFile.asRefNames()}")
        Assertions.assertTrue(anno.isAnnotationType, "@Anno is not an annotation?!")
        for (psi in anno.javaPsi.annotations) {
            val uAnnotation = anno.uAnnotations.find { it.javaPsi == psi } ?: continue
            val rebuiltAnnotation = psi.toUElement(UAnnotation::class.java)
            Assertions.assertNotNull(rebuiltAnnotation, "Should be able to rebuild UAnnotation from $psi")
            Assertions.assertEquals(uAnnotation.qualifiedName, rebuiltAnnotation!!.qualifiedName)

            if (rebuiltAnnotation.qualifiedName?.endsWith("Retention") == true) {
                val value = rebuiltAnnotation.findAttributeValue("value")
                val reference = value as? UReferenceExpression
                Assertions.assertNotNull(reference, "Can't find the reference to @Retention value")
                Assertions.assertEquals("SOURCE", (reference?.referenceNameElement as? UIdentifier)?.name)
            }
        }
    }

    fun checkReturnJumpTargets(uFilePath: String, uFile: UFile) {
        uFile.accept(object : AbstractUastVisitor() {
            private val methods: MutableList<UMethod> = mutableListOf()
            private val lambdas: MutableList<ULambdaExpression> = mutableListOf()
            private val labels : MutableList<ULabeledExpression> = mutableListOf()

            override fun visitMethod(node: UMethod): Boolean {
                methods.add(node)
                return super.visitMethod(node)
            }

            override fun afterVisitMethod(node: UMethod) {
                methods.remove(node)
                super.afterVisitMethod(node)
            }

            override fun visitLambdaExpression(node: ULambdaExpression): Boolean {
                lambdas.add(node)
                return super.visitLambdaExpression(node)
            }

            override fun afterVisitLambdaExpression(node: ULambdaExpression) {
                lambdas.remove(node)
                super.afterVisitLambdaExpression(node)
            }

            override fun visitLabeledExpression(node: ULabeledExpression): Boolean {
                labels.add(node)
                return super.visitLabeledExpression(node)
            }

            override fun afterVisitLabeledExpression(node: ULabeledExpression) {
                labels.remove(node)
                super.afterVisitLabeledExpression(node)
            }

            override fun visitReturnExpression(node: UReturnExpression): Boolean {
                Assertions.assertNotNull(node.jumpTarget)
                when (val returnTarget = node.jumpTarget) {
                    is UMethod -> { // return@foo
                        Assertions.assertTrue(returnTarget in methods)
                    }
                    is ULambdaExpression -> { // return@forEach
                        Assertions.assertTrue(returnTarget in lambdas)
                    }
                    else -> fail("Unexpected return target: $returnTarget")
                }
                return super.visitReturnExpression(node)
            }
        })
    }

    fun checkBreakAndContinueJumpTargets(uFilePath: String, uFile: UFile) {
        uFile.accept(object : AbstractUastVisitor() {
            private val loops: MutableList<ULoopExpression> = mutableListOf()
            private val labels: MutableList<ULabeledExpression> = mutableListOf()

            override fun visitWhileExpression(node: UWhileExpression): Boolean {
                loops.add(node)
                return super.visitWhileExpression(node)
            }

            override fun afterVisitWhileExpression(node: UWhileExpression) {
                loops.remove(node)
                super.afterVisitWhileExpression(node)
            }

            override fun visitDoWhileExpression(node: UDoWhileExpression): Boolean {
                loops.add(node)
                return super.visitDoWhileExpression(node)
            }

            override fun afterVisitDoWhileExpression(node: UDoWhileExpression) {
                loops.remove(node)
                super.afterVisitDoWhileExpression(node)
            }

            override fun visitForExpression(node: UForExpression): Boolean {
                loops.add(node)
                return super.visitForExpression(node)
            }

            override fun afterVisitForExpression(node: UForExpression) {
                loops.remove(node)
                super.afterVisitForExpression(node)
            }

            override fun visitForEachExpression(node: UForEachExpression): Boolean {
                loops.add(node)
                return super.visitForEachExpression(node)
            }

            override fun afterVisitForEachExpression(node: UForEachExpression) {
                loops.remove(node)
                super.afterVisitForEachExpression(node)
            }

            override fun visitLabeledExpression(node: ULabeledExpression): Boolean {
                labels.add(node)
                return super.visitLabeledExpression(node)
            }

            override fun afterVisitLabeledExpression(node: ULabeledExpression) {
                labels.remove(node)
                super.afterVisitLabeledExpression(node)
            }

            override fun visitBreakExpression(node: UBreakExpression): Boolean {
                checkLoopJumpTarget(node)
                return super.visitBreakExpression(node)
            }

            override fun visitContinueExpression(node: UContinueExpression): Boolean {
                checkLoopJumpTarget(node)
                return super.visitContinueExpression(node)
            }

            private inline fun <reified T : UJumpExpression> checkLoopJumpTarget(node: T) {
                val name = T::class.java.simpleName
                Assertions.assertNotNull(node.jumpTarget, "$name.jumpTarget should not be null")
                val jumpTarget = node.jumpTarget
                Assertions.assertTrue(
                    jumpTarget is ULoopExpression,
                    "$name.jumpTarget should be ULoopExpression but was: ${jumpTarget?.javaClass?.name}"
                )
                if (node.label != null) {
                    val matchingLabel = labels.lastOrNull { it.label == node.label }
                    Assertions.assertNotNull(matchingLabel, "Matching label for $name@${node.label} not found")
                    Assertions.assertEquals(
                        matchingLabel?.expression,
                        jumpTarget,
                        "$name jump target for $name@${node.label} should be the target loop"
                    )
                } else {
                    val innermostLoop = loops.lastOrNull()
                    Assertions.assertNotNull(innermostLoop, "Enclosing loop for $name not found")
                    Assertions.assertEquals(
                        innermostLoop,
                        jumpTarget,
                        "Unlabeled $name jump target should be the innermost loop"
                    )
                }
            }
        })
    }

    fun checkCallbackForComplexStrings(uFilePath: String, uFile: UFile) {
        Assertions.assertEquals(
            "\"\"\"\n        text=text\n    \"\"\".trimIndent()",
            uFile.findElementByText<UInjectionHost>("\"\"\"\n        text=text\n    \"\"\"").getStringRoomExpression().sourcePsi?.text
        )
        Assertions.assertEquals(
            "\"\"\"\n        | margined\n    \"\"\".trimMargin()",
            uFile.findElementByText<UInjectionHost>("\"\"\"\n        | margined\n    \"\"\"").getStringRoomExpression().sourcePsi?.text
        )
        Assertions.assertEquals(
            "\"bar\"",
            uFile.findElementByTextFromPsi<UInjectionHost>("\"bar\"").getStringRoomExpression().sourcePsi?.text
        )
        Assertions.assertEquals(
            "\"abc\" + \"cde\" + \"efg\"",
            uFile.findElementByTextFromPsi<UInjectionHost>("\"efg\"").getStringRoomExpression().sourcePsi?.text
        )
    }
}
