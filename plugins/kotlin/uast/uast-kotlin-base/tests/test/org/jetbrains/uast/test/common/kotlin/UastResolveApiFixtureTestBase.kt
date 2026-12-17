// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.uast.test.common.kotlin

import com.intellij.lang.jvm.JvmModifier
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.platform.uast.testFramework.env.findElementByText
import com.intellij.platform.uast.testFramework.env.findElementByTextFromPsi
import com.intellij.platform.uast.testFramework.env.findUElementByTextFromPsi
import com.intellij.psi.CommonClassNames
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiCompiledElement
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiLiteral
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.PsiParameter
import com.intellij.psi.PsiType
import com.intellij.psi.PsiTypes
import com.intellij.psi.impl.source.PsiClassReferenceType
import com.intellij.testFramework.assertInstanceOf
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.intellij.lang.annotations.Language
import org.jetbrains.kotlin.builtins.StandardNames.ENUM_VALUES
import org.jetbrains.kotlin.builtins.StandardNames.ENUM_VALUE_OF
import org.jetbrains.kotlin.idea.base.test.JUnit4Assertions.assertSameElements
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.util.OperatorNameConventions
import org.jetbrains.uast.UAnnotation
import org.jetbrains.uast.UArrayAccessExpression
import org.jetbrains.uast.UBinaryExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UCallableReferenceExpression
import org.jetbrains.uast.UCatchClause
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UExpressionList
import org.jetbrains.uast.UFile
import org.jetbrains.uast.UImportStatement
import org.jetbrains.uast.ULambdaExpression
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UMultiResolvable
import org.jetbrains.uast.UObjectLiteralExpression
import org.jetbrains.uast.UParameter
import org.jetbrains.uast.UParenthesizedExpression
import org.jetbrains.uast.UPostfixExpression
import org.jetbrains.uast.UPrefixExpression
import org.jetbrains.uast.UQualifiedReferenceExpression
import org.jetbrains.uast.UReferenceExpression
import org.jetbrains.uast.UResolvable
import org.jetbrains.uast.USimpleNameReferenceExpression
import org.jetbrains.uast.UThisExpression
import org.jetbrains.uast.UTypeReferenceExpression
import org.jetbrains.uast.UUnaryExpression
import org.jetbrains.uast.UVariable
import org.jetbrains.uast.UastBinaryOperator
import org.jetbrains.uast.analysis.KotlinExtensionConstants.LAMBDA_THIS_PARAMETER_NAME
import org.jetbrains.uast.getContainingUMethod
import org.jetbrains.uast.getParameterForArgument
import org.jetbrains.uast.getParentOfType
import org.jetbrains.uast.getUCallExpression
import org.jetbrains.uast.kotlin.KotlinUFile
import org.jetbrains.uast.kotlin.KotlinUFunctionCallExpression
import org.jetbrains.uast.kotlin.psi.UastFakeLightMethodBase
import org.jetbrains.uast.toUElement
import org.jetbrains.uast.toUElementOfType
import org.jetbrains.uast.tryResolve
import org.jetbrains.uast.util.isConstructorCall
import org.jetbrains.uast.visitor.AbstractUastVisitor
import org.junit.jupiter.api.Assertions
import java.io.File
import kotlin.test.assertEquals

interface UastResolveApiFixtureTestBase {
    fun checkResolveStringFromUast(myFixture: JavaCodeInsightTestFixture, project: Project) {
        val file = myFixture.addFileToProject(
            "s.kt", """fun foo(){
                val s = "abc"
                s.toUpperCase()
                }
            ""${'"'}"""
        )

        runReadAction {
            val refs = file.findUElementByTextFromPsi<UQualifiedReferenceExpression>("s.toUpperCase()")
            val receiver = refs.receiver
            Assertions.assertEquals(CommonClassNames.JAVA_LANG_STRING, (receiver.getExpressionType() as PsiClassType).resolve()!!.qualifiedName!!)
            val resolve = (receiver as UReferenceExpression).resolve()

            val variable = file.findUElementByTextFromPsi<UVariable>("val s = \"abc\"")
            Assertions.assertEquals(resolve, variable.javaPsi)
            Assertions.assertTrue(
                PsiManager.getInstance(project).areElementsEquivalent(resolve, variable.sourcePsi),
                "resolved expression $resolve should be equivalent to ${variable.sourcePsi}"
            )
        }
    }

    fun checkResolveBuiltinOperator(myFixture: JavaCodeInsightTestFixture, project: Project) {
        val file = myFixture.addFileToProject("s.kt", """
            class Main { 
                fun bar(arg: String.(String) -> String) { }
            
                fun main() { 
                    bar(String::plus) 
                } 
            }
        """.trimIndent()
        )

        runReadAction {
            val refs = file.toUElement()!!.findElementByTextFromPsi<UCallableReferenceExpression>("String::plus")
            val resolved = (refs as UCallableReferenceExpression).resolve()
            assertInstanceOf<PsiMethod>(resolved)
            assertEquals((resolved as PsiMethod).name, "plus")
        }
    }

    fun checkResolveBuiltinClass(myFixture: JavaCodeInsightTestFixture, project: Project) {
        val file = myFixture.addFileToProject("s.kt", """
            class Main { 
                fun bar(arg: String.(String) -> String) { }
            
                fun main() { 
                    bar(String::plus) 
                } 
            }
        """.trimIndent()
        )

        runReadAction {
            val refs = file.toUElement()!!.findElementByTextFromPsi<UCallableReferenceExpression>("String::plus")
            val resolved = (refs as UCallableReferenceExpression).qualifierExpression?.tryResolve()
            assertInstanceOf<PsiClass>(resolved)
            assertEquals((resolved as PsiClass).name, "String")
        }
    }

    fun checkMultiResolve(myFixture: JavaCodeInsightTestFixture) {
        val file = myFixture.configureByText(
            "s.kt", """
                fun foo(): Int = TODO()
                fun foo(a: Int): Int = TODO()
                fun foo(a: Int, b: Int): Int = TODO()

                fun main(args: Array<String>) {
                    foo(1<caret>
                }"""
        )

        runReadAction {
            val main = file.toUElement()!!.findElementByTextFromPsi<UElement>("main").getContainingUMethod()!!
            val functionCall =
                main.findElementByText<UElement>("foo").uastParent as UCallExpression

            val resolvedDeclaration = (functionCall as UMultiResolvable).multiResolve()
            val resolvedDeclarationsStrings = resolvedDeclaration.map { it.element?.text ?: "<null>" }
            assertContainsElements(
                resolvedDeclarationsStrings,
                "fun foo(): Int = TODO()",
                "fun foo(a: Int): Int = TODO()",
                "fun foo(a: Int, b: Int): Int = TODO()"
            )

            Assertions.assertEquals(PsiTypes.intType(), functionCall.getExpressionType())

            val firstArgument = main.findElementByText<UElement>("1")
            val firstParameter = functionCall.getArgumentForParameter(0)
            Assertions.assertEquals(firstArgument, firstParameter)
        }
    }

    fun checkMultiResolveJava(myFixture: JavaCodeInsightTestFixture) {
        val file = myFixture.configureByText(
            "s.kt", """
                fun main(args: Array<String>) {
                    System.out.print("1"
                }
                """
        )

        runReadAction {
            val main = file.toUElement()!!.findElementByTextFromPsi<UElement>("main").getContainingUMethod()!!
            val functionCall = main.findElementByText<UElement>("print").uastParent as UCallExpression

            val resolvedDeclaration = (functionCall as UMultiResolvable).multiResolve()
            val resolvedDeclarationsStrings = resolvedDeclaration.mapNotNull { r ->
                (r.element as? PsiMethod)?.let { methodSignature(it) }
            }
            assertContainsElements(
                resolvedDeclarationsStrings,
                "void print(boolean)",
                "void print(char)",
                "void print(int)",
                "void print(long)",
                "void print(float)",
                "void print(double)",
                "void print(char[])",
                "void print(java.lang.String)",
                "void print(java.lang.Object)"
            )

            Assertions.assertEquals("kotlin.Unit", functionCall.getExpressionType()?.canonicalText)
        }
    }

    private fun methodSignature(psiMethod: PsiMethod): String {
        return buildString {
            append(psiMethod.returnType?.canonicalText)
            append(" ")
            append(psiMethod.name)
            append("(")
            psiMethod.parameterList.parameters.joinTo(this, separator = ", ") { it.type.canonicalText }
            append(")")
        }
    }

    fun checkMultiResolveJavaAmbiguous(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """
            public class JavaClass {

                public void setParameter(String name, int value){}
                public void setParameter(String name, double value){}
                public void setParameter(String name, String value){}

            }
        """
        )
        val file = myFixture.configureByText(
            "s.kt", """

                fun main(args: Array<String>) {
                    JavaClass().setParameter("1"
                }
                """
        )

