// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.uast.test.common.kotlin

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.platform.uast.testFramework.env.findElementByTextFromPsi
import com.intellij.platform.uast.testFramework.env.findUElementByTextFromPsi
import com.intellij.psi.PsiArrayInitializerMemberValue
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiField
import com.intellij.psi.PsiLiteral
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.PsiParameter
import com.intellij.psi.PsiRecursiveElementVisitor
import com.intellij.psi.PsiTypes
import com.intellij.psi.PsiVariable
import com.intellij.psi.util.InheritanceUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import junit.framework.TestCase
import org.jetbrains.annotations.NotNull
import org.jetbrains.annotations.Nullable
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtModifierListOwner
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.util.OperatorNameConventions
import org.jetbrains.uast.UAnnotation
import org.jetbrains.uast.UBinaryExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UCallableReferenceExpression
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UClassLiteralExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.UField
import org.jetbrains.uast.UFile
import org.jetbrains.uast.UForEachExpression
import org.jetbrains.uast.UIdentifier
import org.jetbrains.uast.ULambdaExpression
import org.jetbrains.uast.ULiteralExpression
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UParameter
import org.jetbrains.uast.UParenthesizedExpression
import org.jetbrains.uast.UPostfixExpression
import org.jetbrains.uast.UPrefixExpression
import org.jetbrains.uast.UQualifiedReferenceExpression
import org.jetbrains.uast.UReferenceExpression
import org.jetbrains.uast.UResolvable
import org.jetbrains.uast.UReturnExpression
import org.jetbrains.uast.USimpleNameReferenceExpression
import org.jetbrains.uast.UThrowExpression
import org.jetbrains.uast.UVariable
import org.jetbrains.uast.UastCallKind
import org.jetbrains.uast.UastFacade
import org.jetbrains.uast.UastVisibility
import org.jetbrains.uast.asRecursiveLogString
import org.jetbrains.uast.getParentOfType
import org.jetbrains.uast.getUCallExpression
import org.jetbrains.uast.kotlin.BaseKotlinUastResolveProviderService
import org.jetbrains.uast.kotlin.KotlinConstructorUMethod
import org.jetbrains.uast.skipParenthesizedExprDown
import org.jetbrains.uast.textRange
import org.jetbrains.uast.toUElement
import org.jetbrains.uast.toUElementOfType
import org.jetbrains.uast.tryResolve
import org.jetbrains.uast.util.isConstructorCall
import org.jetbrains.uast.visitor.AbstractUastVisitor
import kotlin.math.PI

interface UastApiFixtureTestBase {