        runReadAction {
            val main = file.toUElement()!!.findElementByTextFromPsi<UElement>("main").getContainingUMethod()!!
            val functionCall = main.findElementByText<UElement>("setParameter").uastParent as UCallExpression

            val resolvedDeclaration = (functionCall as UMultiResolvable).multiResolve()
            val resolvedDeclarationsStrings = resolvedDeclaration.map { it.element?.text ?: "<null>" }
            assertContainsElements(
                resolvedDeclarationsStrings,
                "public void setParameter(String name, int value){}",
                "public void setParameter(String name, double value){}",
                "public void setParameter(String name, String value){}"
            )

            Assertions.assertEquals(PsiTypes.voidType(), functionCall.getExpressionType())
        }
    }

    fun checkResolveFromBaseJava(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """public class X {
        |native String getFoo();
        |native void setFoo(@org.jetbrains.annotations.Nls String s);
        |}""".trimMargin()
        )
        myFixture.configureByText(
            "Foo.kt", """
               class Foo : X() {
               
                  fun foo(x : X) {
                    foo = "java superclass setter"
                    this.foo = "java superclass qualified setter"
                  }
                }
            """.trimIndent()
        )
        runReadAction {
            val main = myFixture.file.toUElement()!!.findElementByTextFromPsi<UElement>("foo").getContainingUMethod()!!
            (main.findElementByText<UElement>("foo = \"java superclass setter\"") as UBinaryExpression).leftOperand.let { it as UReferenceExpression }.let { assignment ->
                    val resolvedDeclaration = assignment.resolve()
                    Assertions.assertEquals(
                        "native void setFoo(@org.jetbrains.annotations.Nls String s);",
                        resolvedDeclaration?.text
                    )
                }
            (main.findElementByText<UElement>("this.foo = \"java superclass qualified setter\"") as UBinaryExpression).leftOperand.let { it as UReferenceExpression }.let { assignment ->
                    val resolvedDeclaration = assignment.resolve()
                    Assertions.assertEquals(
                        "native void setFoo(@org.jetbrains.annotations.Nls String s);",
                        resolvedDeclaration?.text
                    )
                }
        }
    }

    fun checkMultiResolveInClass(myFixture: JavaCodeInsightTestFixture) {
        val file = myFixture.configureByText(
            "s.kt", """
                class MyClass {

                    fun foo(): Int = TODO()
                    fun foo(a: Int): Int = TODO()
                    fun foo(a: Int, b: Int): Int = TODO()

                }

                fun foo(string: String) = TODO()

                fun main(args: Array<String>) {
                    MyClass().foo(
                }
            """
        )

        runReadAction {
            val functionCall =
                file.toUElement()!!.findElementByTextFromPsi<UElement>("main").getContainingUMethod()!!
                    .findElementByText<UElement>("foo").uastParent as UCallExpression

            val resolvedDeclaration = (functionCall as UMultiResolvable).multiResolve()
            val resolvedDeclarationsStrings = resolvedDeclaration.map { it.element?.text ?: "<null>" }
            assertContainsElements(
                resolvedDeclarationsStrings,
                "fun foo(): Int = TODO()",
                "fun foo(a: Int): Int = TODO()",
                "fun foo(a: Int, b: Int): Int = TODO()"
            )
            assertDoesntContain(resolvedDeclarationsStrings, "fun foo(string: String) = TODO()")
            Assertions.assertEquals(PsiTypes.intType(), functionCall.getExpressionType())
        }
    }

    fun checkResolveToFacade(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addFileToProject(
            "pkg/MyFacade.java", """
                package pkg;
                
                public class MyFacade {
                    public void bar(){}
                }
        """.trimIndent()
        )

        for (i in 1..3) {
            myFixture.addFileToProject(
                "pkg/mffacade$i.kt", """
                    @file:JvmMultifileClass
                    @file:JvmName("MyFacade")
                    package pkg;
                    
                    fun foo$i(vararg args: Int) = TODO()    
                """.trimIndent()
            )
        }

        val file = myFixture.configureByText(
            "s.kt", """
                import pkg.*
                
                fun main(args: Array<String>) {
                    foo1(1,2,3)
                    foo2(1,2,3)
                    foo3(1,2,3)
                }
            """
        )

        runReadAction {
            val main = file.toUElement()!!.findElementByTextFromPsi<UElement>("main").getContainingUMethod()!!
            val functionCalls = (1..3).map { i ->
                main.findElementByText<UElement>("foo$i").uastParent as UCallExpression
            }

            assertSameElements(
                functionCalls
                    .map { it.resolve()?.text ?: "<null>" },
                "fun foo1(vararg args: Int) = TODO()",
                "fun foo2(vararg args: Int) = TODO()",
                "fun foo3(vararg args: Int) = TODO()"
            )
        }
    }

    fun checkMultiConstructorResolve(myFixture: JavaCodeInsightTestFixture, project: Project) {
        val file = myFixture.configureByText(
            "s.kt", """
                class MyClass(int: Int) {

                    constructor(int: Int, int1: Int) : this(int + int1)

                    fun foo(): Int = TODO()

                }

                fun MyClass(string: String): MyClass = MyClass(1)

                fun main(args: Array<String>) {
                    MyClass(
                }
            """
        )

        runReadAction {
            val functionCall =
                file.toUElement()!!.findElementByTextFromPsi<UElement>("main").getContainingUMethod()!!
                    .findElementByText<UElement>("MyClass").uastParent as UCallExpression

            val resolvedDeclaration = (functionCall as UMultiResolvable).multiResolve()
            val resolvedDeclarationsStrings = resolvedDeclaration.map { it.element?.text ?: "<null>" }
            assertContainsElements(
                resolvedDeclarationsStrings,
                "(int: Int)",
                "constructor(int: Int, int1: Int) : this(int + int1)",
                "fun MyClass(string: String): MyClass = MyClass(1)"
            )
            assertDoesntContain(resolvedDeclarationsStrings, "fun foo(): Int = TODO()")
            Assertions.assertEquals(PsiType.getTypeByName("MyClass", project, file.resolveScope), functionCall.getExpressionType())
        }
    }

    fun checkMultiInvokableObjectResolve(myFixture: JavaCodeInsightTestFixture) {
        val file = myFixture.configureByText(
            "s.kt", """
                object Foo {

                    operator fun invoke(i: Int): Int = TODO()
                    operator fun invoke(i1: Int, i2: Int): Int = TODO()
                    operator fun invoke(i1: Int, i2: Int, i3: Int): Int = TODO()

                }

                fun main(args: Array<String>) {
                    Foo(
                }
            """
        )

        runReadAction {
            val functionCall =
                file.toUElement()!!.findElementByTextFromPsi<UElement>("main").getContainingUMethod()!!
                    .findElementByText<UElement>("Foo").uastParent as UCallExpression

            val resolvedDeclaration = (functionCall as UMultiResolvable).multiResolve()
            val resolvedDeclarationsStrings = resolvedDeclaration.map { it.element?.text ?: "<null>" }
            assertContainsElements(
                resolvedDeclarationsStrings,
                "operator fun invoke(i: Int): Int = TODO()",
                "operator fun invoke(i1: Int, i2: Int): Int = TODO()",
                "operator fun invoke(i1: Int, i2: Int, i3: Int): Int = TODO()"
            )
            Assertions.assertEquals(PsiTypes.intType(), functionCall.getExpressionType())
        }
    }

    fun checkMultiResolveJvmOverloads(myFixture: JavaCodeInsightTestFixture) {
        val file = myFixture.configureByText(
            "s.kt", """

                class MyClass {

                    @JvmOverloads
                    fun foo(i1: Int = 1, i2: Int = 2): Int = TODO()

                }

                fun main(args: Array<String>) {
                    MyClass().foo(
                }"""
        )

        runReadAction {
            val functionCall =
                file.toUElement()!!.findElementByTextFromPsi<UElement>("main").getContainingUMethod()!!
                    .findElementByText<UElement>("foo").uastParent as UCallExpression

            val resolvedDeclaration = (functionCall as UMultiResolvable).multiResolve()
            val resolvedDeclarationsStrings = resolvedDeclaration.map { it.element?.text ?: "<null>" }
            assertContainsElements(
                resolvedDeclarationsStrings,
                "@JvmOverloads\n                    fun foo(i1: Int = 1, i2: Int = 2): Int = TODO()"
            )
            Assertions.assertEquals(PsiTypes.intType(), functionCall.getExpressionType())
        }
    }

    fun checkLocalResolve_class(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                fun test() {
                  class LocalClass(i: Int)
                  
                  val lc = LocalClass(42)
                  
                  class LocalClassWithImplicitConstructor
                  
                  val lcwic = LocalClassWithImplicitConstructor()
                  
                  class LocalClassWithGeneric<T>(t: T)
                  
                  val lgc = LocalClassWithGeneric<String>("hi")
                }
            """.trimIndent()
        )
        runReadAction {
            myFixture.file.toUElement()!!.accept(
                object : AbstractUastVisitor() {
                    override fun visitCallExpression(node: UCallExpression): Boolean {
                        val resolved = node.resolve()
                        Assertions.assertNotNull(resolved)
                        Assertions.assertTrue(resolved!!.isConstructor)

                        val resolvedViaReference = node.classReference?.resolve()
                        Assertions.assertNotNull(resolvedViaReference)
                        Assertions.assertTrue(resolvedViaReference is PsiClass)
                        Assertions.assertTrue((resolvedViaReference as PsiClass).name?.startsWith("LocalClass") == true)

                        // KTIJ-17870
                        val type = node.getExpressionType()
                        Assertions.assertTrue(type is PsiClassType)
                        Assertions.assertTrue((type as PsiClassType).name.startsWith("LocalClass"))
                        val resolvedFromType = type.resolve()
                        Assertions.assertNotNull(resolvedFromType)
                        Assertions.assertTrue(resolvedFromType is PsiClass)
                        Assertions.assertTrue((resolvedFromType as PsiClass).name?.startsWith("LocalClass") == true)

                        return super.visitCallExpression(node)
                    }
                }
            )
        }
    }

    fun checkLocalResolve_function(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "MyClass.kt", """
            fun foo() {
                fun bar() {}
                
                ba<caret>r()
            }
        """
        )

        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            val resolved = uCallExpression.resolve()
                .orFail("cant resolve from $uCallExpression")
            Assertions.assertEquals("bar", resolved.name)
        }
    }

    fun checkGetJavaClass(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Test {
                  fun test() {
                    val x = Test::class.ja<caret>va
                  }
                }
            """
        )
        runReadAction {
            val j = myFixture.file.findElementAt(myFixture.caretOffset).toUElement()?.getParentOfType<USimpleNameReferenceExpression>()
                .orFail("cant convert to USimpleNameReferenceExpression")
            val resolved = j.resolve() as? KtProperty
            // With @JvmName("getJavaClass") on getter
            Assertions.assertEquals("java", resolved?.name)
        }
    }

    fun checkResolveLocalDefaultConstructor(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "MyClass.kt", """
            fun foo() {
                class LocalClass

                val lc = Local<caret>Class()
            }
        """
        )

        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            val resolved = uCallExpression.resolve()
                .orFail("cant resolve from $uCallExpression")
            Assertions.assertTrue(resolved.isConstructor, "Not resolved to local class default constructor")
            Assertions.assertEquals("LocalClass", resolved.name)
        }
    }

    fun checkResolveJavaDefaultConstructor(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """public class JavaClass { }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                fun test() {
                  val instance = Java<caret>Class()
                }
            """.trimIndent()
        )
        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            // KTIJ-21555
            val notResolved = uCallExpression.resolve()
            Assertions.assertNull(notResolved)
            val resolved = uCallExpression.classReference?.resolve() as? PsiClass
            Assertions.assertNotNull(resolved)
            Assertions.assertEquals("JavaClass", resolved!!.name)
        }
    }

    fun checkResolveKotlinDefaultConstructor(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class KotlinClass { }
                fun test() {
                  val instance = Kotlin<caret>Class()
                }
            """.trimIndent()
        )
        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            val resolved = uCallExpression.resolve()
                .orFail("cant resolve from $uCallExpression")
            Assertions.assertTrue(resolved.isConstructor, "Not resolved to Kotlin class default constructor")
            Assertions.assertEquals("KotlinClass", resolved.name)
        }
    }

    fun checkResolveJavaClassAsAnonymousObjectSuperType(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """public class JavaClass { }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                fun foo() {
                    val o = object : JavaClass() { }
                }
            """.trimIndent()
        )

        runReadAction {
            val o = myFixture.file.toUElement()!!.findElementByTextFromPsi<UObjectLiteralExpression>("object : JavaClass() { }")
            val resolved = (o.classReference?.resolve() as? PsiClass)
                .orFail("cant resolve Java class as a super type of an anonymous object")
            Assertions.assertEquals("JavaClass", resolved.name)
        }
    }

    fun checkResolveCompiledAnnotation(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "MyClass.kt", """
            @Deprecated(message = "deprecated")    
            fun foo() {}
        """
        )

        runReadAction {
            val compiledAnnotationParameter = myFixture.file.toUElement()!!.findElementByTextFromPsi<USimpleNameReferenceExpression>("message")
            val resolved = (compiledAnnotationParameter.resolve() as? PsiMethod)
                .orFail("cant resolve annotation parameter")
            Assertions.assertEquals("message", resolved.name)
        }
    }

    fun checkResolveExplicitLambdaParameter(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                inline fun <T, R> T.use(block: (T) -> R): R {
                  return block(this)
                }
                
                fun foo() {
                  42.use { it ->
                    i<caret>t.toString()
                  }
                }
            """.trimIndent()
        )

        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            Assertions.assertEquals("it", (uCallExpression.receiver as? USimpleNameReferenceExpression)?.identifier)
            val resolved = (uCallExpression.receiver?.tryResolve() as? PsiParameter)
                .orFail("cant resolve explicit lambda parameter")
            Assertions.assertEquals("it", resolved.name)
        }
    }

    fun checkResolveImplicitLambdaParameter(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                inline fun <T, R> T.use(block: (T) -> R): R {
                  return block(this)
                }
                
                fun foo() {
                  42.use { i<caret>t.toString() }
                }
            """.trimIndent()
        )

        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            Assertions.assertEquals("it", (uCallExpression.receiver as? USimpleNameReferenceExpression)?.identifier)
            // No source for implicit lambda parameter. Expect to be resolved to fake PsiParameter used inside ULambdaExpression
            val resolved = (uCallExpression.receiver?.tryResolve() as? PsiParameter)
                .orFail("cant resolve implicit lambda parameter")
            Assertions.assertEquals("it", resolved.name)

            // Inspired by https://issuetracker.google.com/issues/298483892
            val uParameter = resolved.toUElementOfType<UParameter>()
            Assertions.assertNotNull(uParameter)
            Assertions.assertEquals(resolved.name, uParameter!!.name)
        }
    }

    fun checkResolveImplicitLambdaParameter_binary(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """
                package test.pkg;
                
                public class Foo {
                }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                package test.pkg

                inline fun <T, R> T.use(block: (T) -> R): R {
                  return block(this)
                }
                
                class Test {
                  lateinit var x: Foo
                    private set
                    
                  init {
                    Foo().use {
                      x = it
                    }
                  }
                }
            """.trimIndent()
        )

        runReadAction {
            val assign = myFixture.file.findUElementByTextFromPsi<UBinaryExpression>("x = it", strict = false)
                .orFail("cant convert to UBinaryExpression")
            val ref = assign.rightOperand as USimpleNameReferenceExpression
            Assertions.assertEquals("it", ref.identifier)
            // No source for implicit lambda parameter. Expect to be resolved to fake PsiParameter used inside ULambdaExpression
            val resolved = (ref.resolve() as? PsiParameter)
                .orFail("cant resolve implicit lambda parameter")
            Assertions.assertEquals("it", resolved.name)
        }
    }

    fun checkNullityOfResolvedLambdaParameter(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """
                class MyLiveData<T> {
                  public void addSource(MyLiveData<S> source, Observer<? super S> onChanged) {}
                  public void setValue(T value) {}
                }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                fun interface Observer<T> {
                  fun onChanged(value: T)
                }
                
                class Test {
                  val myData = MyLiveData<List<Boolean>>()
                  
                  init {
                    myData.addSource(getSources()) { data ->
                      myData.value = da<caret>ta
                    }
                  }
                  
                  private fun getSources(): MyLiveData<List<Boolean>> = TODO()
                }
            """.trimIndent()
        )
        runReadAction {
            val ref = myFixture.file.findElementAt(myFixture.caretOffset).toUElement()?.getParentOfType<UReferenceExpression>()
                .orFail("cant convert to UReferenceExpression")
            val resolved = (ref.resolve() as? PsiParameter)
                .orFail("cant resolve lambda parameter")
            Assertions.assertFalse(resolved.annotations.any { it.isNullnessAnnotation })
        }
    }

    fun checkResolveSyntheticMethod(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "MyClass.kt", """
            annotation class MyAnnotation

            class Foo {
                @MyAnnotation
                @JvmSynthetic
                fun bar() {}
            }

            fun test() {
                Foo().ba<caret>r()
            }
        """
        )

        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            val resolved = uCallExpression.resolve()
                .orFail("cant resolve from $uCallExpression")
            Assertions.assertEquals("bar", resolved.name)

            Assertions.assertEquals(2, resolved.annotations.size)
            Assertions.assertTrue(resolved.hasAnnotation("MyAnnotation"))
            Assertions.assertTrue(resolved.hasAnnotation("kotlin.jvm.JvmSynthetic"))
        }
    }

    fun checkMapFunctions(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
            fun foo(map: MutableMap<String, String>) {
              map.getOrDefault("a", null)
              map.getOrDefault("a", "b")
              map.remove("a", "b")
            }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            // https://issuetracker.google.com/234358370 (null key)
            // https://issuetracker.google.com/221280939 (null default value)
            val getOrDefaultExt = uFile.findElementByTextFromPsi<UCallExpression>("getOrDefault(\"a\", null)", strict = false)
                .orFail("cant convert to UCallExpression")
            Assertions.assertEquals(2, getOrDefaultExt.valueArgumentCount)
            Assertions.assertEquals("a", getOrDefaultExt.valueArguments[0].evaluate())
            Assertions.assertEquals(null, getOrDefaultExt.valueArguments[1].evaluate())
            val getOrDefaultExtResolved = getOrDefaultExt.resolve()
                .orFail("cant resolve from $getOrDefaultExt")
            Assertions.assertEquals("getOrDefault", getOrDefaultExtResolved.name)
            Assertions.assertEquals("CollectionsJDK8Kt", getOrDefaultExtResolved.containingClass?.name)

            val getOrDefault = uFile.findElementByTextFromPsi<UCallExpression>("getOrDefault(\"a\", \"b\")", strict = false)
                .orFail("cant convert to UCallExpression")
            Assertions.assertEquals(2, getOrDefault.valueArgumentCount)
            Assertions.assertEquals("a", getOrDefault.valueArguments[0].evaluate())
            Assertions.assertEquals("b", getOrDefault.valueArguments[1].evaluate())
            val getOrDefaultResolved = getOrDefault.resolve()
                .orFail("cant resolve from $getOrDefault")
            Assertions.assertTrue(getOrDefaultResolved is PsiCompiledElement)
            Assertions.assertEquals("getOrDefault", getOrDefaultResolved.name)
            Assertions.assertEquals("Map", getOrDefaultResolved.containingClass?.name)

            val remove = uFile.findElementByTextFromPsi<UCallExpression>("remove", strict = false)
                .orFail("cant convert to UCallExpression")
            val removeResolved = remove.resolve()
                .orFail("cant resolve from $remove")
            Assertions.assertTrue(removeResolved is PsiCompiledElement)
            Assertions.assertEquals("remove", removeResolved.name)
            Assertions.assertEquals("Map", removeResolved.containingClass?.name)
        }
    }

    fun checkListIterator(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
            fun foo() {
              val li = ArrayList<String>().listIterator()
              li.<caret>add("test")
            }
            """.trimIndent()
        )

        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            val resolved = uCallExpression.resolve()
                .orFail("cant resolve from $uCallExpression")
            Assertions.assertEquals("add", resolved.name)
            Assertions.assertEquals("ListIterator", resolved.containingClass?.name)
        }
    }

    fun checkStringJVM(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
            fun foo() {
                "with default".capitalize()
                "without default".capitalize(Locale.US)
                "with default".toUpperCase()
                "without default".toUpperCase(Locale.US)
            }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            val withDefaultCapitalize = uFile.findElementByTextFromPsi<UCallExpression>("capitalize()", strict = false)
                .orFail("cant convert to UCallExpression")
            val withDefaultCapitalizeResolved = withDefaultCapitalize.resolve()
                .orFail("cant resolve from $withDefaultCapitalize")
            Assertions.assertEquals("capitalize", withDefaultCapitalizeResolved.name)
            Assertions.assertEquals(1, withDefaultCapitalizeResolved.parameterList.parametersCount)
            Assertions.assertEquals("java.lang.String", withDefaultCapitalizeResolved.parameterList.parameters[0].type.canonicalText)

            val withoutDefaultCapitalize = uFile.findElementByTextFromPsi<UCallExpression>("capitalize(Locale.US)", strict = false)
                .orFail("cant convert to UCallExpression")
            val withoutDefaultCapitalizeResolved = withoutDefaultCapitalize.resolve()
                .orFail("cant resolve from $withoutDefaultCapitalize")
            Assertions.assertEquals("capitalize", withoutDefaultCapitalizeResolved.name)
            Assertions.assertEquals(2, withoutDefaultCapitalizeResolved.parameterList.parametersCount)
            Assertions.assertEquals("java.lang.String", withoutDefaultCapitalizeResolved.parameterList.parameters[0].type.canonicalText)
            Assertions.assertEquals("java.util.Locale", withoutDefaultCapitalizeResolved.parameterList.parameters[1].type.canonicalText)

            val withDefaultUpperCase = uFile.findElementByTextFromPsi<UCallExpression>("toUpperCase()", strict = false)
                .orFail("cant convert to UCallExpression")
            val withDefaultUpperCaseResolved = withDefaultUpperCase.resolve()
                .orFail("cant resolve from $withDefaultUpperCase")
            Assertions.assertEquals("toUpperCase", withDefaultUpperCaseResolved.name)
            Assertions.assertEquals(1, withDefaultUpperCaseResolved.parameterList.parametersCount)
            Assertions.assertEquals("java.lang.String", withDefaultUpperCaseResolved.parameterList.parameters[0].type.canonicalText)

            val withoutDefaultUpperCase = uFile.findElementByTextFromPsi<UCallExpression>("toUpperCase(Locale.US)", strict = false)
                .orFail("cant convert to UCallExpression")
            val withoutDefaultUpperCaseResolved = withoutDefaultUpperCase.resolve()
                .orFail("cant resolve from $withoutDefaultUpperCase")
            Assertions.assertEquals("toUpperCase", withoutDefaultUpperCaseResolved.name)
            Assertions.assertEquals(2, withoutDefaultUpperCaseResolved.parameterList.parametersCount)
            Assertions.assertEquals("java.lang.String", withoutDefaultUpperCaseResolved.parameterList.parameters[0].type.canonicalText)
            Assertions.assertEquals("java.util.Locale", withoutDefaultUpperCaseResolved.parameterList.parameters[1].type.canonicalText)
        }
    }

    fun checkArgumentMappingDefaultValue(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
            class Foo {
                fun boo(ch: Char, i: Int = 42): Int {
                  return i
                }
            }
            
            fun box(foo: Foo) = run {
                foo.b<caret>oo('x')
            }
        """
        )

        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            val resolved = uCallExpression.resolve()
                .orFail("cant resolve from $uCallExpression")

            resolved.parameters.forEachIndexed { index, _ ->
                val arg = uCallExpression.getArgumentForParameter(index)
                if (index == 0) {
                    Assertions.assertNotNull(arg, "Value parameter ch of function boo")
                    Assertions.assertEquals('x', arg?.evaluate())
                } else {
                    // 2nd parameter has a default value, and is not passed.
                    Assertions.assertNull(arg)
                }
            }
        }
    }

    fun checkArgumentMappingExtensionFunction(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
            class Foo {
            }
            
            fun Foo.boo(ch: Char): Int {
                return 42
            }
            
            fun box(foo: Foo) = run {
                foo.b<caret>oo('x')
            }
        """
        )

        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            val resolved = uCallExpression.resolve()
                .orFail("cant resolve from $uCallExpression")

            resolved.parameters.forEachIndexed { index, _ ->
                val arg = uCallExpression.getArgumentForParameter(index)
                if (index == 0) {
                    // Extension receiver parameter
                    Assertions.assertNotNull(arg, "Extension receiver parameter")
                    Assertions.assertEquals("foo", (arg as? USimpleNameReferenceExpression)?.identifier)
                } else {
                    // one and only parameter becomes 2nd parameter in JVM bytecode.
                    Assertions.assertNotNull(arg, "Value parameter ch of function boo")
                    Assertions.assertEquals('x', arg?.evaluate())
                }
            }
        }
    }

    fun checkArgumentMappingVararg(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
            class Foo {
                fun boo(vararg chars: Char): Int {
                  return chars.size
                }
            }
            
            fun box(foo: Foo) = run {
                foo.b<caret>oo('x', 'y', 'z')
            }
        """
        )

        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            val resolved = uCallExpression.resolve()
                .orFail("cant resolve from $uCallExpression")

            resolved.parameters.forEachIndexed { index, _ ->
                val arg = uCallExpression.getArgumentForParameter(index)
                Assertions.assertNotNull(arg, "vararg chars of function boo")
                Assertions.assertTrue(arg is UExpressionList)
                val varargValues = (arg as UExpressionList).expressions.map { it.evaluate() }
                assertSameElements(listOf('x', 'y', 'z'), varargValues) {
                    varargValues.joinToString(separator = ", ", prefix = "[", postfix = "]")
                }
            }
        }
    }

    fun checkArgumentMappingOOBE(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
            class Foo {
                suspend fun boo(ch: Char): Int {
                  return 42
                }
            }
            
            fun box(foo: Foo) = run {
                foo.b<caret>oo('x')
            }
        """
        )

        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            val resolved = uCallExpression.resolve()
                .orFail("cant resolve from $uCallExpression")

            resolved.parameters.forEachIndexed { index, _ ->
                val arg = uCallExpression.getArgumentForParameter(index)
                if (index == 0) {
                    Assertions.assertNotNull(arg, "Value parameter ch of function boo")
                    Assertions.assertEquals('x', arg?.evaluate())
                } else {
                    // That suspend function has only one parameter. Anything else is generated by the compiler.
                    // But, at least, UCallExpression#getArgumentForParameter should not raise an out-of-bound exception.
                    Assertions.assertNull(arg)
                }
            }
        }
    }

    fun checkArgumentMappingSAM(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Test {
                    fun interface Foo {
                        fun foo()
                    }

                    fun uiMethod() {}

                    fun test(foo: Foo) {}

                    fun testLambda() {
                        te<caret>st { uiMethod() }
                    }
                }
            """.trimIndent()
        )

        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            val resolved = uCallExpression.resolve()
                .orFail("cant resolve from $uCallExpression")

            resolved.parameters.forEachIndexed { index, _ ->
                val arg = uCallExpression.getArgumentForParameter(index)
                Assertions.assertNotNull(arg)
                Assertions.assertTrue(arg is ULambdaExpression)
                Assertions.assertEquals("Test.Foo", (arg as ULambdaExpression).functionalInterfaceType?.canonicalText)
            }
        }
    }

    fun checkArgumentMappingSAM_methodReference(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Test {
                    fun interface Foo {
                        fun foo()
                    }

                    fun uiMethod() {}

                    fun test(foo: Foo) {}
                    
                    fun testMethodRef() {
                      te<caret>st(this::uiMethod)
                    }
                }
            """.trimIndent()
        )

        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            val resolved = uCallExpression.resolve()
                .orFail("cant resolve from $uCallExpression")

            resolved.parameters.forEachIndexed { index, _ ->
                val arg = uCallExpression.getArgumentForParameter(index)
                Assertions.assertNotNull(arg)
                Assertions.assertTrue(arg is UCallableReferenceExpression)
                Assertions.assertEquals("uiMethod", (arg as UCallableReferenceExpression).callableName)
            }
        }
    }

    fun checkParameterForArgument_extensionReceiver_suspend(myFixture: JavaCodeInsightTestFixture) {
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "test/pkg/HttpClient.kt", """
                interface HttpClient

                interface HttpRequestBuilder

                interface DefaultClientWebSocketSession

                public suspend fun HttpClient.webSocket(
                    request: HttpRequestBuilder.() -> Unit,
                    block: suspend DefaultClientWebSocketSession.() -> Unit
                ) {}

                public suspend fun HttpClient.webSocket(
                    urlString: String,
                    request: HttpRequestBuilder.() -> Unit = {},
                    block: suspend DefaultClientWebSocketSession.() -> Unit
                ) {}
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                import test.pkg.*

                suspend fun bar(client: HttpClient) {
                    client.web<caret>Socket("http://localhost/abc") {}
                }
            """.trimIndent()
        )

        try {
            runReadAction {
                val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                    .orFail("cant convert to UCallExpression")
                val arg = uCallExpression.getArgumentForParameter(1)
                    .orFail("cant get the first argument (except for the extension receiver)")
                val psiParam = uCallExpression.getParameterForArgument(arg)
                Assertions.assertNotNull(psiParam)
                Assertions.assertEquals("urlString", psiParam!!.name)
            }
        } finally {
          mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkSyntheticEnumMethods(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "MyClass.kt", """
            enum class MyEnum  {
                FOO,
                BAR;
            }
            
            fun testValueOf() {
              MyEnum.valueOf("FOO")
            }
            
            fun testValues() {
              MyEnum.values()
            }
        """
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val myEnum = uFile.findElementByTextFromPsi<UClass>("MyEnum", strict = false)
            Assertions.assertNotNull(myEnum, "can't convert enum class MyEnum")

            val syntheticMethods = setOf(ENUM_VALUES.identifier, ENUM_VALUE_OF.identifier)
            var metValues = false
            var metValueOf = false
            myEnum.methods.forEach { mtd ->
                if (!mtd.isConstructor) {
                    Assertions.assertNotNull(mtd.returnType, "Null return type of $mtd")
                }
                if (mtd.name in syntheticMethods) {
                    when (mtd.name) {
                        ENUM_VALUES.identifier -> metValues = true
                        ENUM_VALUE_OF.identifier -> metValueOf = true
                    }
                    Assertions.assertTrue(
                        mtd.javaPsi.modifierList.annotations.any { it.isNullnessAnnotation },
                        "Missing nullness annotations on $mtd"
                    )
                }
            }
            Assertions.assertTrue(metValues, "Expect to meet synthetic values() methods in an enum class")
            Assertions.assertTrue(metValueOf, "Expect to meet synthetic valueOf(String) methods in an enum class")

            val testValueOf = uFile.findElementByTextFromPsi<UMethod>("testValueOf", strict = false)
            Assertions.assertNotNull(testValueOf, "testValueOf should be successfully converted")
            val valueOfCall = testValueOf.findElementByText<UElement>("valueOf").uastParent as UCallExpression
            val resolvedValueOfCall = valueOfCall.resolve()
            Assertions.assertNotNull(resolvedValueOfCall, "Unresolved MyEnum.valueOf(String)")
            Assertions.assertNotNull(resolvedValueOfCall?.returnType, "Null return type of $resolvedValueOfCall")
            Assertions.assertTrue(
                resolvedValueOfCall!!.annotations.any { it.isNullnessAnnotation },
                "Missing nullness annotations on $resolvedValueOfCall"
            )

            val testValues = uFile.findElementByTextFromPsi<UMethod>("testValues", strict = false)
            Assertions.assertNotNull(testValues, "testValues should be successfully converted")
            val valuesCall = testValues.findElementByText<UElement>("values").uastParent as UCallExpression
            val resolvedValuesCall = valuesCall.resolve()
            Assertions.assertNotNull(resolvedValuesCall, "Unresolved MyEnum.values()")
            Assertions.assertNotNull(resolvedValuesCall?.returnType, "Null return type of $resolvedValuesCall")
            Assertions.assertTrue(
                resolvedValuesCall!!.annotations.any { it.isNullnessAnnotation },
                "Missing nullness annotations on $resolvedValuesCall"
            )
        }
    }

    fun checkArrayAccessOverloads(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """
            public class SparseArray<E> {
              private Map<Long, E> map = new HashMap<Long, E>();
              public void set(int key, E value) { map.put(key, value); }
              public void set(long key, E value) { map.put(key, value); }
              public E get(int key) { return map.get(key); }
              public E get(long key) { return map.get(key); }
            }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                fun foo(array: SparseArray<String>) {
                  array[42L] = "forty"
                  val y = array[42]
                  array[42L] += " two"
                }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            val set = uFile.findElementByTextFromPsi<UArrayAccessExpression>("array[42L]", strict = false)
                .orFail("cant convert to UArrayAccessExpression")
            val setResolved = (set.resolve() as? PsiMethod)
                .orFail("cant resolve from $set")
            Assertions.assertEquals("set", setResolved.name)
            Assertions.assertEquals(2, setResolved.parameterList.parameters.size)
            Assertions.assertEquals("long", setResolved.parameterList.parameters[0].type.canonicalText)
            Assertions.assertEquals("E", setResolved.parameterList.parameters[1].type.canonicalText)
            Assertions.assertEquals("void", setResolved.returnType?.canonicalText)

            val op = uFile.findElementByTextFromPsi<UBinaryExpression>("array[42L] =", strict = false)
                .orFail("cant convert to UBinaryExpression")
            val opResolved = op.resolveOperator()
                .orFail("cant resolve from $op")
            Assertions.assertEquals(setResolved, opResolved)

            val get = uFile.findElementByTextFromPsi<UArrayAccessExpression>("array[42]", strict = false)
                .orFail("cant convert to UArrayAccessExpression")
            val getResolved = (get.resolve() as? PsiMethod)
                .orFail("cant resolve from $get")
            Assertions.assertEquals("get", getResolved.name)
            Assertions.assertEquals(1, getResolved.parameterList.parameters.size)
            Assertions.assertEquals("int", getResolved.parameterList.parameters[0].type.canonicalText)
            Assertions.assertEquals("E", getResolved.returnType?.canonicalText)

            val augmented = uFile.findElementByTextFromPsi<UBinaryExpression>("array[42L] +=", strict = false)
                .orFail("cant convert to UBinaryExpression")
            val augmentedResolved = augmented.resolveOperator()
                .orFail("cant resolve from $augmented")
            // NB: not exactly same as above one, which is `E get(int)`, whereas this one is `E get(long)`
            Assertions.assertEquals(getResolved.name, augmentedResolved.name)
            Assertions.assertEquals(1, augmentedResolved.parameterList.parameters.size)
            Assertions.assertEquals("long", augmentedResolved.parameterList.parameters[0].type.canonicalText)
            Assertions.assertEquals("E", augmentedResolved.returnType?.canonicalText)
        }
    }

    fun checkPrimitiveOperator(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                fun testString(s1: String, s2: String) {
                    return s1 + s2
                }

                fun testLong(l1: Long, l2: Long) {
                    return l1 + l2
                }

                fun testInt(i1: Int, i2: Int) {
                    return i1 + i2
                }

                fun testIntRange(ir1: IntRange, ir2: IntRange) {
                    return ir1 + ir2
                }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            var count = 0
            uFile.accept(
                object : AbstractUastVisitor() {
                    override fun visitBinaryExpression(node: UBinaryExpression): Boolean {
                        val resolved = node.resolveOperator()
                        val receiverType = node.leftOperand.getExpressionType()
                        if (receiverType in PsiTypes.primitiveTypes()) {
                            Assertions.assertNull(resolved, "${resolved?.containingClass?.name}#${resolved?.name}")
                        } else {
                            Assertions.assertEquals("plus", resolved?.name, node.sourcePsi?.text)
                        }
                        count++
                        return super.visitBinaryExpression(node)
                    }
                }
            )
            Assertions.assertEquals(4, count)
        }
    }

    fun checkOperatorOverloads(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                data class Point(val x: Int, val y: Int) {
                  operator fun unaryMinus() = Point(-x, -y)
                  operator fun inc() = Point(x + 1, y + 1)
                  
                  operator fun plus(increment: Int) = Point(x + increment, y + increment)
                  operator fun plus(other: Point) = Point(x + other.x, y + other.y)
                }
                operator fun Point.unaryPlus() = Point(+x, +y)
                operator fun Point.dec() = Point(x - 1, y - 1)
                
                fun foo(u: Point, v: Point) {
                  -u
                  +u
                  --u
                  ++u
                  u--
                  u++
                  u + 1
                  u + v
                  var x = Point(0, 0)
                  x += Point(4, 2)
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            val minusU = uFile.findElementByTextFromPsi<UPrefixExpression>("-u", strict = false)
                .orFail("cant convert to UPrefixExpression")
            Assertions.assertEquals("-", minusU.operatorIdentifier?.name)
            val unaryMinus = minusU.resolveOperator()
            Assertions.assertEquals("unaryMinus", unaryMinus?.name)
            Assertions.assertEquals("Point", unaryMinus?.containingClass?.name)

            val plusU = uFile.findElementByTextFromPsi<UPrefixExpression>("+u", strict = false)
                .orFail("cant convert to UPrefixExpression")
            Assertions.assertEquals("+", plusU.operatorIdentifier?.name)
            val unaryPlus = plusU.resolveOperator()
            Assertions.assertEquals("unaryPlus", unaryPlus?.name)
            Assertions.assertEquals("MainKt", unaryPlus?.containingClass?.name)

            val minusMinusU = uFile.findElementByTextFromPsi<UPrefixExpression>("--u", strict = false)
                .orFail("cant convert to UPrefixExpression")
            Assertions.assertEquals("--", minusMinusU.operatorIdentifier?.name)
            val dec1 = minusMinusU.resolveOperator()
            Assertions.assertEquals("dec", dec1?.name)
            Assertions.assertEquals("MainKt", dec1?.containingClass?.name)

            val plusPlusU = uFile.findElementByTextFromPsi<UPrefixExpression>("++u", strict = false)
                .orFail("cant convert to UPrefixExpression")
            Assertions.assertEquals("++", plusPlusU.operatorIdentifier?.name)
            val inc1 = plusPlusU.resolveOperator()
            Assertions.assertEquals("inc", inc1?.name)
            Assertions.assertEquals("Point", inc1?.containingClass?.name)

            val uMinusMinus = uFile.findElementByTextFromPsi<UPostfixExpression>("u--", strict = false)
                .orFail("cant convert to UPostfixExpression")
            Assertions.assertEquals("--", uMinusMinus.operatorIdentifier?.name)
            val dec2 = uMinusMinus.resolveOperator()
            Assertions.assertEquals("dec", dec2?.name)
            Assertions.assertEquals("MainKt", dec2?.containingClass?.name)

            val uPlusPlus = uFile.findElementByTextFromPsi<UPostfixExpression>("u++", strict = false)
                .orFail("cant convert to UPostfixExpression")
            Assertions.assertEquals("++", uPlusPlus.operatorIdentifier?.name)
            val inc2 = uPlusPlus.resolveOperator()
            Assertions.assertEquals("inc", inc2?.name)
            Assertions.assertEquals("Point", inc2?.containingClass?.name)

            val uPlusOne = uFile.findElementByTextFromPsi<UBinaryExpression>("u + 1", strict = false)
                .orFail("cant convert to UBinaryExpression")
            Assertions.assertEquals("+", uPlusOne.operatorIdentifier?.name)
            val plusOne = uPlusOne.resolveOperator()
            Assertions.assertEquals("plus", plusOne?.name)
            Assertions.assertEquals("increment", plusOne?.parameters?.get(0)?.name)
            Assertions.assertEquals("Point", plusOne?.containingClass?.name)

            val uPlusV = uFile.findElementByTextFromPsi<UBinaryExpression>("u + v", strict = false)
                .orFail("cant convert to UBinaryExpression")
            Assertions.assertEquals("+", uPlusV.operatorIdentifier?.name)
            var plusPoint = uPlusV.resolveOperator()
            Assertions.assertEquals("plus", plusPoint?.name)
            Assertions.assertEquals("other", plusPoint?.parameters?.get(0)?.name)
            Assertions.assertEquals("Point", plusPoint?.containingClass?.name)

            val xPlusEq = uFile.findElementByTextFromPsi<UBinaryExpression>("x +=", strict = false)
                .orFail("cant convert to UBinaryExpression")
            Assertions.assertEquals("+", uPlusV.operatorIdentifier?.name)
            plusPoint = xPlusEq.resolveOperator()
            Assertions.assertEquals("plus", plusPoint?.name)
            Assertions.assertEquals("other", plusPoint?.parameters?.get(0)?.name)
            Assertions.assertEquals("Point", plusPoint?.containingClass?.name)
        }
    }

    fun checkOperatorMultiResolvable(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """
            public class SparseArray<E> {
              private Map<Long, E> map = new HashMap<Long, E>();
              public void set(int key, E value) { map.put(key, value); }
              public void set(long key, E value) { map.put(key, value); }
              public E get(int key) { return map.get(key); }
              public E get(long key) { return map.get(key); }
              public void setSize(long s) {}
              public long getSize() { return map.size(); }
            }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                data class Point(val x: Int, val y: Int) {
                  operator fun inc() = Point(x + 1, y + 1)
                }
                operator fun Point.dec() = Point(x - 1, y - 1)

                fun test(array: SparseArray<String>) {
                  var i = Point(0, 0)

                  i++
                  i--

                  ++i
                  --i

                  array[42L] = "forty"
                  array[42L] += " two"
                  
                  array.size += 42
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            val iPlusPlus = uFile.findElementByTextFromPsi<UPostfixExpression>("i++", strict = false)
                .orFail("cant convert to UPostfixExpression")
            val iPlusPlusResolvedDeclarations = (iPlusPlus as UMultiResolvable).multiResolve()
            val iPlusPlusResolvedDeclarationsStrings = iPlusPlusResolvedDeclarations.map { it.element?.text ?: "<null>" }
            assertContainsElements(
                iPlusPlusResolvedDeclarationsStrings,
                "var i = Point(0, 0)",
                "operator fun inc() = Point(x + 1, y + 1)",
            )

            val iMinusMinus = uFile.findElementByTextFromPsi<UPostfixExpression>("i--", strict = false)
                .orFail("cant convert to UPostfixExpression")
            val iMinusMinusResolvedDeclarations = (iMinusMinus as UMultiResolvable).multiResolve()
            val iMinusMinusResolvedDeclarationsStrings = iMinusMinusResolvedDeclarations.map { it.element?.text ?: "<null>" }
            assertContainsElements(
                iMinusMinusResolvedDeclarationsStrings,
                "var i = Point(0, 0)",
                "operator fun Point.dec() = Point(x - 1, y - 1)",
            )

            val plusPlusI = uFile.findElementByTextFromPsi<UPrefixExpression>("++i", strict = false)
                .orFail("cant convert to UPrefixExpression")
            val plusPlusIResolvedDeclarations = (plusPlusI as UMultiResolvable).multiResolve()
            val plusPlusIResolvedDeclarationsStrings = plusPlusIResolvedDeclarations.map { it.element?.text ?: "<null>" }
            assertContainsElements(
                plusPlusIResolvedDeclarationsStrings,
                "var i = Point(0, 0)",
                "operator fun inc() = Point(x + 1, y + 1)",
            )

            val minusMinusI = uFile.findElementByTextFromPsi<UPrefixExpression>("--i", strict = false)
                .orFail("cant convert to UPrefixExpression")
            val minusMinusIResolvedDeclarations = (minusMinusI as UMultiResolvable).multiResolve()
            val minusMinusIResolvedDeclarationsStrings = minusMinusIResolvedDeclarations.map { it.element?.text ?: "<null>" }
            assertContainsElements(
                minusMinusIResolvedDeclarationsStrings,
                "var i = Point(0, 0)",
                "operator fun Point.dec() = Point(x - 1, y - 1)",
            )

            val aEq = uFile.findElementByTextFromPsi<UBinaryExpression>("array[42L] =", strict = false)
                .orFail("cant convert to UBinaryExpression")
            val aEqResolvedDeclarations = (aEq as UMultiResolvable).multiResolve()
            val aEqResolvedDeclarationsStrings = aEqResolvedDeclarations.map { it.element?.text ?: "<null>" }
            assertContainsElements(
                aEqResolvedDeclarationsStrings,
                "public void set(long key, E value) { map.put(key, value); }",
            )

            val aPlusEq = uFile.findElementByTextFromPsi<UBinaryExpression>("array[42L] +=", strict = false)
                .orFail("cant convert to UBinaryExpression")
            val aPlusEqResolvedDeclarations = (aPlusEq as UMultiResolvable).multiResolve()
            val aPlusEqResolvedDeclarationsStrings = aPlusEqResolvedDeclarations.map { it.element?.text ?: "<null>" }
            assertContainsElements(
                aPlusEqResolvedDeclarationsStrings,
                "public E get(long key) { return map.get(key); }",
                "public void set(long key, E value) { map.put(key, value); }",
            )

            val arraySizePlusEq = uFile.findElementByTextFromPsi<UBinaryExpression>("array.size +=", strict = false)
                .orFail("cant convert to UBinaryExpression")
            val arraySizePlusEqResolvedDeclarations = (arraySizePlusEq as UMultiResolvable).multiResolve()
            val arraySizePlusEqResolvedDeclarationsStrings = arraySizePlusEqResolvedDeclarations.map { it.element?.text ?: "<null>" }
            assertContainsElements(
                arraySizePlusEqResolvedDeclarationsStrings,
                "public long getSize() { return map.size(); }",
                "public void setSize(long s) {}",
            )
        }
    }

    fun checkResolveAnnotationOnSetparam(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt",
            """
                package test.pkg
                
                annotation class Anno(val attr: Int)
                
                class Test {
                  @get:Anno(attr = 42)
                  @setparam:Anno(attr = 21)
                  var prop = 0
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            var cnt = 0
            uFile.accept(
                object : AbstractUastVisitor() {
                    override fun visitMethod(node: UMethod): Boolean {
                        val txt = node.sourcePsi?.text
                        when (node.name) {
                            "getProp" -> {
                                cnt++
                                val anno = node.uAnnotations.single()
                                val resolved = anno.resolve()
                                Assertions.assertNotNull(resolved, txt)
                                Assertions.assertEquals("test.pkg.Anno", resolved!!.qualifiedName)
                            }
                            "setProp" -> {
                                cnt++
                                val param = node.uastParameters.single()
                                val anno = param.uAnnotations.single()
                                val resolved = anno.resolve()
                                Assertions.assertNotNull(resolved, txt)
                                Assertions.assertEquals("test.pkg.Anno", resolved!!.qualifiedName)
                            }
                        }
                        return super.visitMethod(node)
                    }
                }
            )
            Assertions.assertEquals(2, cnt)
        }
    }

    fun checkResolveDataClassSyntheticMember(myFixture: JavaCodeInsightTestFixture, isK2: Boolean) {
        myFixture.configureByText(
            "main.kt",
            """
                data class JustAnotherData(val p: Int)
                
                fun test(d: JustAnotherData): Int {
                  return d.hash<caret>Code()
                }
            """.trimIndent()
        )

        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            val resolved = uCallExpression.resolve()
            val txt = uCallExpression.sourcePsi?.text
            if (isK2) {
                Assertions.assertNotNull(resolved, txt)
                Assertions.assertEquals("hashCode", resolved!!.name, txt)
            } else {
                Assertions.assertNull(resolved, txt)
            }
        }
    }

    fun checkResolveSyntheticJavaPropertyCompoundAccess(myFixture: JavaCodeInsightTestFixture, isK2 : Boolean = true) {
        myFixture.addClass(
            """public class X {
        |int getFoo() { return 42; }
        |void setFoo(int s) {}
        |}""".trimMargin()
        )

        myFixture.configureByText(
            "main.kt", """
                fun box(x : X) {
                  x.foo += 42
                  x.foo++
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val plusEq = uFile.findElementByTextFromPsi<UBinaryExpression>("x.foo +=", strict = false)
                .orFail("cant convert to UBinaryExpression")
            val wholePlusEq = plusEq.resolveOperator()
            Assertions.assertNull(wholePlusEq, "${wholePlusEq?.containingClass?.name}#${wholePlusEq?.name}")
            // `x.foo` from `x.foo += 42`
            val left = (plusEq.leftOperand as? UResolvable)?.resolve() as? PsiMethod
            if (isK2) {
                Assertions.assertEquals("getFoo", left?.name)
            } else {
                Assertions.assertEquals("setFoo", left?.name)
            }

            val plusEqMulti = (plusEq as UMultiResolvable).multiResolve()
            val plusEqMultiStrings = plusEqMulti.map { it.element?.text ?: "<null>" }
            assertContainsElements(
                plusEqMultiStrings,
                "int getFoo() { return 42; }",
                "void setFoo(int s) {}",
            )

            val plusPlus = uFile.findElementByTextFromPsi<UUnaryExpression>("x.foo++", strict = false)
                .orFail("cant convert to UUnaryExpression")
            val wholePlusPlus = plusPlus.resolveOperator()
            Assertions.assertNull(wholePlusPlus, "${wholePlusPlus?.containingClass?.name}#${wholePlusPlus?.name}")
            // `x.foo` from `x.foo++`
            val operand = (plusPlus.operand as? UResolvable)?.resolve() as? PsiMethod
            if (isK2) {
                Assertions.assertEquals("getFoo", operand?.name)
            } else {
                Assertions.assertEquals("setFoo", operand?.name)
            }

            val plusPlusMulti = (plusPlus as UMultiResolvable).multiResolve()
            val plusPlusMultiStrings = plusPlusMulti.map { it.element?.text ?: "<null>" }
            assertContainsElements(
                plusPlusMultiStrings,
                "int getFoo() { return 42; }",
                "void setFoo(int s) {}",
            )
        }
    }

    fun checkResolveKotlinPropertyCompoundAccess(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                data object Value {
                    operator fun inc(): Value {
                        println("Plus!")
                        return this
                    }
                }

                class Test {
                    var prop: Value = Value
                        get() { println("Get!"); return field }
                        set(v) { println("Set!"); field = v }
                }

                fun test() {
                    val t = Test()
                    t.prop++
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            val plusPlus = uFile.findElementByTextFromPsi<UPostfixExpression>("t.prop++", strict = false)
                .orFail("cant convert to UPostfixExpression")
            val plusPlusResolvedDeclarations = (plusPlus as UMultiResolvable).multiResolve()
            val plusPlusResolvedDeclarationsStrings = plusPlusResolvedDeclarations.map { it.element?.text ?: "<null>" }
            assertContainsElements(
                plusPlusResolvedDeclarationsStrings,
                "get() { println(\"Get!\"); return field }",
                "set(v) { println(\"Set!\"); field = v }",
                """
                operator fun inc(): Value {
                        println("Plus!")
                        return this
                    }
                """.trimIndent()
            )
        }
    }

    fun checkResolveSyntheticJavaPropertyAccessor_setter(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """public class X {
        |String getFoo();
        |void setFoo(String s);
        |}""".trimMargin()
        )

        myFixture.configureByText(
            "main.kt", """
                fun box(x : X) {
                  x.foo = "42"
                }
            """.trimIndent()
        )

        runReadAction {
            val visitor = PropertyAccessorVisitor { it.endsWith("foo") || it.endsWith("setFoo") }
            myFixture.file.toUElement()!!.accept(visitor)
            Assertions.assertEquals(2, visitor.resolvedElements.size)
            val nodes = visitor.resolvedElements.keys
            Assertions.assertTrue(nodes.any { it is USimpleNameReferenceExpression })
            // Will create on-the-fly accessor call for Java synthetic property
            Assertions.assertTrue(nodes.any { it is UCallExpression})
            // Both simple name reference (`foo`) and its on-the-fly accessor call are resolved to the same Java synthetic property accessor.
            val resolvedPsiElements = visitor.resolvedElements.values.toSet()
            Assertions.assertEquals(1, resolvedPsiElements.size)
            Assertions.assertEquals("setFoo", (resolvedPsiElements.single() as PsiMethod).name)
        }
    }

    fun checkResolveSyntheticJavaPropertyAccessor_getter(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """public class X {
        |String getFoo();
        |void setFoo(String s);
        |}""".trimMargin()
        )

        myFixture.addClass(
            """public interface I {
        |String getFoo();
        |}""".trimMargin()
        )

        myFixture.configureByText(
            "main.kt", """
                class Y : X(), I {
                }
                fun box(y : Y): Boolean {
                  val yo = y.foo ?: return false
                  return yo == "42"
                }
            """.trimIndent()
        )

        runReadAction {
            val visitor = PropertyAccessorVisitor { it.endsWith("foo") || it.endsWith("getFoo") }
            myFixture.file.toUElement()!!.accept(visitor)
            Assertions.assertEquals(2, visitor.resolvedElements.size)
            val nodes = visitor.resolvedElements.keys
            Assertions.assertTrue(nodes.any { it is USimpleNameReferenceExpression })
            // Will create on-the-fly accessor call for Java synthetic property
            Assertions.assertTrue(nodes.any { it is UCallExpression})
            // Both simple name reference (`foo`) and its on-the-fly accessor call are resolved to the same Java synthetic property accessor.
            val resolvedPsiElements = visitor.resolvedElements.values.toSet()
            Assertions.assertEquals(1, resolvedPsiElements.size)
            Assertions.assertEquals("getFoo", (resolvedPsiElements.single() as PsiMethod).name)
        }
    }

    fun checkResolveKotlinPropertyAccessor(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "Foo.kt", """
                class X {
                  val foo : String
                    get() = "forty two"
                  
                  fun viaAnonymousInner() {
                    val btn = object : Any() {
                      val x = foo
                    }
                  }
                }
            """.trimIndent()
        )

        runReadAction {
            val visitor = PropertyAccessorVisitor { it.endsWith("foo") || it.endsWith("getFoo") }
            myFixture.file.toUElement()!!.accept(visitor)
            Assertions.assertEquals(1, visitor.resolvedElements.size)
            val nodes = visitor.resolvedElements.keys
            Assertions.assertTrue(nodes.all { it is USimpleNameReferenceExpression })
            // Should not create on-the-fly accessor call for Kotlin property
            Assertions.assertTrue(nodes.none { it is UCallExpression})
            val resolvedPsiElements = visitor.resolvedElements.values.toSet()
            Assertions.assertEquals(1, resolvedPsiElements.size)
            Assertions.assertEquals("getFoo", (resolvedPsiElements.single() as PsiMethod).name)
        }
    }

    private class PropertyAccessorVisitor(
        private val nameFilter : (String) -> Boolean
    ) : AbstractUastVisitor() {
        val resolvedElements = mutableMapOf<UElement, PsiElement>()

        override fun visitSimpleNameReferenceExpression(node: USimpleNameReferenceExpression): Boolean {
            val name = node.resolvedName ?: return super.visitSimpleNameReferenceExpression(node)
            if (!nameFilter.invoke(name)) {
                return super.visitSimpleNameReferenceExpression(node)
            }
            node.resolve()?.let { resolvedElements[node] = it }
            return super.visitSimpleNameReferenceExpression(node)
        }

        override fun visitCallExpression(node: UCallExpression): Boolean {
            val name = node.methodName ?: return super.visitCallExpression(node)
            if (!nameFilter.invoke(name)) {
                return super.visitCallExpression(node)
            }
            node.resolve()?.let { resolvedElements[node] = it }
            return super.visitCallExpression(node)
        }
    }

    fun checkResolveKotlinPropertyAccessor_binary(myFixture: JavaCodeInsightTestFixture) {
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "test/pkg/Test.kt", """
                package my.compose.runtime

                fun mutableIntStateOf(initialValue: Int): MutableIntState =
                    throw UnsupportedOperationException("Stub!")

                interface State<T> {
                    val value: T
                }

                interface MutableState<T> : State<T> {
                    override var value: T
                }

                interface IntState : State<Int> {
                    override val value: Int
                        get() = intValue

                    val intValue: Int
                }

                interface MutableIntState : IntState, MutableState<Int> {
                    override var value: Int
                        get() = intValue
                        set(value) { intValue = value }

                    override var intValue: Int
                }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                import my.compose.runtime.mutableIntStateOf

                fun valueAssignment() {
                    val state = mutableIntStateOf(42)
                    val local = state.value
                }
            """.trimIndent()
        )
        try {
            runReadAction {
                val uFile = myFixture.file.toUElement()!!
                var cnt = 0
                uFile.accept(
                    object : AbstractUastVisitor() {
                        override fun visitSimpleNameReferenceExpression(node: USimpleNameReferenceExpression): Boolean {
                            val txt = node.sourcePsi?.text
                            if (txt != "value") {
                                return super.visitSimpleNameReferenceExpression(node)
                            }
                            val resolved = node.resolve() as? PsiMethod
                            Assertions.assertNotNull(resolved)
                            Assertions.assertEquals("getValue", resolved!!.name)
                            Assertions.assertEquals("getValue", node.resolvedName)
                            cnt++
                            return super.visitSimpleNameReferenceExpression(node)
                        }
                    }
                )
                Assertions.assertEquals(1, cnt)
            }
        } finally {
          mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolveBackingField(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Test {
                  var prop: String = "42"
                    get() {
                      return field + "?"
                    }
                    set(value) {
                      field = value + "!"
                    }
                }
            """.trimIndent()
        )

        runReadAction {
            myFixture.file.toUElement()!!.accept(BackingFieldResolveVisitor)
        }
    }

    fun checkResolveBackingFieldInCompanionObject(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Test {
                  companion object {
                    var prop: String = "42"
                      get() {
                        return field + "?"
                      }
                      set(value) {
                        field = value + "!"
                      }
                  }
                }
            """.trimIndent()
        )

        runReadAction {
            myFixture.file.toUElement()!!.accept(BackingFieldResolveVisitor)
        }
    }

    private object BackingFieldResolveVisitor : AbstractUastVisitor() {
        override fun visitSimpleNameReferenceExpression(node: USimpleNameReferenceExpression): Boolean {
            if (node.identifier != "field")
                return super.visitSimpleNameReferenceExpression(node)

            val resolved = node.resolve()
            Assertions.assertNotNull(resolved)
            Assertions.assertEquals("prop", (resolved as PsiField).name)
            Assertions.assertEquals("Test", resolved.containingClass?.name)

            return super.visitSimpleNameReferenceExpression(node)
        }
    }

    fun checkResolveStaticImportFromObject(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                package test.pkg
                
                import test.pkg.Foo.bar
                
                object Foo {
                    fun bar() {}
                }
                
                fun test() {
                    ba<caret>r()
                }
            """.trimIndent()
        )
        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            val bar = uCallExpression.resolve()
                .orFail("cant resolve $uCallExpression")
            Assertions.assertEquals("bar", bar.name)
            Assertions.assertEquals("Foo", bar.containingClass?.name)
        }
    }
    
    fun checkResolveToSubstituteOverride(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                open class Box<T>(
                  open val t: T
                ) {
                  fun foo(): T { return t }
                }
                
                class SubBox(
                  override val t: String
                ) : Box<String>(t)
                
                fun box() {
                  val b = SubBox("hi")
                  b.fo<caret>o()
                }
            """.trimIndent()
        )
        runReadAction {
            val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                .orFail("cant convert to UCallExpression")
            val foo = uCallExpression.resolve()
                .orFail("cant resolve $uCallExpression")
            // NB: the return type is not a substituted type, String, but the original one, T, since it's resolved to
            // the original function Box#foo()T, not a fake overridden one in SubBox.
            Assertions.assertEquals("T", foo.returnType?.canonicalText)
        }
    }

    fun checkResolveEnumEntrySuperType(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
             package test.pkg
             enum class MyEnum(mode: String) {
                ENUM_ENTRY_1("Mode1") {
                    override fun toString(): String {
                        return super.toString()
                    }
                }
            }               
            """.trimIndent()
        )

        runReadAction {
            myFixture.file.toUElement()!!.accept(
                object : AbstractUastVisitor() {
                    override fun visitClass(node: UClass): Boolean {
                        node.uastSuperTypes.forEach(::visitTypeReferenceExpression)
                        return super.visitClass(node)
                    }

                    override fun visitTypeReferenceExpression(node: UTypeReferenceExpression): Boolean {
                        // Without proper parent / containing file chain,
                        // resolve() triggers an exception from [ClsJavaCodeReferenceElementImpl.diagnoseNoFile]
                        val psiClass = (node.type as? PsiClassType)?.resolve()
                        Assertions.assertNotNull(psiClass)
                        // Enum entry ENUM_ENTRY_1 is the only one that has an explicit super type: its containing enum class
                        Assertions.assertEquals("MyEnum", psiClass?.name)
                        return super.visitTypeReferenceExpression(node)
                    }
                }
            )
        }
    }

    fun checkResolveFunInterfaceSamWithValueClassInSignature(myFixture: JavaCodeInsightTestFixture, isK2: Boolean) {
        // Test inspired from https://issuetracker.google.com/314048176
        myFixture.configureByText(
            "main.kt", """
                @JvmInline
                value class MyValue(val p: Int)

                fun interface FunInterface {
                  fun sam(): MyValue
                }

                fun itfConsumer(itf: FunInterface) {
                  itf.sam().p
                }

                fun test() {
                  itfConsumer {
                    MyValue(42)
                  }
                }
            """.trimIndent()
        )

        runReadAction {
            myFixture.file.toUElement()!!.accept(
                object : AbstractUastVisitor() {
                    private fun PsiModifierListOwner.isAbstract(): Boolean =
                        modifierList?.hasModifierProperty(PsiModifier.ABSTRACT) == true ||
                                hasModifierProperty(PsiModifier.ABSTRACT)

                    override fun visitLambdaExpression(node: ULambdaExpression): Boolean {
                        val superClass = (node.functionalInterfaceType as? PsiClassReferenceType)?.resolve()
                        Assertions.assertNotNull(superClass)
                        val superMethod = superClass!!.methods.singleOrNull { it.isAbstract() }
                        if (isK2) {
                            // SLC does not model a member with `value` class in its signature
                            Assertions.assertNull(superMethod)
                        } else {
                            Assertions.assertNotNull(superMethod)
                        }

                        val superUClass = superClass.toUElementOfType<UClass>()
                        Assertions.assertNotNull(superUClass)
                        val superUMethod = superUClass!!.methods.singleOrNull { it.isAbstract() }
                        Assertions.assertNotNull(superUMethod)
                        if (isK2) {
                            // In K2 UAST, we'll see a fake [UMethod].
                            Assertions.assertTrue(superUMethod!!.javaPsi is UastFakeLightMethodBase)
                        } else {
                            // In K1 UAST, we'll see a [UMethod] that uses the ULC element.
                            Assertions.assertEquals(superMethod, superUMethod!!.javaPsi)
                        }

                        return super.visitLambdaExpression(node)
                    }
                }
            )
        }
    }

    fun checkLambdaInvoke(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                val lambda = {}

                fun box() {
                  lambda()
                  lambda.invoke()

                  val lambda_local = {}
                  lambda_local()
                  lambda_local.invoke()
                }
            """.trimIndent()
        )

        runReadAction {
            myFixture.file.toUElement()!!.accept(
                object : AbstractUastVisitor() {
                    override fun visitCallExpression(node: UCallExpression): Boolean {
                        val resolved = node.resolve()
                        Assertions.assertNotNull(resolved)
                        Assertions.assertEquals(OperatorNameConventions.INVOKE.identifier, resolved!!.name)

                        val receiver = node.receiver
                        Assertions.assertNotNull(receiver)
                        val resolvedReceiverName = (node.receiver as? UReferenceExpression)?.resolvedName
                        Assertions.assertNotNull(resolvedReceiverName)
                        Assertions.assertTrue(
                            resolvedReceiverName!!.startsWith("lambda") ||
                                    resolvedReceiverName.startsWith("getLambda")
                        )

                        return super.visitCallExpression(node)
                    }
                }
            )
        }
    }

    fun checkIsMethodCallCanBeOneOfInvoke(myFixture: JavaCodeInsightTestFixture) {
        @Language("kotlin")
        val mainCode = """               
                operator fun Int.invoke() {}
                
                fun call() {
                   val foo = 1
                   foo()
                }
            """.trimIndent()
        myFixture.configureByText("main.kt", mainCode)
        runReadAction {
            myFixture.checkIsMethodNameCanBeOneOf(listOf("invoke"))
        }
    }

    fun checkIsMethodCallCanBeOneOfRegularMethod(myFixture: JavaCodeInsightTestFixture) {
        @Language("kotlin")
        val mainCode = """               
                fun foo(){}
                
                fun call() {
                   foo()
                }
            """.trimIndent()
        myFixture.configureByText("main.kt", mainCode)
        runReadAction {
            myFixture.checkIsMethodNameCanBeOneOf(listOf("foo"))
        }
    }

    fun checkIsMethodCallCanBeOneOfConstructor(myFixture: JavaCodeInsightTestFixture) {
        @Language("kotlin")
        val mainCode = """               
                class Foo
                
                fun call() {
                   Foo()
                }
            """.trimIndent()
        myFixture.configureByText("main.kt", mainCode)
        runReadAction {
            myFixture.checkIsMethodNameCanBeOneOf(listOf("<init>"))
        }
    }

    fun checkIsMethodCallCanBeOneOfImportAliased(myFixture: JavaCodeInsightTestFixture) {
        @Language("kotlin")
        val mainCode = """
                import kotlin.collections.listOf as lst
                fun call() {
                   lst(1)
                }
            """.trimIndent()
        myFixture.configureByText("main.kt", mainCode)
        runReadAction {
            myFixture.checkIsMethodNameCanBeOneOf(listOf("listOf"))
        }
    }

    private fun JavaCodeInsightTestFixture.checkIsMethodNameCanBeOneOf(names: Collection<String>) {
        var call: UCallExpression? = null
        val uFile = file.toUElement() as KotlinUFile
        uFile.accept(
            object : AbstractUastVisitor() {
                override fun visitCallExpression(node: UCallExpression): Boolean {
                    if (call != null) {
                        error("Only a single call should be present in the test")
                    }
                    call = node
                    return super.visitCallExpression(node)
                }
            }
        )
        check(call != null) {
            "Call should be present in the test"
        }
        Assertions.assertTrue(call is KotlinUFunctionCallExpression)
        val ktCall = call as KotlinUFunctionCallExpression
        Assertions.assertTrue(ktCall.isMethodNameOneOf(names), "expected method name to be one of ${names}")
    }

    fun checkParentOfParameterOfCatchClause(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                try {
                } catch (exception : Exception) {
                  println(exception)
                }
            """.trimIndent()
        )

        runReadAction {
            myFixture.file.toUElement()!!.accept(object : AbstractUastVisitor() {
                private var catchClause: UCatchClause? = null

                override fun visitCatchClause(node: UCatchClause): Boolean {
                    catchClause = node
                    return super.visitCatchClause(node)
                }

                override fun visitSimpleNameReferenceExpression(node: USimpleNameReferenceExpression): Boolean {
                    val resolved = node.resolve()?.toUElement()
                    Assertions.assertTrue(resolved?.uastParent is UCatchClause)
                    Assertions.assertEquals(catchClause, resolved)
                    return super.visitSimpleNameReferenceExpression(node)
                }
            })
        }
    }

    fun checkCompanionConstantAsVarargAnnotationValue(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                package test.pkg

                @Retention(AnnotationRetention.SOURCE)
                @Target(AnnotationTarget.ANNOTATION_CLASS)
                annotation class MyIntDef(
                  vararg val value: Int = [],
                  val flag: Boolean = false,
                )

                class RemoteAuthClient internal constructor(
                  private val packageName: String,
                ) {
                  companion object {
                    const val NO_ERROR: Int = -1
                    const val ERROR_UNSUPPORTED: Int = 0
                    const val ERROR_PHONE_UNAVAILABLE: Int = 1

                    @MyIntDef(NO_ERROR, ERROR_UNSUPPORTED, ERROR_PHONE_UNAVAILABLE)
                    @Retention(AnnotationRetention.SOURCE)
                    annotation class ErrorCode
                  }
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElementOfType<UFile>()!!
            val remote = uFile.classes.find { it.name == "RemoteAuthClient" }
                .orFail("cant find RemoteAuthClient")
            // RemoteAuthClient -> .Companion -> .ErrorCode
            val errorCode = remote.innerClasses.single().innerClasses.single()
            val metaAnnotation = errorCode.uAnnotations.find { it.qualifiedName?.endsWith("MyIntDef") == true }
                .orFail("cant find @MyIntDef annotation")
            // NO_ERROR, ERROR_UNSUPPORTED, ERROR_PHONE_UNAVAILABLE
            val varargs = metaAnnotation.attributeValues.single().expression as UCallExpression
            for (value in varargs.valueArguments) {
                Assertions.assertTrue(value is USimpleNameReferenceExpression)
                val resolved = (value as USimpleNameReferenceExpression).resolve()
                Assertions.assertEquals(remote.javaPsi, (resolved as PsiField).containingClass)
            }
        }
    }

    fun checkResolveThisExpression(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Foo {
                  fun myMethod() = 42
                  
                  fun test() {
                    this.myMethod()
                  }
                }
                
                fun Foo.ext() = this.myMethod()
                
                val Foo.ext: Int
                    get() = this.myMethod()
            """.trimIndent()
        )

        runReadAction {
            myFixture.file.toUElement()!!.accept(
                object : AbstractUastVisitor() {
                    var currentMethod: String? = null

                    override fun visitMethod(node: UMethod): Boolean {
                        currentMethod = node.name

                        return super.visitMethod(node)
                    }

                    override fun afterVisitMethod(node: UMethod) {
                        currentMethod = null

                        super.afterVisitMethod(node)
                    }

                    override fun visitThisExpression(node: UThisExpression): Boolean {
                        val resolved = node.resolve()
                        Assertions.assertNotNull(resolved)

                        if (currentMethod == "ext" || currentMethod == "getExt") {
                            Assertions.assertTrue(resolved is PsiParameter)
                            Assertions.assertEquals("\$this\$ext", (resolved as PsiParameter).name)
                            Assertions.assertEquals("Foo", resolved.type.canonicalText)
                        } else {
                            Assertions.assertTrue(resolved is PsiClass)
                            Assertions.assertEquals("Foo", (resolved as PsiClass).name)
                        }

                        return super.visitThisExpression(node)
                    }
                }
            )
        }
    }

    fun checkResolveThisExpressionAsLambdaReceiver(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                package some
                
                interface MyCoroutineScope
                
                suspend fun <R> coroutineScope(block: MyCoroutineScope.() -> R): R = TODO()
                
                class Foo {
                  val list = listOf(1)

                  fun myMethod() {}

                  fun consumeScope(scope: MyCoroutineScope) {}

                  suspend fun testClassProperty() = coroutineScope outer@{ // this: MyCoroutineScope
                    list.isEmpty()
                    this@Foo.list.isEmpty()

                    list.apply { // this: List
                      this@apply.isEmpty()
                      this.isEmpty() // same as above, just no label

                      consumeScope(this@outer)
                    }

                    myMethod()
                    this@Foo.myMethod()

                    consumeScope(this@outer)
                    consumeScope(this) // same as above, just no label
                  }
                }
            """.trimIndent()
        )

        runReadAction {
            val callables = setOf("TODO", "listOf", "coroutineScope", "isEmpty", "apply", "myMethod", "consumeScope")
            myFixture.file.toUElement()!!.accept(
                object : AbstractUastVisitor() {
                    override fun visitCallExpression(node: UCallExpression): Boolean {
                        val resolved = node.resolve()
                        Assertions.assertNotNull(resolved)
                        Assertions.assertTrue(resolved!!.name in callables)

                        return super.visitCallExpression(node)
                    }

                    var lastThis: PsiParameter? = null

                    override fun visitThisExpression(node: UThisExpression): Boolean {
                        val resolved = node.resolve()
                        Assertions.assertNotNull(resolved)

                        val text = node.sourcePsi?.text ?: "not this?"
                        if (text.contains("@Foo")) {
                            // this@Foo
                            Assertions.assertTrue(resolved is PsiClass)
                            Assertions.assertEquals("Foo", (resolved as PsiClass).name)
                        } else {
                            // this@apply, this, this@outer
                            Assertions.assertTrue(resolved is PsiParameter)
                            Assertions.assertEquals("<this>", (resolved as PsiParameter).name)

                            when (text) {
                                "this" -> {
                                    // `this` is deliberately tested always *after* labeled `this`
                                    Assertions.assertEquals(lastThis!!.type.canonicalText, resolved.type.canonicalText)
                                }
                                "this@apply" -> {
                                    Assertions.assertEquals(
                                        "java.util.List<? extends java.lang.Integer>",
                                        resolved.type.canonicalText
                                    )
                                }
                                "this@outer" -> {
                                    Assertions.assertEquals("some.MyCoroutineScope", resolved.type.canonicalText)
                                }
                                else -> error("unexpected UThisExpression: $text")
                            }

                            lastThis = resolved
                        }

                        return super.visitThisExpression(node)
                    }
                }
            )
        }
    }

    fun checkResolveThisExpressionForExtensionFunctionType(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "test.kt",
            """
                fun foo(p: Any.(Any) -> Any) { }
                
                class Hello {
                  fun test() {
                    val a = Any()
                    a.apply {
                      this // 0
                    }
                    a.apply a@ {
                      this // 1
                      this@a // 2
                      this@Hello // 3
                    }
                    a.let {
                      this // 4
                    }
                    foo {
                      this // 5
                    }
                    foo b@ {
                      this // 6
                      this@b // 7
                      this@Hello // 8
                    }
                    foo { thing ->
                      this // 9
                    }
                    foo c@ { thing ->
                      this // 10
                      this@c // 11
                      this@Hello // 12
                    }
                    foo { it ->
                      this // 13
                    }
                    foo d@ { it ->
                      this // 14
                      this@d // 15
                      this@Hello // 16
                    }
                  }
                }
            """.trimIndent()
        )
        runReadAction {
            val resolved = mutableListOf<UElement>()
            myFixture.file.toUElement()!!.accept(
                object : AbstractUastVisitor() {
                    override fun visitThisExpression(node: UThisExpression): Boolean {
                        val r = node.resolve()
                        Assertions.assertNotNull(r)
                        resolved.add(r!!.toUElement()!!)
                        return super.visitThisExpression(node)
                    }
                }
            )

            fun isUParameterNamedThis(element: UElement) =
                element is UParameter && element.name == LAMBDA_THIS_PARAMETER_NAME

            fun isUClassNamedHello(element: UElement) =
                element is UClass && element.name == "Hello"

            Assertions.assertTrue(isUParameterNamedThis(resolved[0]))
            Assertions.assertTrue(isUParameterNamedThis(resolved[1]))
            Assertions.assertTrue(isUParameterNamedThis(resolved[2]))
            Assertions.assertTrue(isUClassNamedHello(resolved[3]))
            Assertions.assertTrue(isUClassNamedHello(resolved[4]))
            Assertions.assertTrue(isUParameterNamedThis(resolved[5]))
            Assertions.assertTrue(isUParameterNamedThis(resolved[6]))
            Assertions.assertTrue(isUParameterNamedThis(resolved[7]))
            Assertions.assertTrue(isUClassNamedHello(resolved[8]))
            Assertions.assertTrue(isUParameterNamedThis(resolved[9]))
            Assertions.assertTrue(isUParameterNamedThis(resolved[10]))
            Assertions.assertTrue(isUParameterNamedThis(resolved[11]))
            Assertions.assertTrue(isUClassNamedHello(resolved[12]))
            Assertions.assertTrue(isUParameterNamedThis(resolved[13]))
            Assertions.assertTrue(isUParameterNamedThis(resolved[14]))
            Assertions.assertTrue(isUParameterNamedThis(resolved[15]))
            Assertions.assertTrue(isUClassNamedHello(resolved[16]))
        }
    }

    fun checkResolvePropertiesInCompanionObjectFromBinaryDependency(myFixture: JavaCodeInsightTestFixture) {
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "dependency.kt", """
                package some

                interface Flag<T>

                class Dependency {
                  companion object {
                    @JvmField val JVM_FIELD_FLAG: Flag<*> = TODO()
                    @JvmStatic val JVM_STATIC_FLAG: Flag<*> = TODO()
                    val VAL_FLAG: Flag<*> = TODO()
                    var varFlag: Flag<*> = TODO()
                  }
                }
                
                class OtherDependency {
                  companion object Named {
                      @JvmField val JVM_FIELD_FLAG: Flag<*> = TODO()
                      @JvmStatic val JVM_STATIC_FLAG: Flag<*> = TODO()
                      val VAL_FLAG: Flag<*> = TODO()
                      var varFlag: Flag<*> = TODO()
                  }
                }
                
                object DependencyObject {
                  val VAL_FLAG: Flag<*> = TODO()
                  var varFlag: Flag<*> = TODO()
                }

                val DEPENDENCY_TOP_LEVEL_VAL_FLAG: Flag<*> = TODO()
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                package some

                private fun consumeFlag(p: Flag<*>) {
                  println(p)
                }

                fun test() {
                  consumeFlag(Dependency.JVM_FIELD_FLAG)
                  consumeFlag(Dependency.JVM_STATIC_FLAG)
                  consumeFlag(Dependency.VAL_FLAG)
                  consumeFlag(Dependency.varFlag)
                  consumeFlag(OtherDependency.JVM_FIELD_FLAG)
                  consumeFlag(OtherDependency.JVM_STATIC_FLAG)
                  consumeFlag(OtherDependency.VAL_FLAG)
                  consumeFlag(OtherDependency.varFlag)
                  consumeFlag(DependencyObject.VAL_FLAG)
                  consumeFlag(DependencyObject.varFlag)
                  consumeFlag(DEPENDENCY_TOP_LEVEL_VAL_FLAG)
                }
            """.trimIndent()
        )

        try {
            runReadAction {
                val expectedMembers = buildList {
                    add(ExpectedResolvedMember("JVM_FIELD_FLAG", "Dependency", isField = true))
                    add(ExpectedResolvedMember("getJVM_STATIC_FLAG", "Companion"))
                    add(ExpectedResolvedMember("getVAL_FLAG", "Companion"))
                    add(ExpectedResolvedMember("getVarFlag", "Companion"))
                    add(ExpectedResolvedMember("JVM_FIELD_FLAG", "OtherDependency", isField = true))
                    add(ExpectedResolvedMember("getJVM_STATIC_FLAG", "Named"))
                    add(ExpectedResolvedMember("getVAL_FLAG", "Named"))
                    add(ExpectedResolvedMember("getVarFlag", "Named"))
                    add(ExpectedResolvedMember("getVAL_FLAG", "DependencyObject"))
                    add(ExpectedResolvedMember("getVarFlag", "DependencyObject"))
                    add(ExpectedResolvedMember("getDEPENDENCY_TOP_LEVEL_VAL_FLAG", "DependencyKt"))
                }

                myFixture.file.toUElement()!!.accept(
                    PropertyFromBinaryDependencyVisitor(expectedMembers)
                )
            }
        } finally {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolvePropertiesInInnerClass(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                package some

                interface Flag<T>

                class Outer {
                  val VAL_FLAG: Flag<*> = TODO()
                  var varFlag: Flag<*> = TODO()

                  inner class Inner {
                    val VAL_FLAG: Flag<*> = TODO()
                    var varFlag: Flag<*> = TODO()
                  }
                  
                  object O {
                    val VAL_FLAG: Flag<*> = TODO()
                    var varFlag: Flag<*> = TODO()
                  }
                }

                private fun consumeFlag(p: Flag<*>) {
                  println(p)
                }

                fun test() {
                  val o = Outer()
                  consumeFlag(o.VAL_FLAG)
                  consumeFlag(o.varFlag)
                  val i = o.Inner()
                  consumeFlag(i.VAL_FLAG)
                  consumeFlag(i.varFlag)
                  consumeFlag(Outer.O.VAL_FLAG)
                  consumeFlag(Outer.O.varFlag)
                }
            """.trimIndent()
        )

        runReadAction {
            val expectedMembers = buildList {
                for (className in listOf("Outer", "Inner", "O")) {
                    add(ExpectedResolvedMember("getVAL_FLAG", className))
                    add(ExpectedResolvedMember("getVarFlag", className))
                }
            }

            myFixture.file.toUElement()!!.accept(
                PropertyFromBinaryDependencyVisitor(expectedMembers)
            )
        }
    }

    fun checkResolvePropertiesInInnerClassFromBinaryDependency(myFixture: JavaCodeInsightTestFixture) {
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "dependency.kt", """
                package some

                interface Flag<T>

                class Outer {
                  val VAL_FLAG: Flag<*> = TODO()
                  var varFlag: Flag<*> = TODO()

                  inner class Inner {
                    val VAL_FLAG: Flag<*> = TODO()
                    var varFlag: Flag<*> = TODO()
                  }
                  
                  object O {
                    val VAL_FLAG: Flag<*> = TODO()
                    var varFlag: Flag<*> = TODO()
                  }
                }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                package some

                private fun consumeFlag(p: Flag<*>) {
                  println(p)
                }

                fun test() {
                  val o = Outer()
                  consumeFlag(o.VAL_FLAG)
                  consumeFlag(o.varFlag)
                  val i = o.Inner()
                  consumeFlag(i.VAL_FLAG)
                  consumeFlag(i.varFlag)
                  consumeFlag(Outer.O.VAL_FLAG)
                  consumeFlag(Outer.O.varFlag)
                }
            """.trimIndent()
        )

        try {
            runReadAction {
                val expectedMembers = buildList {
                    for (className in listOf("Outer", "Inner", "O")) {
                        add(ExpectedResolvedMember("getVAL_FLAG", className))
                        add(ExpectedResolvedMember("getVarFlag", className))
                }
                }

                myFixture.file.toUElement()!!.accept(
                    PropertyFromBinaryDependencyVisitor(expectedMembers)
                )
            }
        } finally {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    private data class ExpectedResolvedMember(
        val name: String,
        val containingClassName: String,
        val isField: Boolean = false,
    )

    private class PropertyFromBinaryDependencyVisitor(
        val expectedMembers: List<ExpectedResolvedMember>,
    ) : AbstractUastVisitor() {
        var count = 0

        override fun visitCallExpression(node: UCallExpression): Boolean {
            val arg = node.valueArguments.singleOrNull()
                ?: return super.visitCallExpression(node)
            if (arg.sourcePsi?.text == "p") {
                // Test call-sites of `consumeFlag`, not `consumeFlag` itself.
                return super.visitCallExpression(node)
            }

            val selector = when (arg) {
                is UQualifiedReferenceExpression -> arg.selector
                is UParenthesizedExpression -> arg.expression
                else -> arg
            } as USimpleNameReferenceExpression
            val resolved = selector.resolve()
            Assertions.assertNotNull(resolved, node.asRenderString())
            val expectedMember = expectedMembers[count]
            if (expectedMember.isField) {
                Assertions.assertTrue(resolved is PsiField, "Expected PsiField but got $resolved")
                Assertions.assertEquals(expectedMember.name, (resolved as PsiField).name)
                Assertions.assertEquals(expectedMember.containingClassName, resolved.containingClass?.name)
            } else {
                Assertions.assertTrue(resolved is PsiMethod, "Expected PsiMethod but got $resolved")
                Assertions.assertEquals(expectedMember.name, (resolved as PsiMethod).name)
                Assertions.assertEquals(expectedMember.containingClassName, resolved.containingClass?.name)
            }
            count++

            return super.visitCallExpression(node)
        }

        override fun afterVisitFile(node: UFile) {
            Assertions.assertEquals(expectedMembers.size, count)

            super.afterVisitFile(node)
        }
    }

    fun checkResolveConstructorCallFromLibrary(myFixture: JavaCodeInsightTestFixture) {
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "Test.kt", """
                package test.pkg

                open class Test(
                    val p: String
                )
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                import test.pkg.Test
                
                object : Test("hi")
            """.trimIndent()
        )

        try {
            runReadAction {
                val uFile = myFixture.file.toUElementOfType<UFile>()!!
                uFile.accept(object : AbstractUastVisitor() {
                    override fun visitCallExpression(node: UCallExpression): Boolean {
                        val resolved = node.resolve()
                        Assertions.assertNotNull(resolved)

                        Assertions.assertTrue(resolved!!.isConstructor)
                        val containingClass = resolved.containingClass
                        Assertions.assertEquals("Test", containingClass?.name)

                        return super.visitCallExpression(node)
                    }
                })
            }
        } finally {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolveAnnotationConstructorCallFromLibrary(myFixture: JavaCodeInsightTestFixture) {
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "Anno.kt", """
                package test.pkg

                annotation class Anno(
                    val p: String
                )
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                import test.pkg.Anno
                
                @Anno("hi")
                class Test
            """.trimIndent()
        )

        try {
            runReadAction {
                val uFile = myFixture.file.toUElementOfType<UFile>()!!
                uFile.accept(object : AbstractUastVisitor() {
                    override fun visitAnnotation(node: UAnnotation): Boolean {
                        val resolved = node.resolve()
                        Assertions.assertNotNull(resolved)

                        Assertions.assertEquals("Anno", resolved!!.name)
                        return super.visitAnnotation(node)
                    }
                })
            }
        } finally {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolveTopLevelInlineReifiedFromLibrary(myFixture: JavaCodeInsightTestFixture, withJvmName: Boolean) {
        val anno = if (withJvmName) "@file:JvmName(\"Mocking\")" else ""
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "Mocking.kt", """
                $anno
                package test

                inline fun <reified T : Any> mock(): T = TODO()

                object Mock {
                  inline fun <reified T : Any> mock(): T = TODO()
                }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                import test.Mock
                import test.mock as tMock

                class MyClass

                fun test(): Boolean {
                  val instance1 = Mock.mock<MyClass>()
                  val instance2 = tMock<MyClass>()
                  return instance1 == instance2
                }
            """.trimIndent()
        )

        try {
            runReadAction {
                val uFile = myFixture.file.toUElementOfType<UFile>()!!
                uFile.accept(object : AbstractUastVisitor() {
                    var first: Boolean = true

                    override fun visitCallExpression(node: UCallExpression): Boolean {
                        val resolved = node.resolve()
                        Assertions.assertNotNull(resolved)
                        Assertions.assertEquals("mock", resolved!!.name)
                        if (first) {
                            Assertions.assertEquals("Mock", resolved.containingClass?.name)
                            Assertions.assertFalse(resolved.hasModifier(JvmModifier.STATIC))
                            first = false
                        } else {
                            Assertions.assertEquals(
                                if (withJvmName) "Mocking" else "MockingKt",
                                resolved.containingClass?.name
                            )
                            Assertions.assertTrue(resolved.hasModifier(JvmModifier.STATIC))
                        }
                        Assertions.assertNotNull(resolved.returnType)
                        Assertions.assertEquals("MyClass", resolved.returnType!!.canonicalText)

                        Assertions.assertEquals(1, resolved.typeParameters.size)
                        val typeParam = resolved.typeParameters.single()
                        Assertions.assertEquals("T", typeParam.name)

                        return super.visitCallExpression(node)
                    }
                })
            }
        } finally {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolveTopLevelInlineReifiedFromLibrary_recursiveTypeParameter(myFixture: JavaCodeInsightTestFixture, isK2: Boolean) {
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "Mocking.kt", """
                package test

                inline fun <reified T : Any> mock(): T = TODO()
            """.trimIndent()
        )
        myFixture.addClass(
            """
                package my.logger;

                public interface LoggingApi<API extends LoggingApi<API>> {
                }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                import my.logger.LoggingApi
                import test.mock

                fun test() {
                  abstract class CustomLoggingApi : LoggingApi<CustomLoggingApi>
                  val logger: CustomLoggingApi = mock()
                }
            """.trimIndent()
        )

        try {
            runReadAction {
                val uFile = myFixture.file.toUElementOfType<UFile>()!!
                uFile.accept(object : AbstractUastVisitor() {
                    override fun visitCallExpression(node: UCallExpression): Boolean {
                        val resolved = node.resolve()
                        Assertions.assertNotNull(resolved)
                        Assertions.assertEquals("mock", resolved!!.name)
                        Assertions.assertNotNull(resolved.returnType)
                        val expected =
                            if (isK2)
                                "CustomLoggingApi"
                            else
                                "<ErrorType>"
                        Assertions.assertEquals(expected, resolved.returnType!!.canonicalText)

                        Assertions.assertEquals(1, resolved.typeParameters.size)
                        val typeParam = resolved.typeParameters.single()
                        Assertions.assertEquals("T", typeParam.name)

                        return super.visitCallExpression(node)
                    }
                })
            }
        } finally {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolveTopLevelInlineReifiedFromLibrary_errorTypeArgument(myFixture: JavaCodeInsightTestFixture) {
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "Mocking.kt", """
                package test

                inline fun <reified T : Any> mock(): T = TODO()
                inline fun <T : Any> nonReifiedMock(): T = TODO()
            """.trimIndent()
        )
        myFixture.addClass(
            """
                package pkg;

                public class Foo {
                  public static class A {}
                  public static class B {}

                  public void takeA(A a) {}
                  public void overloaded(A a) {}
                  public void overloaded(B b) {}
                  public void takeMissing(MissingType m) {}
                }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                import pkg.Foo
                import test.mock
                import test.nonReifiedMock

                fun test(foo: Foo) {
                  foo.takeA(mock())
                  foo.unresolvedMethod(mock())
                  foo.overloaded(mock())
                  foo.takeMissing(mock())
                  val unconstrained = mock()

                  foo.takeA(nonReifiedMock())
                  foo.unresolvedMethod(nonReifiedMock())
                  foo.overloaded(nonReifiedMock())
                  foo.takeMissing(nonReifiedMock())
                  val unconstrainedNonReified = nonReifiedMock()
                }
            """.trimIndent()
        )

        try {
            runReadAction {
                val uFile = myFixture.file.toUElementOfType<UFile>()!!
                val observed = mutableListOf<Pair<String, String?>>()
                val observedNonReified = mutableListOf<Pair<String, String?>>()
                uFile.accept(object : AbstractUastVisitor() {
                    override fun visitCallExpression(node: UCallExpression): Boolean {
                        if (node.methodName == "mock" || node.methodName == "nonReifiedMock") {
                            val resolved = node.resolve()
                            Assertions.assertNotNull(resolved)
                            Assertions.assertEquals(node.methodName, resolved!!.name)
                            val parentCall =
                                (node.uastParent as? UCallExpression)?.methodIdentifier?.name ?: "unconstrained"
                            val target = if (node.methodName == "mock") observed else observedNonReified
                            target.add(parentCall to resolved.returnType?.canonicalText)
                        }
                        return super.visitCallExpression(node)
                    }
                })

                Assertions.assertEquals(
                    listOf(
                        "takeA" to "pkg.Foo.A",
                        "unresolvedMethod" to "T",
                        "overloaded" to "T",
                        "takeMissing" to "T",
                        "unconstrained" to "T",
                    ),
                    observed)
                Assertions.assertEquals(
                    listOf(
                        "takeA" to "T",
                        "unresolvedMethod" to "T",
                        "overloaded" to "T",
                        "takeMissing" to "T",
                        "unconstrained" to "T",
                    ),
                    observedNonReified)
            }
        } finally {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolveTopLevelInlineInFacadeFromLibrary(myFixture: JavaCodeInsightTestFixture, isK2: Boolean) {
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "MyStringJVM.kt", """
                @file:kotlin.jvm.JvmMultifileClass
                @file:kotlin.jvm.JvmName("MyStringsKt")

                package test.pkg

                annotation class MyAnnotation(
                  val myAttr: String = "defaultValue",
                )

                @MyAnnotation
                inline fun <T> T.belongsToClassPart(): String = TODO()

                @MyAnnotation("myAttrValue")
                inline fun <reified T : Any> T.needFake(): String = TODO()
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                import java.util.function.Consumer
                import test.pkg.belongsToClassPart
                import test.pkg.needFake

                fun test() {
                  Any().belongsToClassPart()
                  Any().needFake()
                  Consumer(Any::needFake)
                }
            """.trimIndent()
        )

        try {
            runReadAction {
                val uFile = myFixture.file.toUElementOfType<UFile>()!!
                uFile.accept(object : AbstractUastVisitor() {
                    override fun visitImportStatement(node: UImportStatement): Boolean {
                        val txt = node.sourcePsi?.text
                        val resolved = node.resolve()
                        Assertions.assertNotNull(resolved, txt)
                        return super.visitImportStatement(node)
                    }

                    override fun visitCallExpression(node: UCallExpression): Boolean {
                        if (node.isConstructorCall()) {
                            // Like Any()
                            return super.visitCallExpression(node)
                        }
                        val txt = node.sourcePsi?.text
                        val resolved = node.resolve()
                        Assertions.assertNotNull(resolved, txt)

                        val containingClass = resolved!!.containingClass
                        val expectedName =
                            if (isK2) "MyStringsKt" // multi-file facade
                            else "MyStringsKt__MyStringJVMKt" // multi-file class part
                        Assertions.assertEquals(expectedName, containingClass?.name, txt)

                        Assertions.assertEquals(1, resolved.parameterList.parametersCount, txt)
                        val rcv = resolved.parameterList.parameters.single()
                        val rcvType = if (!isK2 && resolved.name == "needFake") "java.lang.Object" else "T"
                        Assertions.assertEquals(rcvType, rcv.type.canonicalText, txt)

                        Assertions.assertEquals(2, resolved.annotations.size, txt)
                        Assertions.assertTrue(resolved.hasAnnotation("test.pkg.MyAnnotation"), txt)
                        val anno = resolved.annotations.find { it.qualifiedName == "test.pkg.MyAnnotation" }
                        val attrVal = anno?.findAttributeValue("myAttr")
                        val expected = if (resolved.name == "needFake") "myAttrValue" else "defaultValue"
                        Assertions.assertEquals(expected, (attrVal as? PsiLiteral)?.value, txt)

                        return super.visitCallExpression(node)
                    }

                    override fun visitCallableReferenceExpression(node: UCallableReferenceExpression): Boolean {
                        val txt = node.sourcePsi?.text
                        val resolved = node.resolve() as? PsiMethod
                        Assertions.assertNotNull(resolved, txt)

                        val containingClass = resolved!!.containingClass
                        val expectedName =
                            if (isK2) "MyStringsKt" // multi-file facade
                            else "MyStringsKt__MyStringJVMKt" // multi-file class part
                        Assertions.assertEquals(expectedName, containingClass?.name, txt)

                        return super.visitCallableReferenceExpression(node)
                    }
                })
            }
        } finally {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolveTopLevelInlineReifiedPropertyFromLibrary(myFixture: JavaCodeInsightTestFixture, isK2: Boolean) {
        val propertyNames = setOf("reifiedVal", "reifiedVar", "reified var", "nonReifiedVal", "nonReifiedVar", "non reified var")

        fun getterName(name: String): String = "get" + name.replaceFirstChar { it.uppercase() }
        fun setterName(name: String): String = "set" + name.replaceFirstChar { it.uppercase() }

        val mockLibraryFacility = myFixture.configureLibraryByText(
            "ReifiedProp.kt", """
                package test.pkg

                inline val <reified T : Any> T.reifiedVal: String
                    get() = "test"

                inline var <reified T : Any> T.reifiedVar: String
                    get() = "test"
                    set(value) {}

                inline var <reified T : Any> T.`reified var`: String
                    get() = "test"
                    set(value) {}

                inline val <T : Any> T.nonReifiedVal: String
                    get() = "test"

                inline var <T : Any> T.nonReifiedVar: String
                    get() = "test"
                    set(value) {}

                inline var <T : Any> T.`non reified var`: String
                    get() = "test"
                    set(value) {}
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                import test.pkg.reifiedVal
                import test.pkg.reifiedVar
                import test.pkg.`reified var`
                import test.pkg.nonReifiedVal
                import test.pkg.nonReifiedVar
                import test.pkg.`non reified var`

                fun test() {
                    val propVal = Any().reifiedVal
                    val ref = Any::reifiedVal
                    Any().reifiedVar = "new"
                    val reifiedVarPropVal = Any().`reified var`
                    val refReifiedVar = Any::`reified var`
                    Any().`reified var` = "new"
                    val nonReifiedPropVal = Any().nonReifiedVal
                    val refNonReified = Any::nonReifiedVal
                    Any().nonReifiedVar = "new"
                    val nonReifiedEscapedVar = Any().`non reified var`
                    val refNonReifiedEscapedVar = Any::`non reified var`
                    Any().`non reified var` = "new"
                }
            """.trimIndent()
        )

        try {
            runReadAction {
                val uFile = myFixture.file.toUElementOfType<UFile>()!!
                uFile.accept(object : AbstractUastVisitor() {
                    override fun visitBinaryExpression(node: UBinaryExpression): Boolean {
                        if (node.operator == UastBinaryOperator.ASSIGN) {
                            val txt = node.sourcePsi?.text
                            val resolved = node.resolveOperator()
                            Assertions.assertNotNull(resolved, txt)

                            val containingClass = resolved!!.containingClass
                            val expectedName = "ReifiedPropKt"
                            Assertions.assertEquals(expectedName, containingClass?.name, txt)

                            val propName = (node.leftOperand as? UQualifiedReferenceExpression)?.selector?.let { (it as? USimpleNameReferenceExpression)?.identifier }
                                ?: (node.leftOperand as? USimpleNameReferenceExpression)?.identifier
                            if (propName != null && propName in propertyNames) {
                                Assertions.assertEquals(setterName(propName), resolved.name, txt)
                            }

                            Assertions.assertEquals(1, resolved.typeParameters.size, txt)
                            Assertions.assertEquals("T", resolved.typeParameters[0].name, txt)
                            Assertions.assertTrue(resolved.hasModifierProperty(PsiModifier.STATIC), txt)
                        }
                        return super.visitBinaryExpression(node)
                    }

                    override fun visitSimpleNameReferenceExpression(node: USimpleNameReferenceExpression): Boolean {
                        if (node.identifier in propertyNames) {
                            val txt = node.sourcePsi?.text
                            val resolved = node.resolve() as? PsiMethod
                            Assertions.assertNotNull(resolved, txt)

                            val containingClass = resolved!!.containingClass
                            val expectedName = "ReifiedPropKt"
                            Assertions.assertEquals(expectedName, containingClass?.name, txt)

                            val parent = (node.uastParent as? UQualifiedReferenceExpression)?.uastParent
                            val isWrite = parent is UBinaryExpression && parent.operator == UastBinaryOperator.ASSIGN && parent.leftOperand == node.uastParent
                            val expectedMethodName = if (isWrite) setterName(node.identifier) else getterName(node.identifier)
                            Assertions.assertEquals(expectedMethodName, resolved.name, txt)
                            Assertions.assertEquals(1, resolved.typeParameters.size, txt)
                            Assertions.assertEquals("T", resolved.typeParameters[0].name, txt)
                            Assertions.assertTrue(resolved.hasModifierProperty(PsiModifier.STATIC), txt)
                        }
                        return super.visitSimpleNameReferenceExpression(node)
                    }

                    override fun visitCallableReferenceExpression(node: UCallableReferenceExpression): Boolean {
                        if (node.callableName in propertyNames) {
                            val txt = node.sourcePsi?.text
                            val resolved = node.resolve() as? PsiMethod
                            Assertions.assertNotNull(resolved, txt)

                            val containingClass = resolved!!.containingClass
                            val expectedName = "ReifiedPropKt"
                            Assertions.assertEquals(expectedName, containingClass?.name, txt)
                            Assertions.assertEquals(getterName(node.callableName), resolved.name, txt)
                            Assertions.assertEquals(1, resolved.typeParameters.size, txt)
                            Assertions.assertEquals("T", resolved.typeParameters[0].name, txt)
                            Assertions.assertTrue(resolved.hasModifierProperty(PsiModifier.STATIC), txt)
                        }
                        return super.visitCallableReferenceExpression(node)
                    }
                })
            }
        } finally {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolveInnerInlineFromLibrary(myFixture: JavaCodeInsightTestFixture) {
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "Dependency.kt", """
                package test
                
                class Mock {
                  companion object {
                    inline fun <reified T : Any> mock(): T = TODO()
                  }
                }
                
                class AnotherMock {
                  companion object Named {
                    inline fun <reified T : Any> mock(): T = TODO()
                  }
                }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                import test.Mock
                import test.AnotherMock

                class MyClass

                fun test(): Boolean {
                  val instance1 = Mock.mock<MyClass>()
                  val instance2 = AnotherMock.mock<MyClass>()
                  return instance1 == instance2
                }
            """.trimIndent()
        )

        try {
            runReadAction {
                val uFile = myFixture.file.toUElementOfType<UFile>()!!
                uFile.accept(object : AbstractUastVisitor() {
                    var first: Boolean = true

                    override fun visitCallExpression(node: UCallExpression): Boolean {
                        val resolved = node.resolve()
                        Assertions.assertNotNull(resolved)
                        Assertions.assertEquals("mock", resolved!!.name)
                        if (first) {
                            Assertions.assertEquals("Companion", resolved.containingClass?.name)
                            first = false
                        } else {
                            Assertions.assertEquals("Named", resolved.containingClass?.name)
                        }

                        return super.visitCallExpression(node)
                    }
                })
            }
        } finally {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolveJvmNameOnFunctionFromLibrary(myFixture: JavaCodeInsightTestFixture) {
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "test/pkg/LibObj.kt", """
                package test.pkg

                object LibObj{
                    @JvmName("notFoo")
                    fun foo() {}
                }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                import test.pkg.LibObj

                fun test() {
                    LibObj.f<caret>oo()
                }
            """.trimIndent()
        )

        try {
            runReadAction {
                val uCallExpression = myFixture.file.findElementAt(myFixture.caretOffset).toUElement().getUCallExpression()
                    .orFail("cant convert to UCallExpression")
                val resolved = uCallExpression.resolve()
                Assertions.assertNotNull(resolved)
                Assertions.assertEquals("notFoo", resolved!!.name)
            }
        } finally {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolveJvmNameOnGetterFromLibrary(myFixture: JavaCodeInsightTestFixture) {
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "test/pkg/util.kt", """
                package test.pkg
                
                val Int.prop: Int
                    @JvmName("ownPropGetter")
                    get() = this * 31
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                import test.pkg.*

                fun test() {
                    42.p<caret>rop
                }
            """.trimIndent()
        )

        try {
            runReadAction {
                val p = myFixture.file.findElementAt(myFixture.caretOffset).toUElement()?.getParentOfType<USimpleNameReferenceExpression>()
                    .orFail("cant convert to USimpleNameReferenceExpression")
                val resolved = p.resolve() as? PsiMethod
                Assertions.assertNotNull(resolved)
                Assertions.assertEquals("ownPropGetter", resolved!!.name)
            }
        } finally {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolveJvmNameOnSetterFromLibrary(myFixture: JavaCodeInsightTestFixture) {
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "test/pkg/Test.kt", """
                package test.pkg
                
                class Test(
                    var x: Int
                ) {
                }

                var Test.ext: Int
                    get() = this.x
                    @JvmName("ownPropSetter")
                    set(value) {
                        this.x = value * 31
                    }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                import test.pkg.*

                fun test(t: Test) {
                    t.ex<caret>t = 42
                }
            """.trimIndent()
        )

        try {
            runReadAction {
                val ext = myFixture.file.findElementAt(myFixture.caretOffset).toUElement()?.getParentOfType<USimpleNameReferenceExpression>()
                    .orFail("cant convert to USimpleNameReferenceExpression")
                val resolved = ext.resolve() as? PsiMethod
                Assertions.assertNotNull(resolved)
                Assertions.assertEquals("ownPropSetter", resolved!!.name)
            }
        } finally {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolveProtoDSL(myFixture: JavaCodeInsightTestFixture, isK2: Boolean) {
        // Generated by the protocol buffer compiler for the following proto
        //
        // message ProtoObject {
        //   ProtoType proto_type = 1;
        // }
        //
        // enum ProtoType {
        //   option features.enum_type = CLOSED;
        //
        //   PROTO_TYPE_UNKNOWN = 0;
        //   PROTO_TYPE_A = 1;
        //   PROTO_TYPE_B = 2;
        //   PROTO_TYPE_C = 3;
        // }
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "test/pkg/proto.kt", """
                package test.pkg

                @kotlin.jvm.JvmName("-initializeprotoObject")
                public inline fun protoObject(block: ProtoObjectKt.Dsl.() -> kotlin.Unit): ProtoObject =
                  ProtoObjectKt.Dsl._create(ProtoObject.newBuilder()).apply { block() }._build()

                public object ProtoObjectKt {
                  public class Dsl private constructor(
                    private val _builder: ProtoObject.Builder
                  ) {
                    public companion object {
                      @kotlin.jvm.JvmSynthetic
                      @kotlin.PublishedApi
                      internal fun _create(builder: ProtoObject.Builder): Dsl = Dsl(builder)
                    }

                    @kotlin.jvm.JvmSynthetic
                    @kotlin.PublishedApi
                    internal fun _build(): ProtoObject = _builder.build()

                    public var protoType: ProtoType
                      @JvmName("getProtoType")
                      get() = _builder.protoType
                      @JvmName("setProtoType")
                      set(value) {
                        _builder.protoType = value
                      }
                  }
                }

                // mimic Java counterpart
                class ProtoObject {
                  companion object {
                    fun newBuilder(): Builder = Builder()
                  }
                  class Builder {
                    fun build(): ProtoObject = ProtoObject()
                    internal var protoType: ProtoType = ProtoType.PROTO_TYPE_UNKNOWN
                  }
                }

                // mimic Java counterpart
                enum class ProtoType {
                  PROTO_TYPE_UNKNOWN, PROTO_TYPE_A, PROTO_TYPE_B;
                }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                import test.pkg.*
                
                fun test() {
                  val protoObject = protoObject {
                    protoType <caret>= ProtoType.PROTO_TYPE_A
                  }
                }
            """.trimIndent()
        )
        try {
            runReadAction {
                val eq = myFixture.file.findElementAt(myFixture.caretOffset).toUElement()?.getParentOfType<UBinaryExpression>()
                    .orFail("cant convert to UBinaryExpression")
                val resolvedOp = eq.resolveOperator()
                if (isK2) {
                    Assertions.assertNotNull(resolvedOp)
                    Assertions.assertEquals("setProtoType", resolvedOp!!.name)
                } else {
                    Assertions.assertNull(resolvedOp)
                }
                val resolvedLHS = (eq.leftOperand as USimpleNameReferenceExpression).resolve() as? PsiMethod
                Assertions.assertNotNull(resolvedLHS)
                Assertions.assertEquals("setProtoType", resolvedLHS!!.name)
            }
        } finally {
          mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolveCompiledKotlinProperty_pairFirst(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                fun test(pair: Pair<String, Int>) {
                    val x = pair.fi<caret>rst
                }
            """.trimIndent()
        )
        runReadAction {
            myFixture.assertCaretResolvesToMethod("getFirst")
        }
    }

    fun checkResolveCompiledKotlinProperty_customLibrary(myFixture: JavaCodeInsightTestFixture) {
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "test/pkg/Lib.kt", """
                package test.pkg

                class Lib {
                    val prop: String = "value"
                }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                package test.pkg

                fun test(lib: Lib) {
                    val x = lib.pr<caret>op
                }
            """.trimIndent()
        )
        try {
            runReadAction {
                myFixture.assertCaretResolvesToMethod("getProp")
            }
        } finally {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolveCompiledKotlinProperty_var(myFixture: JavaCodeInsightTestFixture) {
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "test/pkg/Lib.kt", """
                package test.pkg

                class Lib {
                    var prop: String = "value"
                }
            """.trimIndent()
        )
        try {
            myFixture.configureByText(
                "read.kt", """
                    package test.pkg

                    fun test(lib: Lib) {
                        val x = lib.pr<caret>op
                    }
                """.trimIndent()
            )
            myFixture.assertCaretResolvesToMethod("getProp")

            myFixture.configureByText(
                "write.kt", """
                    package test.pkg

                    fun test(lib: Lib) {
                        lib.pr<caret>op = "new value"
                    }
                """.trimIndent()
            )
            myFixture.assertCaretResolvesToMethod("setProp")
        } finally {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolveCompiledKotlinProperty_BooleanVarWithIsConvention(myFixture: JavaCodeInsightTestFixture) {
        val mockLibraryFacility = myFixture.configureLibraryByText(
            "test/pkg/Lib.kt", """
                package test.pkg

                class Lib {
                    var isEnabled: Boolean = true
                }
            """.trimIndent()
        )
        try {
            myFixture.configureByText(
                "read.kt", """
                    package test.pkg

                    fun test(lib: Lib) {
                        val x = lib.is<caret>Enabled
                    }
                """.trimIndent()
            )
            myFixture.assertCaretResolvesToMethod("isEnabled")

            myFixture.configureByText(
                "write.kt", """
                    package test.pkg

                    fun test(lib: Lib) {
                        lib.is<caret>Enabled = false
                    }
                """.trimIndent()
            )
            myFixture.assertCaretResolvesToMethod("setEnabled")
        } finally {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    fun checkResolveSourceKotlinProperty(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                package test.pkg

                class Lib {
                    val prop: String = "value"
                }

                fun test(lib: Lib) {
                    val x = lib.pr<caret>op
                }
            """.trimIndent()
        )
        runReadAction {
            myFixture.assertCaretResolvesToMethod("getProp")
        }
    }

    fun checkResolveSourceKotlinProperty_var(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "read.kt", """
                package test.pkg

                class Lib {
                    var prop: String = "value"
                }

                fun test(lib: Lib) {
                    val x = lib.pr<caret>op
                }
            """.trimIndent()
        )
        myFixture.assertCaretResolvesToMethod("getProp")

        myFixture.configureByText(
            "write.kt", """
                package test.pkg

                class Lib {
                    var prop: String = "value"
                }

                fun test(lib: Lib) {
                    lib.pr<caret>op = "new value"
                }
            """.trimIndent()
        )
        myFixture.assertCaretResolvesToMethod("setProp")
    }

    fun checkResolveSourceKotlinProperty_BooleanVarWithIsConvention(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "read.kt", """
                package test.pkg

                class Lib {
                    var isEnabled: Boolean = false
                }

                fun test(lib: Lib) {
                    val x = lib.is<caret>Enabled
                }
            """.trimIndent()
        )
        myFixture.assertCaretResolvesToMethod("isEnabled")

        myFixture.configureByText(
            "write.kt", """
                package test.pkg

                class Lib {
                    var isEnabled: Boolean = false
                }

                fun test(lib: Lib) {
                    lib.is<caret>Enabled = true
                }
            """.trimIndent()
        )
        myFixture.assertCaretResolvesToMethod("setEnabled")
    }

    private fun JavaCodeInsightTestFixture.assertCaretResolvesToMethod(expectedMethodName: String) {
        runReadAction {
            val ref = file.findElementAt(caretOffset)
                .toUElement()
                ?.getParentOfType<USimpleNameReferenceExpression>()
                .orFail("Cannot find USimpleNameReferenceExpression")
            val resolved = ref.resolve()
            Assertions.assertNotNull(resolved)
            Assertions.assertTrue(
                resolved is PsiMethod,
                "Expected resolved element to be PsiMethod ($expectedMethodName), but was ${resolved?.javaClass?.name}: $resolved"
            )
            Assertions.assertEquals(expectedMethodName, (resolved as PsiMethod).name)
        }
    }

    private fun JavaCodeInsightTestFixture.configureLibraryByText(
        fileName: String,
        text: String,
    ): MockLibraryFacility {
        val file = File(FileUtil.createTempDirectory("uastLibrary", null, true), File(fileName).name)
        file.writeText(text)
        val mockLibraryFacility = MockLibraryFacility(file, attachSources = false)
        mockLibraryFacility.setUp(module)
        return mockLibraryFacility
    }
}

private fun <T> assertContainsElements(actual: Collection<T>, vararg expected: T) {
    if (!actual.containsAll(expected.asList())) {
        Assertions.assertEquals(expected.joinToString("\n"), actual.joinToString("\n"))
    }
}

private fun <T> assertDoesntContain(actual: Collection<T>, vararg notExpected: T) {
    val found = notExpected.filter { it in actual }
    Assertions.assertTrue(found.isEmpty()) { "Unexpected elements $found in $actual" }
}

private fun <T> assertSameElements(actual: Collection<T>, vararg expected: T) {
    if (actual.size != expected.size || actual.toSet() != expected.toSet()) {
        Assertions.assertEquals(expected.joinToString("\n"), actual.joinToString("\n"))
    }
}