    fun checkAssigningArrayElementType(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "MyClass.kt", """ 
            fun foo() {
                val arr = arrayOfNulls<List<*>>(10)
                arr[0] = emptyList<Any>()
                
                val lst = mutableListOf<List<*>>()
                lst[0] = emptyList<Any>()
            }
        """
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            TestCase.assertEquals(
                "java.util.List<?>",
                uFile.findElementByTextFromPsi<UExpression>("arr[0]").getExpressionType()?.canonicalText
            )
            TestCase.assertEquals(
                "java.util.List<?>",
                uFile.findElementByTextFromPsi<UExpression>("lst[0]").getExpressionType()?.canonicalText
            )
        }
    }

    fun checkArgumentForParameter_smartcast(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                open class A
                class B : A()

                private fun processB(b: B): Int = 2

                fun test(a: A) {
                    if (a is B) {
                        process<caret>B(a)
                    }
                }
            """.trimIndent()
        )

        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            val arg = uCallExpression.getArgumentForParameter(0)
            TestCase.assertNotNull(arg)
            TestCase.assertTrue(arg is USimpleNameReferenceExpression)
            TestCase.assertEquals("a", (arg as? USimpleNameReferenceExpression)?.resolvedName)
        }
    }

    fun checkCallableReferenceWithGeneric(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
               class NonGenericClass
               val reference1 = NonGenericClass::equals

               class GenericClass<T>
               val reference2 = GenericClass<String>::equals 
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            var count = 0
            val expectedQualifierTypes = listOf(
                "NonGenericClass",
                "GenericClass<java.lang.String>",
            )
            val expectedQualifiedExpressionKind = listOf(
                USimpleNameReferenceExpression::class,
                UCallExpression::class, // Type<TypeArgument> is parsed as KtCallElement
            )
            uFile.accept(
                object : AbstractUastVisitor() {
                    override fun visitCallableReferenceExpression(node: UCallableReferenceExpression): Boolean {
                        TestCase.assertEquals(expectedQualifierTypes[count], node.qualifierType?.canonicalText)
                        TestCase.assertTrue(expectedQualifiedExpressionKind[count].isInstance(node.qualifierExpression))
                        count++
                        return super.visitCallableReferenceExpression(node)
                    }
                }
            )
            TestCase.assertEquals(2, count)
        }
    }

    fun checkCallableReferenceWithGeneric_convertedToSAM(myFixture: JavaCodeInsightTestFixture, isK2: Boolean) {
        myFixture.configureByText(
            "main.kt", """
                import java.lang.Runnable
                import java.util.function.Supplier

                class GenericClass<T> { fun foo(): T = TODO() }
                val runnable1 = Runnable(GenericClass<Any>()::foo)
                val runnable2 = Runnable(GenericClass<String>()::foo)
                val supplier1 = Supplier<Any>(GenericClass<Any>()::foo)
                val supplier2 = Supplier<Any>(GenericClass<String>()::foo)
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            var count = 0
            val expectedQualifierTypes = listOf(
                "GenericClass<java.lang.Object>",
                "GenericClass<java.lang.String>",
                "GenericClass<java.lang.Object>",
                "GenericClass<java.lang.String>",
            )
            // In K2, for SAM conversion to Runnable, method references are resolved as
            // () -> Unit and then mapped to Function0<? extends Unit>.
            val func = if (isK2) "kotlin.jvm.functions.Function0" else "kotlin.reflect.KFunction"
            val expectedExpressionTypes = listOf(
                "$func<? extends kotlin.Unit>",
                "$func<? extends kotlin.Unit>",
                "kotlin.reflect.KFunction<? extends java.lang.Object>",
                "kotlin.reflect.KFunction<? extends java.lang.String>",
            )
            uFile.accept(
                object : AbstractUastVisitor() {
                    override fun visitCallableReferenceExpression(node: UCallableReferenceExpression): Boolean {
                        TestCase.assertEquals(expectedQualifierTypes[count], node.qualifierType?.canonicalText)
                        TestCase.assertEquals(expectedExpressionTypes[count], node.getExpressionType()?.canonicalText)
                        count++
                        return super.visitCallableReferenceExpression(node)
                    }
                }
            )
            TestCase.assertEquals(4, count)
        }
    }

    fun checkDivByZero(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "MyClass.kt", """
            val p = 1 / 0
        """
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val p = uFile.findElementByTextFromPsi<UVariable>("p", strict = false)
            TestCase.assertNotNull("can't convert property p", p)
            TestCase.assertNotNull("can't find property initializer", p.uastInitializer)
            TestCase.assertNull("Should not see ArithmeticException", p.uastInitializer?.evaluate())
        }
    }

    fun checkDetailsOfDeprecatedHidden(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            // Example from KTIJ-18039
            "MyClass.kt", """
            @Deprecated(level = DeprecationLevel.WARNING, message="subject to change")
            fun test1() { }
            @Deprecated(level = DeprecationLevel.HIDDEN, message="no longer supported")
            fun test2() = Test(22)
            
            class Test(private val parameter: Int)  {
                @Deprecated(message = "Binary compatibility", level = DeprecationLevel.HIDDEN)
                constructor() : this(42)
            }
        """
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            val test1 = uFile.findElementByTextFromPsi<UMethod>("test1", strict = false)
            TestCase.assertNotNull("can't convert function test1", test1)
            // KTIJ-18716
            TestCase.assertTrue("Warning level, hasAnnotation", test1.javaPsi.hasAnnotation("kotlin.Deprecated"))
            // KTIJ-18039
            TestCase.assertTrue("Warning level, isDeprecated", test1.javaPsi.isDeprecated)
            // KTIJ-18720
            TestCase.assertTrue("Warning level, public", test1.javaPsi.hasModifierProperty(PsiModifier.PUBLIC))
            // KTIJ-23807
            TestCase.assertTrue("Warning level, nullability", test1.javaPsi.annotations.none { it.isNullnessAnnotation })

            val test2 = uFile.findElementByTextFromPsi<UMethod>("test2", strict = false)
            TestCase.assertNotNull("can't convert function test2", test2)
            // KTIJ-18716
            TestCase.assertTrue("Hidden level, hasAnnotation", test2.javaPsi.hasAnnotation("kotlin.Deprecated"))
            // KTIJ-18039
            TestCase.assertTrue("Hidden level, isDeprecated", test2.javaPsi.isDeprecated)
            // KTIJ-18720
            TestCase.assertTrue("Hidden level, public", test2.javaPsi.hasModifierProperty(PsiModifier.PUBLIC))
            // KTIJ-23807
            TestCase.assertNotNull("Hidden level, nullability", test2.javaPsi.annotations.singleOrNull { it.isNullnessAnnotation })

            val testClass = uFile.findElementByTextFromPsi<UClass>("Test", strict = false)
            TestCase.assertNotNull("can't convert class Test", testClass)
            testClass.methods.forEach { mtd ->
                if (mtd.sourcePsi is KtConstructor<*>) {
                    // KTIJ-20200
                    TestCase.assertTrue("$mtd should be marked as a constructor", mtd.isConstructor)
                }
            }
        }
    }

    fun checkTypesOfDeprecatedHidden(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                interface State<out T> {
                    val value: T
                }
                
                typealias NullableString = String?

                @Deprecated(level = DeprecationLevel.HIDDEN, message="no longer supported")
                fun before(
                    i : Int?,
                    s : String?,
                    ns : NullableString,
                    vararg vs : Any,
                ): State<String> {
                    return object : State<String> {
                        override val value: String = i?.toString() ?: s ?: "42"
                    }
                }
                
                fun after(
                    i : Int?,
                    s : String?,
                    ns : NullableString,
                    vararg vs : Any,
                ): State<String> {
                    return object : State<String> {
                        override val value: String = i?.toString() ?: s ?: "42"
                    }
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            val before = uFile.findElementByTextFromPsi<UMethod>("before", strict = false)
                .orFail("cant convert to UMethod: before")
            val after = uFile.findElementByTextFromPsi<UMethod>("after", strict = false)
                .orFail("cant convert to UMethod: after")

            compareDeprecatedHidden(before, after, Nullable::class.java.name)
        }
    }

    fun checkTypesOfDeprecatedHiddenSuspend(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                interface MyInterface

                interface GattClientScope {
                    @Deprecated(level = DeprecationLevel.HIDDEN, message="no longer supported")
                    suspend fun awaitBefore(block: () -> Unit)
                    suspend fun awaitAfter(block: () -> Unit)

                    @Deprecated(level = DeprecationLevel.HIDDEN, message="no longer supported")
                    suspend fun readCharacteristicBefore(p: MyInterface): Result<ByteArray>
                    suspend fun readCharacteristicAfter(p: MyInterface): Result<ByteArray>
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            val awaitBefore = uFile.findElementByTextFromPsi<UMethod>("awaitBefore", strict = false)
                .orFail("cant convert to UMethod: awaitBefore")
            val awaitAfter = uFile.findElementByTextFromPsi<UMethod>("awaitAfter", strict = false)
                .orFail("cant convert to UMethod: awaitAfter")

            compareDeprecatedHidden(awaitBefore, awaitAfter, NotNull::class.java.name)

            val readBefore = uFile.findElementByTextFromPsi<UMethod>("readCharacteristicBefore", strict = false)
                .orFail("cant convert to UMethod: readCharacteristicBefore")
            val readAfter = uFile.findElementByTextFromPsi<UMethod>("readCharacteristicAfter", strict = false)
                .orFail("cant convert to UMethod: readCharacteristicAfter")

            compareDeprecatedHidden(readBefore, readAfter, NotNull::class.java.name)
        }
    }

    fun checkTypesOfDeprecatedHiddenProperty_noAccessor(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Test {
                    @Deprecated(level = DeprecationLevel.HIDDEN, "no more property")
                    var pOld_noAccessor: String = "42"
                    var pNew_noAccessor: String = "42"
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val test = uFile.findElementByTextFromPsi<UClass>("Test", strict = false)
            compareDeprecatedHiddenProperty(test, NotNull::class.java.name)
        }
    }

    fun checkTypesOfDeprecatedHiddenProperty_getter(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Test {
                    @Deprecated(level = DeprecationLevel.HIDDEN, "no more property")
                    var pOld_getter: String? = null
                        get() = field ?: "null?"
                    var pNew_getter: String? = null
                        get() = field ?: "null?"
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val test = uFile.findElementByTextFromPsi<UClass>("Test", strict = false)
            compareDeprecatedHiddenProperty(test, Nullable::class.java.name)
        }
    }

    fun checkTypesOfDeprecatedHiddenProperty_setter(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Test {
                    @Deprecated(level = DeprecationLevel.HIDDEN, "no more property")
                    var pOld_setter: String? = null
                        set(value) {
                            if (field == null) {
                                field = value
                            }
                        }
                    var pNew_setter: String? = null
                        set(value) {
                            if (field == null) {
                                field = value
                            }
                        }
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val test = uFile.findElementByTextFromPsi<UClass>("Test", strict = false)
            compareDeprecatedHiddenProperty(test, Nullable::class.java.name)
        }
    }

    fun checkTypesOfDeprecatedHiddenProperty_accessors(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Test {
                    @Deprecated(level = DeprecationLevel.HIDDEN, "no more property")
                    var pOld_accessors: String? = null
                        get() = field ?: "null?"
                        set(value) {
                            if (field == null) {
                                field = value
                            }
                        }
                    var pNew_accessors: String? = null
                        get() = field ?: "null?"
                        set(value) {
                            if (field == null) {
                                field = value
                            }
                        }
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val test = uFile.findElementByTextFromPsi<UClass>("Test", strict = false)
            compareDeprecatedHiddenProperty(test, Nullable::class.java.name)
        }
    }

    fun checkTypeOfUnresolvedErrorInThrowExpression(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                import kotlin.random.Random
                class Test {
                    fun assertDoesNotExist() {
                        if (Random.nextBoolean()) {
                            throw UnresolvedError("failed")
                        }
                        if (Random.nextBoolean()) {
                            throw unresolvedVariable
                        }
                    }
                }
            """.trimIndent()
        )
        runReadAction {
            var count = 0
            myFixture.file.toUElement()!!.accept(
                object : AbstractUastVisitor() {
                    override fun visitThrowExpression(node: UThrowExpression): Boolean {
                        val unresolvedThrowType = node.thrownExpression.getExpressionType()
                        TestCase.assertNull(unresolvedThrowType)
                        count++
                        return super.visitThrowExpression(node)
                    }
                }
            )
            TestCase.assertEquals(2, count)
        }
    }

    private fun compareDeprecatedHiddenProperty(test: UClass, nullness: String) {
        val old_getter = test.methods.find { it.name.startsWith("getPOld") }
            .orFail("cant find old getter")
        val old_setter = test.methods.find { it.name.startsWith("setPOld") }
            .orFail("cant find old setter")

        val new_getter = test.methods.find { it.name.startsWith("getPNew") }
            .orFail("cant find new getter")
        val new_setter = test.methods.find { it.name.startsWith("setPNew") }
            .orFail("cant find new setter")

        compareDeprecatedHidden(old_getter, new_getter, nullness)
        compareDeprecatedHidden(old_setter, new_setter, nullness)
    }

    private fun compareDeprecatedHidden(before: UMethod, after: UMethod, nullness: String) {
        TestCase.assertEquals("return type", after.returnType, before.returnType)

        TestCase.assertEquals("param size", after.uastParameters.size, before.uastParameters.size)
        after.uastParameters.zip(before.uastParameters).forEach { (afterParam, beforeParam) ->
            val paramName = afterParam.name
            TestCase.assertEquals(paramName, beforeParam.name)
            TestCase.assertEquals(paramName, afterParam.isVarArgs, beforeParam.isVarArgs)
            TestCase.assertEquals(paramName, afterParam.type, beforeParam.type)
            TestCase.assertEquals(
                paramName,
                (afterParam.javaPsi as PsiModifierListOwner).hasAnnotation(nullness),
                (beforeParam.javaPsi as PsiModifierListOwner).hasAnnotation(nullness)
            )
        }
    }

    fun checkReifiedTypeNullability(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                import kotlin.reflect.KClass

                interface NavArgs
                class Fragment
                class Bundle
                class NavArgsLazy<Args : NavArgs>(
                    private val navArgsClass: KClass<Args>,
                    private val argumentProducer: () -> Bundle
                )
                
                inline fun <reified Args : NavArgs> Fragment.navArgs() = NavArgsLazy(Args::class) {
                    throw IllegalStateException("Fragment $this has null arguments")
                }
                
                inline fun <reified Args : NavArgs> Fragment.navArgsNullable(flag: Boolean) =
                    if (flag)
                        NavArgsLazy(Args::class) {
                            throw IllegalStateException("Fragment $this has null arguments")
                        }
                    else
                        null
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            uFile.accept(object : AbstractUastVisitor() {
                override fun visitMethod(node: UMethod): Boolean {
                    if (!node.name.startsWith("navArgs")) return super.visitMethod(node)

                    TestCase.assertEquals("NavArgsLazy<Args>", node.javaPsi.returnType?.canonicalText)

                    val annotations = node.javaPsi.annotations
                    TestCase.assertEquals(1, annotations.size)
                    val annotation = annotations.single()
                    if (node.name.endsWith("Nullable")) {
                        TestCase.assertTrue(annotation.isNullable)
                    } else {
                        TestCase.assertTrue(annotation.isNotNull)
                    }

                    return super.visitMethod(node)
                }
            })
        }
    }

    fun checkReifiedTypeNullability_generic(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                inline fun <reified T> inlineReified(t: T): T { return t }
                inline fun <reified T> T.inlineReifiedExtension(t: T): T { return this }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            uFile.accept(object : AbstractUastVisitor() {
                override fun visitMethod(node: UMethod): Boolean {
                    val annotations = node.javaPsi.annotations
                    TestCase.assertTrue(annotations.isEmpty())
                    return super.visitMethod(node)
                }

                override fun visitParameter(node: UParameter): Boolean {
                    val annotations = (node.javaPsi as? PsiParameter)?.annotations
                    TestCase.assertTrue(annotations?.isEmpty() == true)
                    return super.visitParameter(node)
                }
            })
        }
    }

    fun checkInheritedGenericTypeNullability(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class NonNullUpperBound<T : Any>(ctorParam: T) {
                    fun inheritedNullability(i: T): T = i
                    fun explicitNullable(e: T?): T? = e
                }

                class NullableUpperBound<T : Any?>(ctorParam: T) {
                    fun inheritedNullability(i: T): T = i
                    fun explicitNullable(e: T?): T? = e
                }

                class UnspecifiedUpperBound<T>(ctorParam: T) {
                    fun inheritedNullability(i: T): T = i
                    fun explicitNullable(e: T?): T? = e
                }

                fun <T : Any> topLevelNonNullUpperBoundInherited(t: T) = t
                fun <T : Any> T.extensionNonNullUpperBoundInherited(t: T) { }
                fun <T : Any> topLevelNonNullUpperBoundExplicitNullable(t: T?) = t

                fun <T : Any?> topLevelNullableUpperBoundInherited(t: T) = t
                fun <T : Any?> T.extensionNullableUpperBoundInherited(t: T) { }
                fun <T : Any?> topLevelNullableUpperBoundExplicitNullable(t: T?) = t

                fun <T> topLevelUnspecifiedUpperBoundInherited(t: T) = t
                fun <T> T.extensionUnspecifiedUpperBoundInherited(t: T) { }
                fun <T> topLevelUnspecifiedUpperBoundExplicitNullable(t: T?) = t
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val service = ApplicationManager.getApplication().getService(BaseKotlinUastResolveProviderService::class.java)

            uFile.accept(object : AbstractUastVisitor() {
                var currentMethod: UMethod? = null

                override fun visitMethod(node: UMethod): Boolean {
                    if (node.isConstructor) {
                        return super.visitMethod(node)
                    }
                    currentMethod = node
                    return super.visitMethod(node)
                }

                override fun afterVisitMethod(node: UMethod) {
                    currentMethod = null
                }

                override fun visitParameter(node: UParameter): Boolean {
                    if (currentMethod == null) {
                        return super.visitParameter(node)
                    }

                    val name = currentMethod!!.name
                    val annotations = node.uAnnotations
                    if (name.endsWith("Nullable")) {
                        // explicitNullable or ...ExplicitNullable
                        checkNullableAnnotation(annotations)
                    } else if (name == "inheritedNullability") {
                        val className = (currentMethod!!.uastParent as UClass).name!!
                        if (className.startsWith("NonNull")) {
                            // non-null upper bound (T: Any)
                            checkNonNullAnnotation(annotations)
                        } else {
                            TestCase.assertTrue(annotations.isEmpty())
                            TestCase.assertTrue(service.hasInheritedGenericType(node.sourcePsi!!))
                        }
                    } else {
                        // ...Inherited
                        if (name.contains("NonNull")) {
                            // non-null upper bound (T: Any)
                            checkNonNullAnnotation(annotations)
                        } else {
                            TestCase.assertTrue(annotations.isEmpty())
                            TestCase.assertTrue(service.hasInheritedGenericType(node.sourcePsi!!))
                        }
                    }

                    return super.visitParameter(node)
                }

                private fun checkNonNullAnnotation(annotations: List<UAnnotation>) {
                    TestCase.assertEquals(1, annotations.size)
                    val annotation = annotations.single()
                    TestCase.assertTrue(annotation.isNotNull)
                }

                private fun checkNullableAnnotation(annotations: List<UAnnotation>) {
                    TestCase.assertEquals(1, annotations.size)
                    val annotation = annotations.single()
                    TestCase.assertTrue(annotation.isNullable)
                }
            })
        }
    }

    fun checkInheritedGenericTypeNullability_propertyAndAccessor(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class CircularArray<E> {
                    val first: E
                        get() = TODO()

                    var last: E
                        get() = TODO()
                        set(value) = TODO()
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val service = ApplicationManager.getApplication().getService(BaseKotlinUastResolveProviderService::class.java)

            uFile.accept(object : AbstractUastVisitor() {
                override fun visitField(node: UField): Boolean {
                    TestCase.assertTrue(node.uAnnotations.isEmpty())
                    TestCase.assertTrue(service.hasInheritedGenericType(node.sourcePsi!!))
                    return super.visitField(node)
                }

                override fun visitMethod(node: UMethod): Boolean {
                    if (node.isConstructor) {
                        return super.visitMethod(node)
                    }
                    TestCase.assertTrue(node.uAnnotations.isEmpty())
                    TestCase.assertTrue(
                        node.returnType == PsiTypes.voidType() || service.hasInheritedGenericType(node.sourcePsi!!)
                    )
                    return super.visitMethod(node)
                }

                override fun visitParameter(node: UParameter): Boolean {
                    TestCase.assertTrue(node.uAnnotations.isEmpty())
                    TestCase.assertTrue(service.hasInheritedGenericType(node.sourcePsi!!))
                    return super.visitParameter(node)
                }
            })
        }
    }

    fun checkGenericTypeNullability_reified(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                inline fun <reified T> inlineReified(t: T): T { return t }
                inline fun <reified T> T.inlineReifiedExtension(t: T) { this }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val service = ApplicationManager.getApplication().getService(BaseKotlinUastResolveProviderService::class.java)

            uFile.accept(object : AbstractUastVisitor() {
                override fun visitMethod(node: UMethod): Boolean {
                    TestCase.assertTrue(node.uAnnotations.isEmpty())
                    TestCase.assertTrue(
                        node.returnType == PsiTypes.voidType() || service.hasInheritedGenericType(node.sourcePsi!!)
                    )
                    return super.visitMethod(node)
                }

                override fun visitParameter(node: UParameter): Boolean {
                    TestCase.assertTrue(node.uAnnotations.isEmpty())
                    TestCase.assertTrue(service.hasInheritedGenericType(node.sourcePsi!!))
                    return super.visitParameter(node)
                }
            })
        }
    }

    fun checkGenericParameterSubtype(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                interface MyContext

                abstract class MyContextImpl : MyContext

                fun <T : MyContext> genericFunction(context: T) {}

                fun test(myContext : MyContext) {
                  generic<caret>Function(myContext)
                } 
            """.trimIndent()
        )
        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            val resolved = uCallExpression.resolve()
            TestCase.assertNotNull(resolved)
            TestCase.assertEquals("genericFunction", resolved!!.name)
            val param = resolved.parameterList.parameters[0]
            TestCase.assertTrue(InheritanceUtil.isInheritor(param.type, "MyContext"))
        }
    }

    fun checkImplicitReceiverType(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """
            public class MyBundle {
              public void putString(String key, String value) { }
            }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                fun foo() {
                  MyBundle().apply {
                    <caret>putString("k", "v")
                  }
                }
            """.trimIndent()
        )

        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            TestCase.assertEquals("putString", uCallExpression.methodName)
            TestCase.assertEquals("MyBundle", uCallExpression.receiverType?.canonicalText)
        }
    }

    fun checkSubstitutedReceiverType(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                inline fun <T, R> T.use(block: (T) -> R): R {
                  return block(this)
                }
                
                fun foo() {
                  // T: String, R: Int
                  val len = "42".u<caret>se { it.length }
                }
            """.trimIndent()
        )

        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            TestCase.assertEquals("use", uCallExpression.methodName)
            TestCase.assertEquals("java.lang.String", uCallExpression.receiverType?.canonicalText)
        }
    }

    fun checkJavaStaticMethodReceiverType(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """
                public class Controller {
                }
            """.trimIndent()
        )
        myFixture.addClass(
            """
                public class MyService {
                    public static Controller getController() {
                        return new Controller();
                    }
                }
            """.trimIndent()
        )
        myFixture.configureByText(
            "test.kt", """
                fun test() {
                  val controller = MyService.get<caret>Controller()
                }
            """.trimIndent()
        )
        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            TestCase.assertEquals("getController", uCallExpression.methodName)
            TestCase.assertNull(uCallExpression.receiverType)
        }
    }

    fun checkUnderscoreOperatorForTypeArguments(myFixture: JavaCodeInsightTestFixture) {
        // example from https://kotlinlang.org/docs/generics.html#underscore-operator-for-type-arguments
        // modified to avoid using reflection (::class.java)
        myFixture.configureByText(
            "main.kt", """
                abstract class SomeClass<T> {
                    abstract fun execute() : T
                }

                class SomeImplementation : SomeClass<String>() {
                    override fun execute(): String = "Test"
                }

                class OtherImplementation : SomeClass<Int>() {
                    override fun execute(): Int = 42
                }

                object Runner {
                    inline fun <reified S: SomeClass<T>, T> run(instance: S) : T {
                        return instance.execute()
                    }
                }

                fun test() {
                    val i = SomeImplementation()
                    // T is inferred as String because SomeImplementation derives from SomeClass<String>
                    val s = Runner.run<_, _>(i)
                    assert(s == "Test")

                    val j = OtherImplementation()
                    // T is inferred as Int because OtherImplementation derives from SomeClass<Int>
                    val n = Runner.run<_, _>(j)
                    assert(n == 42)
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            uFile.accept(object : AbstractUastVisitor() {
                override fun visitCallExpression(node: UCallExpression): Boolean {
                    if (node.methodName != "run") return super.visitCallExpression(node)

                    TestCase.assertEquals(2, node.typeArgumentCount)
                    val firstTypeArg = node.typeArguments[0]
                    val secondTypeArg = node.typeArguments[1]

                    when (firstTypeArg.canonicalText) {
                        "SomeImplementation" -> {
                            TestCase.assertEquals("java.lang.String", secondTypeArg.canonicalText)
                        }
                        "OtherImplementation" -> {
                            TestCase.assertEquals("java.lang.Integer", secondTypeArg.canonicalText)
                        }
                        else -> TestCase.assertFalse("Unexpected $firstTypeArg", true)
                    }

                    return super.visitCallExpression(node)
                }
            })
        }
    }

    fun checkCallKindOfSamConstructor(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                val r = java.lang.Runnable { }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val uCallExpression = uFile.findElementByTextFromPsi<UCallExpression>("Runnable", strict = false)
                .orFail("cant convert to UCallExpression")
            TestCase.assertEquals("Runnable", uCallExpression.methodName)
            TestCase.assertEquals(UastCallKind.CONSTRUCTOR_CALL, uCallExpression.kind)
        }
    }

    // Regression test from KT-59564
    fun checkExpressionTypeOfForEach(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                // !LANGUAGE: +RangeUntilOperator
                @file:OptIn(ExperimentalStdlibApi::class)
                fun test(a: Int, b: Int) {
                  for (i in a..<b step 1) {
                       println(i)
                  }
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            uFile.accept(object : AbstractUastVisitor() {
                override fun visitForEachExpression(node: UForEachExpression): Boolean {
                    when (val exp = node.iteratedValue.skipParenthesizedExprDown()) {
                        is UBinaryExpression -> {
                            TestCase.assertEquals("kotlin.ranges.IntProgression", exp.getExpressionType()?.canonicalText)
                            TestCase.assertEquals("kotlin.ranges.IntRange", exp.leftOperand.getExpressionType()?.canonicalText)
                        }
                    }

                    return super.visitForEachExpression(node)
                }
            })
        }
    }

    // Regression test from KTIJ-23503
    fun checkExpressionTypeFromIncorrectObject(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Outer() {
                    object { // <no name provided>
                        class Inner() {}

                        fun getInner() = Inner()
                    }
                }

                fun main(args: Array<String>) {
                    val inner = Outer.getInner()
                }
            """.trimIndent()
        )

        runReadAction {
            val errorType = "<ErrorType>"
            val expectedPsiTypes = setOf("Outer.Inner", errorType)
            myFixture.file.accept(object : PsiRecursiveElementVisitor() {
                override fun visitElement(element: PsiElement) {
                    // Mimic what [IconLineMarkerProvider#collectSlowLineMarkers] does.
                    element.toUElementOfType<UCallExpression>()?.let {
                        val expressionType = it.getExpressionType()?.canonicalText ?: errorType
                        TestCase.assertTrue(
                            expressionType,
                            expressionType in expectedPsiTypes ||
                                    // FE1.0 outputs Outer.no_name_in_PSI_hashcode.Inner
                                    (expressionType.startsWith("Outer.") && expressionType.endsWith(".Inner"))
                        )
                    }

                    super.visitElement(element)
                }
            })
        }
    }

    fun checkExpressionTypeForCallToInternalOperator(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                object Dependency {
                    internal operator fun unaryPlus() = Any()
                    operator fun unaryMinus() = Any()
                    operator fun not() = Any()
                }
                
                class OtherDependency {
                    internal operator fun inc() = this
                    operator fun dec() = this
                }
                
                fun test {
                    +Dependency
                    Dependency.unaryPlus()
                    -Dependency
                    Dependency.unaryMinus()
                    !Dependency
                    Dependency.not()
                    
                    var x = OtherDependency()
                    x++
                    x.inc()
                    x--
                    x.dec()
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            val binaryOperators = setOf("inc", "dec")

            uFile.accept(object : AbstractUastVisitor() {
                override fun visitCallExpression(node: UCallExpression): Boolean {
                    if (node.isConstructorCall()) return super.visitCallExpression(node)

                    if (node.methodName in binaryOperators) {
                        TestCase.assertEquals("OtherDependency", node.getExpressionType()?.canonicalText)
                    } else {
                        TestCase.assertEquals("java.lang.Object", node.getExpressionType()?.canonicalText)
                    }

                    return super.visitCallExpression(node)
                }

                override fun visitPrefixExpression(node: UPrefixExpression): Boolean {
                    TestCase.assertEquals("java.lang.Object", node.getExpressionType()?.canonicalText)

                    return super.visitPrefixExpression(node)
                }

                override fun visitPostfixExpression(node: UPostfixExpression): Boolean {
                    TestCase.assertEquals("OtherDependency", node.getExpressionType()?.canonicalText)

                    return super.visitPostfixExpression(node)
                }
            })
        }
    }

    fun checkExpressionTypeForConstructorDelegationCall(myFixture: JavaCodeInsightTestFixture) {
        // Regression test from KTIJ-31633
        myFixture.configureByText(
            "main.kt", """
                class Constructors {
                  class ThisCall {
                    constructor() // (1)
                    constructor(i: Int) : this() // (2)
                  }
                  open class SuperCallToImplicit {
                    class C : SuperCallToImplicit {
                      constructor() : super() // (3)
                    }
                  }
                  open class SuperCallToExplicit {
                    constructor() // (4)
                    class C : SuperCallToExplicit {
                      constructor() : super() // (5)
                    }
                  }
                }
            """.trimIndent()
        )
        runReadAction {
            var count = 0
            myFixture.file.toUElement()!!.accept(
                object : AbstractUastVisitor() {
                    override fun visitCallExpression(node: UCallExpression): Boolean {
                        val t = node.getExpressionType()
                        TestCase.assertNull(node.sourcePsi?.text ?: "<no source PSI>", t)
                        count++
                        return super.visitCallExpression(node)
                    }
                }
            )
            TestCase.assertEquals(5, count)
        }
    }

    fun checkFlexibleFunctionalInterfaceType(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """
                package test.pkg;
                public interface ThrowingRunnable {
                    void run() throws Throwable;
                }
            """.trimIndent()
        )
        myFixture.addClass(
            """
                package test.pkg;
                public class Assert {
                    public static <T extends Throwable> T assertThrows(Class<T> expectedThrowable, ThrowingRunnable runnable) {}
                }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                import test.pkg.Assert

                fun dummy() = Any()
                
                fun test() {
                    Assert.assertThrows(Throwable::class.java) { dummy() }
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val uLambdaExpression = uFile.findElementByTextFromPsi<ULambdaExpression>("{ dummy() }")
                .orFail("cant convert to ULambdaExpression")
            TestCase.assertEquals("test.pkg.ThrowingRunnable", uLambdaExpression.functionalInterfaceType?.canonicalText)
        }
    }

    fun checkInvokedLambdaBody(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Lambda {
                  fun unusedLambda(s: String, o: Any) {
                    {
                      s === o
                      o.toString()
                      s.length
                    }
                  }

                  fun invokedLambda(s: String, o: Any) {
                    {
                      s === o
                      o.toString()
                      s.length
                    }()
                  }
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            var unusedLambda: ULambdaExpression? = null
            var invokedLambda: ULambdaExpression? = null
            uFile.accept(object : AbstractUastVisitor() {
                private var containingUMethod: UMethod? = null

                override fun visitMethod(node: UMethod): Boolean {
                    containingUMethod = node
                    return super.visitMethod(node)
                }

                override fun afterVisitMethod(node: UMethod) {
                    containingUMethod = null
                    super.afterVisitMethod(node)
                }

                override fun visitLambdaExpression(node: ULambdaExpression): Boolean {
                    if (containingUMethod?.name == "unusedLambda") {
                        unusedLambda = node
                    }

                    return super.visitLambdaExpression(node)
                }

                override fun visitCallExpression(node: UCallExpression): Boolean {
                    if (node.methodName != OperatorNameConventions.INVOKE.identifier) return super.visitCallExpression(node)

                    val receiver = node.receiver
                    TestCase.assertNotNull(receiver)
                    TestCase.assertTrue(receiver is ULambdaExpression)
                    invokedLambda = receiver as ULambdaExpression

                    return super.visitCallExpression(node)
                }
            })
            TestCase.assertNotNull(unusedLambda)
            TestCase.assertNotNull(invokedLambda)
            TestCase.assertEquals(unusedLambda!!.asRecursiveLogString(), invokedLambda!!.asRecursiveLogString())
        }
    }

    fun checkInvokedLambdaViaFunctionCall(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                fun f(): () -> Unit = { }
                fun test(p: () -> Unit) {
                  f()()
                  p()
                }
            """.trimIndent()
        )
        runReadAction {
            val f = myFixture.file.findUElementByTextFromPsi<UCallExpression>("f()()")
                .orFail("cant convert to UCallExpression")
            var txt = f.sourcePsi?.text
            var rcv = f.receiver
            TestCase.assertNotNull(txt, rcv)
            TestCase.assertTrue(txt, rcv is UCallExpression)
            TestCase.assertEquals(txt, "f()", rcv?.sourcePsi?.text)
            TestCase.assertEquals(
               txt,
               "kotlin.jvm.functions.Function0<? extends kotlin.Unit>",
               rcv?.getExpressionType()?.canonicalText
            )
            val p = myFixture.file.findUElementByTextFromPsi<UCallExpression>("p()")
                .orFail("cant convert to UCallExpression")
            txt = p.sourcePsi?.text
            rcv = p.receiver
            TestCase.assertNotNull(txt, rcv)
            TestCase.assertTrue(txt, rcv is UReferenceExpression)
            TestCase.assertEquals(txt, "p", rcv?.sourcePsi?.text)
            TestCase.assertEquals(
                txt,
                "kotlin.jvm.functions.Function0<kotlin.Unit>",
                (rcv?.tryResolve() as? PsiVariable)?.type?.canonicalText
            )
        }
    }

    fun checkImplicitReceiver(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                interface BiggerIntent {
                  fun overall()
                }

                interface MyIntent {
                  fun foo()
                }
                
                class Test {
                  fun MyIntent.bar() {}
                  
                  fun baz() {}

                  fun test(bigger: BiggerIntent, intent: MyIntent) {
                    bigger.apply { // <this>: BiggerIntent
                      overall() // BiggerIntent#overall
                      intent.apply { // <this>: MyIntent
                        overall() // BiggerIntent#overall
                        foo() // MyIntent#foo
                        bar() // MyIntent#bar
                        baz() // Test#baz
                      }
                    }
                    baz() // Test#baz
                  }
                }
            """.trimIndent()
        )
        runReadAction {
            val names = listOf("overall", "foo", "bar", "baz")
            val uFile = myFixture.file.toUElement()!!
            var count = 0
            uFile.accept(object : AbstractUastVisitor() {
                override fun visitCallExpression(node: UCallExpression): Boolean {
                    if (node.methodName !in names)
                        return super.visitCallExpression(node)

                    val rcvType = node.receiverType
                    TestCase.assertEquals(
                        node.sourcePsi?.text,
                        when (node.methodName) {
                            "overall" -> "BiggerIntent"
                            "baz" -> "Test"
                            else -> "MyIntent"
                        },
                        rcvType?.canonicalText
                    )

                    val rcv = node.receiver
                    TestCase.assertNotNull(node.sourcePsi?.text, rcv)

                    TestCase.assertEquals(
                        node.sourcePsi?.text,
                        rcvType?.canonicalText,
                        rcv?.getExpressionType()?.canonicalText
                    )

                    val resolvedRcv = (rcv as? UResolvable)?.resolve()
                    TestCase.assertNotNull(node.sourcePsi?.text, resolvedRcv)
                    TestCase.assertTrue(
                        node.sourcePsi?.text,
                        if (node.methodName == "baz") {
                            resolvedRcv is PsiClass
                        } else {
                            resolvedRcv is PsiParameter
                        }
                    )

                    count++
                    return super.visitCallExpression(node)
                }
            })
            TestCase.assertEquals(6, count)
        }
    }

    fun checkImplicitReceiver_extensionFunction(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                interface MyIntent {
                  fun foo()
                }

                fun MyIntent.abc() {
                  foo() // MyIntent#foo
                }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            var count = 0
            uFile.accept(object : AbstractUastVisitor() {
                override fun visitCallExpression(node: UCallExpression): Boolean {
                    if (node.methodName != "foo") {
                        return super.visitCallExpression(node)
                    }
                    val rcv = node.receiver
                    TestCase.assertNotNull(node.sourcePsi?.text, rcv)
                    val resolvedRcv = (rcv as? UResolvable)?.resolve()
                    TestCase.assertNotNull(node.sourcePsi?.text, resolvedRcv)
                    TestCase.assertTrue(node.sourcePsi?.text, resolvedRcv is PsiParameter)

                    count++
                    return super.visitCallExpression(node)
                }
            })
            TestCase.assertEquals(1, count)
        }
    }

    fun checkImplicitReceiver_insideInterface(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                interface MyIntent {
                  fun foo()
                  
                  fun bar(intent: MyIntent) {
                    intent.apply { // <this>: MyIntent
                      foo() // MyIntent#foo
                    }
                  }
                }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            var count = 0
            uFile.accept(object : AbstractUastVisitor() {
                override fun visitCallExpression(node: UCallExpression): Boolean {
                    if (node.methodName != "foo") {
                        return super.visitCallExpression(node)
                    }
                    val rcv = node.receiver
                    TestCase.assertNotNull(node.sourcePsi?.text, rcv)
                    val resolvedRcv = (rcv as? UResolvable)?.resolve()
                    TestCase.assertNotNull(node.sourcePsi?.text, resolvedRcv)
                    TestCase.assertTrue(node.sourcePsi?.text, resolvedRcv is PsiParameter)

                    count++
                    return super.visitCallExpression(node)
                }
            })
            TestCase.assertEquals(1, count)
        }
    }

    fun checkImplicitReceiver_interfaceHierarchy(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                interface A {
                  fun aaa()
                }

                interface B : A {
                  fun bbb()
                }

                fun foo(b: B) {
                  b.apply { // <this>: B
                    aaa() // B#aaa
                  }
                }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            var count = 0
            uFile.accept(object : AbstractUastVisitor() {
                override fun visitCallExpression(node: UCallExpression): Boolean {
                    if (node.methodName != "aaa") {
                        return super.visitCallExpression(node)
                    }
                    val rcv = node.receiver
                    TestCase.assertNotNull(node.sourcePsi?.text, rcv)
                    val resolvedRcv = (rcv as? UResolvable)?.resolve()
                    TestCase.assertNotNull(node.sourcePsi?.text, resolvedRcv)
                    TestCase.assertTrue(node.sourcePsi?.text, resolvedRcv is PsiParameter)

                    count++
                    return super.visitCallExpression(node)
                }
            })
            TestCase.assertEquals(1, count)
        }
    }

    fun checkImplicitReceiver_interfaceHierarchy_smartcast(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                interface A {
                  fun aaa()
                }

                interface B : A {
                  fun bbb()
                }

                fun foo(a: A, b: B) {
                  b.apply { // <this>: B
                    a.apply { // <this>: A
                      if (this is B) { // still <this>: A
                        bbb() // <this>.A#bbb
                      }
                    }
                  }
                }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            var count = 0
            uFile.accept(object : AbstractUastVisitor() {
                val lambdas: MutableList<ULambdaExpression> = mutableListOf()

                override fun visitLambdaExpression(node: ULambdaExpression): Boolean {
                    lambdas.add(node)
                    return super.visitLambdaExpression(node)
                }

                override fun afterVisitLambdaExpression(node: ULambdaExpression) {
                    lambdas.remove(node)
                    super.afterVisitLambdaExpression(node)
                }

                override fun visitCallExpression(node: UCallExpression): Boolean {
                    if (node.methodName != "bbb") {
                        return super.visitCallExpression(node)
                    }
                    val rcv = node.receiver
                    TestCase.assertNotNull(node.sourcePsi?.text, rcv)
                    val resolvedRcv = (rcv as? UResolvable)?.resolve()
                    TestCase.assertNotNull(node.sourcePsi?.text, resolvedRcv)
                    TestCase.assertTrue(node.sourcePsi?.text, resolvedRcv is PsiParameter)
                    // Not outer, inner; hence pick the last one in the stack.
                    val lambda = lambdas.lastOrNull()
                    TestCase.assertNotNull(lambda)
                    // TODO: KTIJ-32596
                    // TestCase.assertEquals(node.sourcePsi?.text, lambda!!.parameters.firstOrNull()?.javaPsi, resolvedRcv)

                    count++
                    return super.visitCallExpression(node)
                }
            })
            TestCase.assertEquals(1, count)
        }
    }

    fun checkLambdaImplicitParameters(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                inline fun <T> fun0Consumer(f: () -> T): T {
                  return f()
                }
                
                inline fun <P, R> fun1Consumer(arg: P, f: (P) -> R): R {
                    return f(arg)
                }
                
                inline fun <P, R> fun1ExtConsumer(arg: P, f: P.() -> R): R {
                    return arg.f()
                }
                
                inline fun <P1, P2, R> fun2Consumer(arg1: P1, arg2: P2, f: (P1, P2) -> R): R {
                    return f(arg1, arg2)
                }
                
                inline fun <P1, P2, R> fun2ExtConsumer(arg1: P1, arg2: P2, f: P1.(P2) -> R): R {
                    return arg1.f(arg2)
                }
                
                fun test() {
                    fun0Consumer {
                        println("Function0")
                    }
                    fun1Consumer(42) {
                        println(it)
                    }
                    fun1ExtConsumer(42) {
                        println(this)
                    }
                    fun2Consumer(42, "42") { p1, p2 ->
                        println(p1.toString() == p2)
                    }
                    fun2ExtConsumer(42, "42") { 
                        println(this.toString() == it)
                    }
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            uFile.accept(object : AbstractUastVisitor() {
                override fun visitLambdaExpression(node: ULambdaExpression): Boolean {
                    val parameters = node.parameters
                    val methodName = (node.uastParent as? UCallExpression)?.methodName
                    TestCase.assertNotNull(methodName)

                    when (methodName!!) {
                        "fun0Consumer" -> {
                            TestCase.assertTrue(parameters.isEmpty())
                        }
                        "fun1Consumer" -> {
                            TestCase.assertEquals(1, parameters.size)
                            val it = parameters.single()
                            TestCase.assertEquals("it", it.name)
                            TestCase.assertEquals("int", it.type.canonicalText)
                        }
                        "fun1ExtConsumer" -> {
                            TestCase.assertEquals(1, parameters.size)
                            val it = parameters.single()
                            TestCase.assertEquals("<this>", it.name)
                            TestCase.assertEquals("int", it.type.canonicalText)
                        }
                        "fun2Consumer" -> {
                            TestCase.assertEquals(2, parameters.size)
                            val p1 = parameters[0]
                            TestCase.assertEquals("p1", p1.name)
                            TestCase.assertEquals("int", p1.type.canonicalText)
                            val p2 = parameters[1]
                            TestCase.assertEquals("p2", p2.name)
                            TestCase.assertEquals("java.lang.String", p2.type.canonicalText)
                        }
                        "fun2ExtConsumer" -> {
                            TestCase.assertEquals(2, parameters.size)
                            val p1 = parameters[0]
                            TestCase.assertEquals("<this>", p1.name)
                            TestCase.assertEquals("int", p1.type.canonicalText)
                            val p2 = parameters[1]
                            TestCase.assertEquals("it", p2.name)
                            TestCase.assertEquals("java.lang.String", p2.type.canonicalText)
                        }
                        else -> TestCase.assertFalse("Unexpected $methodName", true)
                    }

                    return super.visitLambdaExpression(node)
                }
            })
        }
    }

    fun checkLambdaBodyAsParentOfDestructuringDeclaration(myFixture: JavaCodeInsightTestFixture) {
        // KTIJ-24108
        myFixture.configureByText(
            "main.kt", """
                fun fi(data: List<String>) =
                    data.filter {
                        va<caret>l (a, b)
                    }
            """.trimIndent()
        )

        runReadAction {
            val destructuringDeclaration =
                myFixture.file.findElementAt(myFixture.caretOffset)
                    ?.getParentOfType<KtDestructuringDeclaration>(strict = true)
                    .orFail("Cannot find KtDestructuringDeclaration")

            val uDestructuringDeclaration =
                destructuringDeclaration.toUElement().orFail("Cannot convert to KotlinUDestructuringDeclarationExpression")

            TestCase.assertNotNull(uDestructuringDeclaration.uastParent)
        }
    }

    fun checkUnclosedLazyValueBody(myFixture: JavaCodeInsightTestFixture) {
        // KTIJ-24092
        myFixture.configureByText(
            "main.kt", """
                val lazyValue: String by lazy {
                    println("Initializing lazy value")
                //}
                fun m<caret>ain() {
                }
            """.trimIndent()
        )

        runReadAction {
            val functionDeclaration =
                myFixture.file.findElementAt(myFixture.caretOffset)
                    ?.getParentOfType<KtNamedFunction>(strict = false)
                    .orFail("Cannot find KtNamedFunction")

            val uFunctionDeclaration = functionDeclaration.toUElement().orFail("Cannot convert to UElement")

            TestCase.assertNotNull(uFunctionDeclaration.uastParent)
        }
    }

    fun checkIdentifierOfNullableExtensionReceiver(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                enum class SortOrder {
                  ASCENDING, DESCENDING, UNSORTED
                }

                fun <C> Comparator<C>?.withOrder(sortOrder: SortOrder): Comparator<C>? =
                  this?.let {
                    when (sortOrder) {
                      SortOrder.ASCENDING -> it
                      SortOrder.DESCENDING -> it.reversed()
                      SortOrder.UNSORTED -> null
                    }
                  }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val withOrder = uFile.findElementByTextFromPsi<UMethod>("withOrder", strict = false)
                .orFail("can't convert extension function: withOrder")
            val extensionReceiver = withOrder.uastParameters.first()
            val identifier = extensionReceiver.uastAnchor as? UIdentifier
            TestCase.assertNotNull(identifier)
        }
    }

    fun checkReceiverTypeOfExtensionFunction(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Foo
                class Bar {
                  fun Foo.ext() {}
                  
                  fun test(f: Foo) {
                    f.ex<caret>t()
                  }
                }
            """.trimIndent()
        )
        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            TestCase.assertEquals("Foo", uCallExpression.receiverType?.canonicalText)
        }
    }

    fun checkReceiverTypeOfExtensionFunction_superType(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                open class Foo

                fun Foo.ext() {}

                class Bar : Foo() {
                  fun test(b: Bar) {
                    b.ex<caret>t()
                  }
                }
            """.trimIndent()
        )
        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            TestCase.assertEquals("Bar", uCallExpression.receiverType?.canonicalText)
        }
    }

    fun checkSourcePsiOfLazyPropertyAccessor(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Test {
                    var prop = "zzz"
                        internal get
                        private set
                    var lazyProp by lazy { setOf("zzz") }
                        private get
                        internal set
                }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            uFile.accept(
                object : AbstractUastVisitor() {
                    override fun visitMethod(node: UMethod): Boolean {
                        if (node.isConstructor) {
                            return super.visitMethod(node)
                        }
                        TestCase.assertTrue(node.sourcePsi?.text, node.sourcePsi is KtPropertyAccessor)
                        return super.visitMethod(node)
                    }
                }
            )
        }
    }

    fun checkTextRangeOfLocalVariable(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                fun foo(p: Any) {
                  val bar = { arg ->
                    arg == p
                  }
                  boo(p = b<caret>ar)
                }
                
                fun boo(p: (Any) -> Boolean): Boolean {
                  return p.invoke(42)
                }
            """.trimIndent()
        )
        runReadAction {
            val nameReferenceExpression = myFixture.file.findElementAt(myFixture.caretOffset)
                ?.getParentOfType<KtNameReferenceExpression>(strict = true)
                .orFail("Cannot find KtNameReferenceExpression")

            val uNameReferenceExpression = nameReferenceExpression.toUElementOfType<USimpleNameReferenceExpression>()
                .orFail("Cannot convert to KotlinUSimpleReferenceExpression")

            val localPsiVariable = uNameReferenceExpression.resolve()
                .orFail("Cannot find the local variable")

            // val bar = ...
            TestCase.assertNotNull(localPsiVariable.textRange)
            // boo(p = bar)
            TestCase.assertNotNull(uNameReferenceExpression.textRange)

            TestCase.assertNotSame(localPsiVariable.textRange, uNameReferenceExpression.textRange)
        }
    }

    fun checkNameReferenceVisitInConstructorCall(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Foo
                fun test() {
                  val foo = Foo()
                }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            var count = 0
            uFile.accept(
                object : AbstractUastVisitor() {
                    var inConstructorCall: Boolean = false

                    override fun visitCallExpression(node: UCallExpression): Boolean {
                        if (node.isConstructorCall()) {
                            inConstructorCall = true
                        }
                        return super.visitCallExpression(node)
                    }

                    override fun afterVisitCallExpression(node: UCallExpression) {
                        inConstructorCall = false
                        super.afterVisitCallExpression(node)
                    }

                    override fun visitSimpleNameReferenceExpression(node: USimpleNameReferenceExpression): Boolean {
                        if (inConstructorCall) {
                            count++
                            TestCase.assertEquals("Foo", node.resolvedName)
                        }
                        return super.visitSimpleNameReferenceExpression(node)
                    }
                }
            )
            TestCase.assertEquals(1, count)
        }
    }

    fun checkNoArgConstructorSourcePsi(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                open class SingleConstructor(val x: Int)

                class MultipleConstructorsOnlyPrimaryVisible(val x: Int) {
                  private constructor(x: Int, y: Int) : this(x + y)

                  internal constructor(x: Int, y: Int, z: Int) : this(x + y + z)
                }

                class MultipleConstructorsOnlySecondaryVisible private constructor(val x: Int) {
                  constructor(x: Int, y: Int) : this(x + y)

                  internal constructor(x: Int, y: Int, z: Int) : this(x + y + z)
                }

                // multiple constructors
                open class MultipleVisibleConstructors(val x: Int) {
                  constructor(x: Int, y: Int) : this(x + y)
                }

                // multiple constructors
                class MultipleVisibleConstructorsBothSecondary private constructor(val x: Int) {
                  constructor(x: Int, y: Int) : this(x + y)

                  constructor(x: Int, y: Int, z: Int) : this(x + y + z)
                }

                // multiple constructors
                class MultipleVisibleConstructorsNotFromSuperclass(x: Int) : SingleConstructor(x) {
                  constructor(x: Int, y: Int) : this(x + y)
                }

                // multiple constructors
                class MultipleVisibleConstructorsFromSuperclass(x: Int) : MultipleVisibleConstructors(x) {
                  constructor(x: Int, y: Int) : this(x + y)
                }

                // If _all_ of a constructor's arguments have a default value,
                // Kotlin will generate a default no-arg constructor as well, but! with the same PSI
                class ConstructorWithAllDefaultArgs(val x: Int = 0)

                class ConstructorWithAllDefaultArgsAndJvmOverloads
                @JvmOverloads
                constructor(val x: Int = 0)

                class ConstructorWithSomeDefaultArgs(val x: Int, val y: Int = 0)

                class ConstructorWithSomeDefaultArgsAndJvmOverloads
                @JvmOverloads
                constructor(val x: Int, val y: Int = 0)

                // multiple constructors
                class ConstructorWithAllDefaultArgsAndSecondaryConstructor(val x: Int = 0) {
                  constructor(x: Int, y: Int) : this(x + y)
                }

                // multiple constructors
                class ConstructorWithSomeDefaultArgsAndSecondaryConstructor(val x: Int, val y: Int = 0) {
                  constructor(x: Int, y: Int, z: Int) : this(x + y, z)
                }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElementOfType<UFile>()!!
            val expectedMultipleConstructors = listOf(
                "MultipleVisibleConstructors",
                "MultipleVisibleConstructorsBothSecondary",
                "MultipleVisibleConstructorsNotFromSuperclass",
                "MultipleVisibleConstructorsFromSuperclass",
                "ConstructorWithAllDefaultArgsAndSecondaryConstructor",
                "ConstructorWithSomeDefaultArgsAndSecondaryConstructor",
            )
            uFile.accept(
                object : AbstractUastVisitor() {
                    override fun visitClass(node: UClass): Boolean {
                        val count = node.getNonPrivateConstructorCount()
                        if (node.name in expectedMultipleConstructors) {
                            TestCase.assertTrue("${node.name}: $count", count > 1)
                        } else {
                            TestCase.assertEquals("${node.name}: $count", 1, count)
                        }
                        return super.visitClass(node)
                    }

                    private fun UClass.getNonPrivateConstructorCount(): Int {
                        val declaredSourceConstructors =
                            this.methods
                                .filter { it.isConstructor && it.sourcePsi != null }
                                .distinctBy { System.identityHashCode(it.sourcePsi) }
                        return declaredSourceConstructors.count {
                            it.visibility != UastVisibility.PRIVATE && !hasInternalModifier(it)
                        }
                    }

                    private fun hasInternalModifier(owner: PsiModifierListOwner): Boolean {
                        val sourcePsi = if (owner is UElement) owner.sourcePsi else owner.unwrapped
                        return sourcePsi is KtModifierListOwner && sourcePsi.hasModifier(KtTokens.INTERNAL_KEYWORD)
                    }
                }
            )
        }
    }

    fun checkDataClassCopy(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "Foo.kt", """
                data class Foo(
                  val p1: Int,
                  val p2: Float,
                )
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElementOfType<UFile>()!!
            val foo = uFile.classes.single()
            val copy = foo.methods.find { it.name == "copy" }
            TestCase.assertNotNull(copy)
            TestCase.assertFalse(copy!!.isConstructor)
            TestCase.assertTrue(copy !is KotlinConstructorUMethod)
            TestCase.assertEquals(1, foo.methods.count { it.isConstructor })
        }
    }

    fun checkNullLiteral(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                fun test() {
                  val foo : Any? = null
                }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElementOfType<UFile>()!!
            var count = 0
            uFile.accept(
                object : AbstractUastVisitor() {
                    override fun visitLiteralExpression(node: ULiteralExpression): Boolean {
                        TestCase.assertTrue(node.isNull)
                        TestCase.assertEquals("null", node.getExpressionType()?.canonicalText)
                        count++
                        return super.visitLiteralExpression(node)
                    }
                }
            )
            TestCase.assertEquals(1, count)
        }
    }

    fun checkStringConcatInAnnotationValue(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """
                 import java.lang.annotation.ElementType;
                 import java.lang.annotation.Retention;
                 import java.lang.annotation.RetentionPolicy;
                 import java.lang.annotation.Target;

                 @Retention(RetentionPolicy.CLASS)
                 @Target({ElementType.METHOD})
                 public @interface MyAnnotation {
                     String[] password() default {};
                 }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                @MyAnnotation(
                  password = [
                    "nananananana, " +
                      "batman"
                  ]
                )
                fun t<caret>est() {}
            """.trimIndent()
        )
        runReadAction {
            val uMethod = myFixture.file.findElementAt(myFixture.caretOffset).toUElement()?.getParentOfType<UMethod>()
                .orFail("cant convert to UMethod")
            TestCase.assertNotNull(uMethod)
            val anno = uMethod.annotations.single()
            val attributeValue = anno.findAttributeValue("password")
            TestCase.assertNotNull(attributeValue)
            val initializer = (attributeValue as PsiArrayInitializerMemberValue).initializers.single()
            val uExpression = initializer.toUElementOfType<UExpression>()
            val uEval = uExpression?.evaluate()
            TestCase.assertEquals("nananananana, batman", uEval)
        }
    }

    fun checkLocalPropertyInitializerEvaluation_String(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Test {
                  val foo = "foo"
                  
                  fun test(): String {
                    val bar = "bar"
                    return foo + bar
                  }
                  
                  fun poly(): String {
                    val na = "na"
                    val b = "batman"
                    return na + na + na + na + na + na + na + na + ", " + b
                  }
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElementOfType<UFile>()!!
            val names = listOf("foo", "bar", "na", "batman")
            uFile.accept(
                object : AbstractUastVisitor() {
                    override fun visitSimpleNameReferenceExpression(node: USimpleNameReferenceExpression): Boolean {
                        val eval = node.evaluate()
                        TestCase.assertTrue(eval?.toString() ?: "<null>", eval in names)
                        return super.visitSimpleNameReferenceExpression(node)
                    }

                    override fun visitReturnExpression(node: UReturnExpression): Boolean {
                        val eval = node.returnExpression?.evaluate()
                        if ((node.jumpTarget as? UMethod)?.name == "poly") {
                            TestCase.assertEquals(eval?.toString() ?: "<null>", "nananananananana, batman", eval)
                        } else {
                            TestCase.assertEquals(eval?.toString() ?: "<null>", "foobar", eval)
                        }
                        return super.visitReturnExpression(node)
                    }
                }
            )
        }
    }

    fun checkLocalPropertyInitializerEvaluation_Numeric(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Test {
                  val foo = 1

                  fun test() {
                    val bar = 41
                    foo + bar
                    val baz = 42
                    foo * baz * foo
                    baz / foo / foo
                    val qaz = 43
                    qaz - foo
                  }
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElementOfType<UFile>()!!
            uFile.accept(
                object : AbstractUastVisitor() {
                    override fun visitBinaryExpression(node: UBinaryExpression): Boolean {
                        val eval = node.evaluate()
                        TestCase.assertEquals(node.sourcePsi?.text, 42, eval)
                        return super.visitBinaryExpression(node)
                    }
                }
            )
        }
    }

    fun checkEnumAsAnnotationAttributeValueEvaluation(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;

                @Retention(RetentionPolicy.CLASS)
                public @interface JavaAnnotation {

                  int intValue() default 0;

                  AnnotationEnum enumValue() default AnnotationEnum.DEFAULT;

                  enum AnnotationEnum {
                    DEFAULT,
                    EXPECTED_VALUE,
                  }
                }
            """.trimIndent()
        )
        myFixture.configureByText(
            "test.kt",
            """
                @Retention(AnnotationRetention.BINARY)
                annotation class KotlinAnnotation(
                  val intValue: Int = 0,
                  val enumValue: AnnotationEnum = AnnotationEnum.DEFAULT
                ) {
                  enum class AnnotationEnum {
                    DEFAULT,
                    EXPECTED_VALUE
                  }
                }
                
                @JavaAnnotation(enumValue = JavaAnnotation.AnnotationEnum.EXPECTED_VALUE)
                interface LiteralEnumValueFromJavaDependency

                @KotlinAnnotation(enumValue = KotlinAnnotation.AnnotationEnum.EXPECTED_VALUE)
                interface LiteralEnumValueFromKotlinDependency
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElementOfType<UFile>()!!
            uFile.accept(
                object : AbstractUastVisitor() {
                    override fun visitClass(node: UClass): Boolean {
                        if (node.name?.startsWith("LiteralEnumValueFrom") != true)
                            return super.visitClass(node)

                        val anno = node.findAnnotation("JavaAnnotation") ?: node.findAnnotation("KotlinAnnotation")
                        TestCase.assertNotNull(anno)
                        val enumValue = anno!!.findAttributeValue("enumValue")
                        TestCase.assertNotNull(enumValue)
                        val eval = enumValue!!.evaluate()
                        TestCase.assertNotNull(eval)
                        if (eval is Pair<*, *>) {
                            // K1
                            TestCase.assertEquals("EXPECTED_VALUE", eval.second.toString())
                        } else {
                            // K2
                            TestCase.assertEquals("EXPECTED_VALUE", (eval as PsiEnumConstant).name)
                        }

                        return super.visitClass(node)
                    }
                }
            )
        }
    }

    fun checkJavaConstantEvaluation(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """
                package test.pkg;
                
                public class Context {
                  public static final String CLIPBOARD = "clipboard";
                }
            """.trimIndent()
        )
        myFixture.configureByText(
            "test.kt",
            """
                import test.pkg.Context
                import test.pkg.Context.CLIPBOARD
                
                fun foo(p: String) {}

                fun test() {
                  foo(Context.CLIPBOARD)
                  foo(CLIPBOARD)
                }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElementOfType<UFile>()!!
            uFile.accept(
                object : AbstractUastVisitor() {
                    override fun visitCallExpression(node: UCallExpression): Boolean {
                        val arg = node.valueArguments.getOrNull(0) ?: return super.visitCallExpression(node)
                        val r = (arg as? USimpleNameReferenceExpression)?.resolve()
                            ?: (arg as? UQualifiedReferenceExpression)?.resolve()
                        TestCase.assertTrue(node.sourcePsi?.text, r is PsiField)
                        val e = arg.evaluate()
                        TestCase.assertEquals(node.sourcePsi?.text, "clipboard", e)
                        return super.visitCallExpression(node)
                    }
                }
            )
        }
    }

    fun checkAnnotationOnMemberWithValueClassInSignature(myFixture: JavaCodeInsightTestFixture) {
        // https://youtrack.jetbrains.com/issue/KTIJ-33916
        myFixture.configureByText(
            "test.kt",
            """
                annotation class MySuppress(
                  val message: String
                )
                
                class Test {
                    @MySuppress("Somehow")
                    fun test(x: Result<Any>): String {
                      return x.getOrNull()?.toString()
                    }
                }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElementOfType<UFile>()!!
            uFile.accept(
                object : AbstractUastVisitor() {
                    override fun visitMethod(node: UMethod): Boolean {
                        if (node.name != "test")
                            return super.visitMethod(node)

                        val uAnno = node.uAnnotations.find { it.qualifiedName == "MySuppress" }
                        TestCase.assertNotNull(uAnno)
                        TestCase.assertEquals("MySuppress", uAnno!!.qualifiedName)

                        val uAttr = uAnno.findAttributeValue("message")
                        TestCase.assertEquals("Somehow", uAttr?.evaluate())
                        val jAttr = uAnno.javaPsi!!.findAttributeValue("message")
                        TestCase.assertEquals("Somehow", (jAttr as? PsiLiteral)?.value)

                        val psiAnno = node.getAnnotation("MySuppress")
                        TestCase.assertNotNull(psiAnno)
                        TestCase.assertEquals("MySuppress", psiAnno!!.qualifiedName)
                        TestCase.assertEquals(psiAnno.qualifiedName, uAnno.javaPsi?.qualifiedName)

                        val pAttr = psiAnno.findAttributeValue("message")
                        TestCase.assertEquals("Somehow", (pAttr as? PsiLiteral)?.value)

                        val javaPsiAnno = node.javaPsi.getAnnotation("MySuppress")
                        TestCase.assertNotNull(javaPsiAnno)
                        TestCase.assertEquals("MySuppress", javaPsiAnno!!.qualifiedName)

                        TestCase.assertEquals(psiAnno, javaPsiAnno)

                        return super.visitMethod(node)
                    }
                }
            )
        }
    }

    fun checkAnnotationOnPropertyWithValueClassInSignature(myFixture: JavaCodeInsightTestFixture) {
        // https://youtrack.jetbrains.com/issue/KTIJ-34167
        myFixture.configureByText(
            "test.kt",
            """
                package test.pkg

                annotation class Anno(
                  val value: Int = 0
                )

                @JvmInline
                value class IntValue(val value: Int) {
                    companion object {
                        @get:Anno(1) val withValueClassTypeSpecified_AnnoOnGetter: IntValue = IntValue(0)
                        @Anno val withValueClassTypeSpecified: IntValue = IntValue(0)
                        @Anno val withValueClassTypeUnspecified = IntValue(1)
                        @Anno val withNonValueClassTypeSpecified: Int = 2
                        @Anno val withNonValueClassTypeUnSpecified = 3
                    }
                }
            """.trimIndent()
        )

        runReadAction {
            val annoName = "test.pkg.Anno"
            var count = 0
            val uFile = myFixture.file.toUElementOfType<UFile>()!!
            uFile.accept(
                object : AbstractUastVisitor() {
                    override fun visitField(node: UField): Boolean {
                        if (!node.name.startsWith("with"))
                            return super.visitField(node)

                        val sAnnos = node.sourceAnnotations?.filter { it.qualifiedName == annoName }
                        TestCase.assertEquals(node.name, 1, sAnnos?.size)

                        val uAnnos = node.uAnnotations.filter { it.qualifiedName == annoName }
                        TestCase.assertEquals(node.name, 0, uAnnos.size)

                        val jAnnos = (node.javaPsi as? PsiField)?.annotations?.filter { it.qualifiedName == annoName }
                        TestCase.assertEquals(node.name, 0, jAnnos?.size)

                        count++
                        return super.visitField(node)
                    }

                    override fun visitMethod(node: UMethod): Boolean {
                        if (!node.name.startsWith("getWith"))
                            return super.visitMethod(node)

                        val expected = if (node.name.endsWith("AnnoOnGetter")) 1 else 0

                        val uAnnos = node.uAnnotations.filter { it.qualifiedName == annoName }
                        TestCase.assertEquals(node.name, expected, uAnnos.size)

                        val uAttr = uAnnos.singleOrNull()?.attributeValues?.find { it.name == "value" }
                        if (expected > 0) {
                            TestCase.assertNotNull(uAttr)
                        } else {
                            TestCase.assertNull(uAttr)
                        }

                        val jAnnos = node.javaPsi.annotations.filter { it.qualifiedName == annoName }
                        TestCase.assertEquals(node.name, expected, jAnnos.size)

                        val jAttr = jAnnos.singleOrNull()?.findAttribute("value")
                        if (expected > 0) {
                            TestCase.assertNotNull(jAttr)
                        } else {
                            TestCase.assertNull(jAttr)
                        }

                        count++
                        return super.visitMethod(node)
                    }
                }
            )
            // 5 fields and 5 getters
            TestCase.assertEquals(10, count)
        }
    }

    fun checkAnnotationOnJvmSynthetic(myFixture: JavaCodeInsightTestFixture) {
        // https://youtrack.jetbrains.com/issue/KTIJ-34874
        myFixture.configureByText(
            "test.kt",
            """
                package test.pkg
                
                annotation class Anno(
                  val value: String
                )
                
                class Test {
                  @Anno("attr")
                  @JvmSynthetic
                  fun foo() {}
                }
            """.trimIndent()
        )

        runReadAction {
            val annoName = "test.pkg.Anno"
            var count = 0
            val uFile = myFixture.file.toUElementOfType<UFile>()!!
            uFile.accept(
                object : AbstractUastVisitor() {
                    override fun visitMethod(node: UMethod): Boolean {
                        if (node.name != "foo")
                            return super.visitMethod(node)

                        val uAnnos = node.uAnnotations.filter { it.qualifiedName == annoName }
                        TestCase.assertEquals(node.name, 1, uAnnos.size)

                        val jAnnos = node.javaPsi.annotations.filter { it.qualifiedName == annoName }
                        TestCase.assertEquals(node.name, 1, jAnnos.size)

                        val attr = jAnnos.single().findAttribute("value")
                        TestCase.assertNotNull(attr)

                        count++
                        return super.visitMethod(node)
                    }
                }
            )
            TestCase.assertEquals(1, count)
        }
    }

    fun checkAnnotationOnReifiedInlineAndBackToUAnnotation(myFixture: JavaCodeInsightTestFixture) {
        // https://issuetracker.google.com/issues/351244334
        // https://youtrack.jetbrains.com/issue/KTIJ-35762
        myFixture.configureByText(
            "test.kt",
            """
                annotation class CheckResult

                class Example {
                    @CheckResult
                    fun regular(): Int = 1 

                    @CheckResult
                    inline fun inlined(crossinline block: () -> Int) = block()

                    @CheckResult
                    inline fun <reified T : Any> reified(crossinline block: () -> T): String {
                        val t = block()
                        return t::class.java.simpleName
                    }

                    // usage example
                    fun usage() {
                        val a = Example()
                        a.regular()
                        a.inlined { 2 }
                        a.reified { 3 }
                    }
                }
            """.trimIndent()
        )

        runReadAction {
            var count = 0
            val uFile = myFixture.file.toUElementOfType<UFile>()!!
            uFile.accept(
                object : AbstractUastVisitor() {
                    private var currentMethod: UMethod? = null

                    override fun visitMethod(node: UMethod): Boolean {
                        currentMethod = node
                        return super.visitMethod(node)
                    }

                    override fun afterVisitMethod(node: UMethod) {
                        currentMethod = null
                        super.afterVisitMethod(node)
                    }

                    override fun visitCallExpression(node: UCallExpression): Boolean {
                        if (currentMethod?.name != "usage") {
                            return super.visitCallExpression(node)
                        }

                        // E.g., Example()
                        if (node.isConstructorCall()) {
                            return super.visitCallExpression(node)
                        }

                        val resolved = node.resolve()
                            ?: return super.visitCallExpression(node)

                        // PsiAnnotation on the resolved call, even including reified inline, i.e., fake PSI
                        val anno = resolved.annotations.find { it.qualifiedName == "CheckResult" }
                        TestCase.assertNotNull(node.sourcePsi?.text, anno)
                        // Converting that back to UAnnotation
                        val uAnno =
                            UastFacade.convertElement(anno!!, node.uastParent, UAnnotation::class.java) as? UAnnotation
                        TestCase.assertNotNull(node.sourcePsi?.text, uAnno)
                        TestCase.assertEquals(anno.qualifiedName, uAnno!!.qualifiedName)

                        count++
                        return super.visitCallExpression(node)
                    }
                }
            )
            TestCase.assertEquals(3, count)
        }
    }

    fun checkTypealiasAnnotation(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """
              package org.junit;

              import java.lang.annotation.ElementType;
              import java.lang.annotation.Retention;
              import java.lang.annotation.RetentionPolicy;
              import java.lang.annotation.Target;

              @Retention(RetentionPolicy.RUNTIME)
              @Target({ElementType.METHOD})
              public @interface Test {
                  static class None extends Throwable {
                      private None() {
                      }
                  }
                  Class<? extends Throwable> expected() default None.class;
              }
            """.trimIndent()
        )
        myFixture.configureByText(
            "test.kt",
            """
            // Mimic typealias kotlin.test.Test
            typealias TT = org.junit.Test

            class MyTest {
              @TT(expected = Throwable::class)
              fun foo() {}
            }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val foo = uFile.findElementByTextFromPsi<UMethod>("foo", strict = false)
                .orFail("cant convert to UMethod: foo")
            val anno = foo.findAnnotation("org.junit.Test")
            TestCase.assertNotNull(anno)
            val expected = anno!!.findDeclaredAttributeValue("expected") as? UClassLiteralExpression
            TestCase.assertEquals("java.lang.Throwable", expected?.type?.canonicalText)
        }
    }

    fun checkAttributeValueWithExtraParenthesis(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "test.kt",
            """
                // not replaceWith=ReplaceWith(...), but extra parenthesis
                @Deprecated(message="good-bye", replaceWith=(ReplaceWith("bar()")))
                fun foo() {}
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val foo = uFile.findElementByTextFromPsi<UMethod>("foo", strict = false)
                .orFail("cant convert to UMethod: foo")
            val anno = foo.uAnnotations.single()
            val attr = anno.findAttributeValue("replaceWith")
            TestCase.assertNotNull(attr)
            val replaceWith = ((attr as? UParenthesizedExpression)?.expression ?: attr) as? UCallExpression
            TestCase.assertNotNull(replaceWith)
            val literal = replaceWith!!.valueArguments.getOrNull(0)?.evaluate()
            TestCase.assertNotNull(literal)
            TestCase.assertEquals("bar()", literal)
        }
    }

    fun checkMathPi(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "test.kt",
            """
                package test.pkg
                import kotlin.math.PI
                
                annotation class Anno(val x : Double)
                
                @Anno(x = -PI)
                class Foo

                @Anno(x = 2 * PI)
                class Bar
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            var count = 0
            uFile.accept(
                object : AbstractUastVisitor() {
                    override fun visitClass(node: UClass): Boolean {
                        if (node.isAnnotationType)
                            return super.visitClass(node)

                        val anno = node.uAnnotations.single()
                        val attr = anno.findAttributeValue("x")
                        TestCase.assertNotNull(attr)
                        val eval = attr!!.evaluate()
                        if (node.name == "Foo") {
                            TestCase.assertEquals(-PI, eval)
                        } else {
                            TestCase.assertEquals(2 * PI, eval)
                        }
                        return super.visitClass(node)
                    }

                    override fun visitSimpleNameReferenceExpression(node: USimpleNameReferenceExpression): Boolean {
                        val eval = node.evaluate()
                        TestCase.assertEquals(PI, eval)
                        count++
                        return super.visitSimpleNameReferenceExpression(node)
                    }
                }
            )
            TestCase.assertEquals(2, count)
        }
    }
}