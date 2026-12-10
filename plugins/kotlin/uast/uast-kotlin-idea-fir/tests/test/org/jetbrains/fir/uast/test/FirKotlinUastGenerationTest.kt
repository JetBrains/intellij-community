// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.fir.uast.test

import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.util.Key
import com.intellij.platform.uast.testFramework.env.findElementByTextFromPsi
import com.intellij.platform.uast.testFramework.env.findUElementByTextFromPsi
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiType
import com.intellij.psi.PsiTypes
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.uast.UBlockExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.UField
import org.jetbrains.uast.ULambdaExpression
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UParameter
import org.jetbrains.uast.UReferenceExpression
import org.jetbrains.uast.UReturnExpression
import org.jetbrains.uast.USimpleNameReferenceExpression
import org.jetbrains.uast.UVariable
import org.jetbrains.uast.UastBinaryOperator
import org.jetbrains.uast.UastCallKind
import org.jetbrains.uast.asRecursiveLogString
import org.jetbrains.uast.expressions.UInjectionHost
import org.jetbrains.uast.generate.UParameterInfo
import org.jetbrains.uast.generate.UastCodeGenerationPlugin
import org.jetbrains.uast.generate.refreshed
import org.jetbrains.uast.generate.replace
import org.jetbrains.uast.getParentOfType
import org.jetbrains.uast.kotlin.generate.KotlinUastElementFactory
import org.jetbrains.uast.toUElementOfType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.test.fail as kfail

@TestApplication
class FirKotlinUastGenerationTest {
    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private val psiFactory
        get() = KtPsiFactory(myFixture.project)
    private val generatePlugin: UastCodeGenerationPlugin
        get() = UastCodeGenerationPlugin.byLanguage(KotlinLanguage.INSTANCE)!!
    private val uastElementFactory
        get() = generatePlugin.getElementFactory(myFixture.project) as KotlinUastElementFactory

    @AfterEach
    fun invalidateCaches() {
        myFixture.project.invalidateAllCachesForUastTests()
    }

    @Test
    fun `test logical and operation with simple operands`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        readAction {
            val left = psiFactory.createExpression("true").toUElementOfType<UExpression>()
                ?: kfail("Cannot create left UExpression")
            val right = psiFactory.createExpression("false").toUElementOfType<UExpression>()
                ?: kfail("Cannot create right UExpression")

            val expression = uastElementFactory.createBinaryExpression(left, right, UastBinaryOperator.LOGICAL_AND, context)
                ?: kfail("Cannot create expression")

            assertEquals("true && false", expression.sourcePsi?.text)
        }
    }

    @Test
    fun `test logical and operation with simple operands with parenthesis`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        val expression = readAction {
            val left = psiFactory.createExpression("(true)").toUElementOfType<UExpression>()
                ?: kfail("Cannot create left UExpression")
            val right = psiFactory.createExpression("(false)").toUElementOfType<UExpression>()
                ?: kfail("Cannot create right UExpression")

            val expression = uastElementFactory.createFlatBinaryExpression(left, right, UastBinaryOperator.LOGICAL_AND, context)
                ?: kfail("Cannot create expression")

            assertEquals("true && false", expression.sourcePsi?.text)
            expression
        }
        val inFunctionBody = expression.putIntoFunctionBody()
        readAction {
            assertEquals("""
                UBinaryExpression (operator = &&)
                    ULiteralExpression (value = true)
                    ULiteralExpression (value = false)
            """.trimIndent(), inFunctionBody.asRecursiveLogString().trim())
        }
    }

    @Test
    fun `test logical and operation with simple operands with parenthesis polyadic`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        readAction {
            val left = psiFactory.createExpression("(true && false)").toUElementOfType<UExpression>()
                ?: kfail("Cannot create left UExpression")
            val right = psiFactory.createExpression("(false)").toUElementOfType<UExpression>()
                ?: kfail("Cannot create right UExpression")

            val expression = uastElementFactory.createFlatBinaryExpression(left, right, UastBinaryOperator.LOGICAL_AND, context)
                ?: kfail("Cannot create expression")

            assertEquals("true && false && false", expression.sourcePsi?.text)
            assertEquals("""
                UBinaryExpression (operator = &&)
                    UBinaryExpression (operator = &&)
                        ULiteralExpression (value = true)
                        ULiteralExpression (value = false)
                    ULiteralExpression (value = false)
            """.trimIndent(), expression.asRecursiveLogString().trim())
        }
    }


    @Test
    fun `test simple reference by name`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        readAction {
            val reference = uastElementFactory.createSimpleReference("a", context)
            assertEquals("a", reference.identifier)
        }
    }

    @Test
    fun `test parenthesised expression`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        readAction {
            val expression = psiFactory.createExpression("a + b").toUElementOfType<UExpression>()
                ?: kfail("cannot create expression")
            val parenthesizedExpression = uastElementFactory.createParenthesizedExpression(expression, context)
                ?: kfail("cannot create parenthesized expression")

            assertEquals("(a + b)", parenthesizedExpression.sourcePsi?.text)
        }
    }

    @Test
    fun `test return expression`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        readAction {
            val expression = psiFactory.createExpression("a + b").toUElementOfType<UExpression>()
                ?: kfail("Cannot find plugin")

            val returnExpression = uastElementFactory.createReturnExpression(expression, false, context)
            assertEquals("a + b", returnExpression.returnExpression?.asRenderString())
            assertEquals("return a + b", returnExpression.sourcePsi?.text)
        }
    }

    @Test
    fun `test block expression`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        readAction {
            val statement1 = psiFactory.createExpression("System.out.println()").toUElementOfType<UExpression>()
                ?: kfail("cannot create statement")
            val statement2 = psiFactory.createExpression("System.out.println(2)").toUElementOfType<UExpression>()
                ?: kfail("cannot create statement")

            val block = uastElementFactory.createBlockExpression(listOf(statement1, statement2), context)

            assertEquals("""
                    {
                    System.out.println()
                    System.out.println(2)
                    }
                   """.trimIndent(), block.sourcePsi?.text
            )
        }
    }

    private fun <T : UExpression> runWriteCommand(uExpression: () -> T): T {
       return WriteCommandAction.writeCommandAction(myFixture.project).compute<T, RuntimeException> {
            uExpression()
        }
    }

    @Test
    fun `test function argument replacement`(): Unit = timeoutRunBlocking {

        val file = myFixture.configureByText(
            "test.kt", """
            fun f(a: Any){}

            fun main(){
                f(a)
            }
        """.trimIndent()
        )

        val (expression, newArgument) = readAction {
            val expression = file.findUElementByTextFromPsi<UCallExpression>("f(a)")
            val newArgument = psiFactory.createExpression("b").toUElementOfType<USimpleNameReferenceExpression>()
                ?: kfail("cannot create reference")
            expression to newArgument
        }

        WriteCommandAction.runWriteCommandAction(myFixture.project) {
            assertNotNull(expression.valueArguments[0].replace(newArgument))
        }

        readAction {
            val updated = expression.refreshed() ?: kfail("cannot update expression")
            assertEquals("f", updated.methodName)
            assertTrue(updated.valueArguments[0] is USimpleNameReferenceExpression)
            assertEquals("b", (updated.valueArguments[0] as USimpleNameReferenceExpression).identifier)
            assertEquals("""
                UCallExpression (kind = UastCallKind(name='method_call'), argCount = 1))
                    UIdentifier (Identifier (f))
                    USimpleNameReferenceExpression (identifier = b)
            """.trimIndent(), updated.asRecursiveLogString().trim())
        }
    }

    @Test
    fun `test method call generation with receiver`(): Unit = timeoutRunBlocking {
        val receiver = myFixture.configureByKotlinExpression("receiver.kt", "\"10\"")
        val arg1 = myFixture.configureByKotlinExpression("arg1.kt", "1")
        val arg2 = myFixture.configureByKotlinExpression("arg2.kt", "2")
        readAction {
            val methodCall = uastElementFactory.createCallExpression(
                receiver,
                "substring",
                listOf(arg1, arg2),
                null,
                UastCallKind.METHOD_CALL
            ) ?: kfail("cannot create call")

            assertEquals(""""10".substring(1,2)""", methodCall.uastParent?.sourcePsi?.text)
            assertEquals("""
                UQualifiedReferenceExpression
                    UPolyadicExpression (operator = +)
                        ULiteralExpression (value = "10")
                    UCallExpression (kind = UastCallKind(name='method_call'), argCount = 2))
                        UIdentifier (Identifier (substring))
                        ULiteralExpression (value = 1)
                        ULiteralExpression (value = 2)
            """.trimIndent(), methodCall.uastParent?.asRecursiveLogString()?.trim()
            )
        }
    }

    @Test
    fun `test method call generation without receiver`(): Unit = timeoutRunBlocking {
        val arg1 = myFixture.configureByKotlinExpression("arg1.kt", "1")
        val arg2 = myFixture.configureByKotlinExpression("arg2.kt", "2")
        readAction {
            val methodCall = uastElementFactory.createCallExpression(
                null,
                "substring",
                listOf(arg1, arg2),
                null,
                UastCallKind.METHOD_CALL
            ) ?: kfail("cannot create call")

            assertEquals("""substring(1,2)""", methodCall.sourcePsi?.text)
        }
    }



    @Test
    fun `test callable reference generation with receiver`(): Unit = timeoutRunBlocking {
        readAction {
            val receiver = uastElementFactory.createQualifiedReference("java.util.Arrays", myFixture.file)
                ?: kfail("failed to create receiver")
            val methodReference = uastElementFactory.createCallableReferenceExpression(receiver, "asList", myFixture.file)
                ?: kfail("failed to create method reference")
            assertEquals(methodReference.sourcePsi?.text, "java.util.Arrays::asList")
        }
    }

    @Test
    fun `test callable reference generation without receiver`(): Unit = timeoutRunBlocking {
        readAction {
            val methodReference = uastElementFactory.createCallableReferenceExpression(null, "asList", myFixture.file)
                ?: kfail("failed to create method reference")
            assertEquals(methodReference.sourcePsi?.text, "::asList")
        }
    }

    //not implemented (currently we dont perform resolve in code generating)
    fun `ignore method call generation with generics restoring 1 parameter with 1 unused `(): Unit = timeoutRunBlocking {
        val aClassFile = myFixture.configureByText(
            "A.kt",
            """
                object A {
                    fun <T1, T2, T3> kek(a: T1): Map<T1, T3> {
                        return TODO();
                    }
                }
            """.trimIndent()
        )
        readAction {
            val a = psiFactory.createExpression("A").toUElementOfType<UExpression>()
                ?: kfail("cannot create a receiver")
            val param = psiFactory.createExpression("\"a\"").toUElementOfType<UExpression>()
                ?: kfail("cannot create a parameter")
            val methodCall = uastElementFactory.createCallExpression(
                a,
                "kek",
                listOf(param),
                createTypeFromText(
                    "java.util.Map<java.lang.String, java.lang.Integer>",
                    null
                ),
                UastCallKind.METHOD_CALL,
                aClassFile
            ) ?: kfail("cannot create call")

            assertEquals("A.<String, Object, Integer>kek(\"a\")", methodCall.sourcePsi?.text)
        }
    }





    @Test
    fun `test replace lambda implicit return value`(): Unit = timeoutRunBlocking {

        val file = myFixture.configureByText(
            "file.kt", """
            fun main(){
                val a: (Int) -> String = {
                    println(it)
                    println(2)
                    "abc"
                }
            }
        """.trimIndent()
        ) as KtFile

        val (uReturnExpression, newStringLiteral) = readAction {
            val uLambdaExpression = file.findUElementByTextFromPsi<UInjectionHost>("\"abc\"")
                .getParentOfType<ULambdaExpression>() ?: kfail("cant get lambda")

            val expressions = (uLambdaExpression.body as UBlockExpression).expressions
            assertEquals(3, expressions.size)

            val uReturnExpression = expressions.last() as UReturnExpression
            val newStringLiteral = uastElementFactory.createStringLiteralExpression("def", file)
            uReturnExpression to newStringLiteral
        }

        val defReturn = runWriteCommand { uReturnExpression.replace(newStringLiteral) ?: kfail("cant replace") }
        readAction {
            val uLambdaExpression2 = defReturn.getParentOfType<ULambdaExpression>() ?: kfail("cant get lambda")

            assertEquals("{\n        println(it)\n        println(2)\n        \"def\"\n    }", uLambdaExpression2.sourcePsi?.text)
            assertEquals(
                """
            ULambdaExpression
                UParameter (name = it)
                UBlockExpression
                    UCallExpression (kind = UastCallKind(name='method_call'), argCount = 1))
                        UIdentifier (Identifier (println))
                        USimpleNameReferenceExpression (identifier = it)
                    UCallExpression (kind = UastCallKind(name='method_call'), argCount = 1))
                        UIdentifier (Identifier (println))
                        ULiteralExpression (value = 2)
                    UReturnExpression
                        UPolyadicExpression (operator = +)
                            ULiteralExpression (value = "def")
            """.trimIndent(), uLambdaExpression2.asRecursiveLogString().trim()
            )
        }

    }


    private class UserDataChecker {

        private val storedData = Any()
        private val KEY = Key.create<Any>("testKey")

        private lateinit var uniqueStringLiteralText: String

        fun store(uElement: UInjectionHost) {
            val psiElement = uElement.sourcePsi as KtStringTemplateExpression
            uniqueStringLiteralText = psiElement.text
            psiElement.putCopyableUserData(KEY, storedData)
        }

        fun checkUserDataAlive(uElement: UElement) {
            val psiElements = uElement.let { SyntaxTraverser.psiTraverser(it.sourcePsi) }
                .filter(KtStringTemplateExpression::class.java)
                .filter { it.text == uniqueStringLiteralText }.toList()

            assertTrue(psiElements.isNotEmpty())
            assertTrue(psiElements.any { storedData === it!!.getCopyableUserData(KEY) }, "uElement still should keep the userdata")
        }

    }

    @Test
    fun `test add intermediate returns to lambda`(): Unit = timeoutRunBlocking {

        val file = myFixture.configureByText(
            "file.kt", """
            fun main(){
                val a: (Int) -> String = lname@{
                    println(it)
                    println(2)
                    "abc"
                }
            }
        """.trimIndent()
        ) as KtFile

        val aliveChecker = UserDataChecker()
        val (oldBlockExpression, newBlockExpression) = readAction {
            val uLambdaExpression = file.findUElementByTextFromPsi<UInjectionHost>("\"abc\"")
                .also(aliveChecker::store)
                .getParentOfType<ULambdaExpression>() ?: kfail("cant get lambda")

            val oldBlockExpression = uLambdaExpression.body as UBlockExpression
            assertEquals(3, oldBlockExpression.expressions.size)

            val conditionalExit = with(uastElementFactory) {
                createIfExpression(
                    createBinaryExpression(
                        createSimpleReference("it", uLambdaExpression.sourcePsi),
                        createIntLiteral(3, uLambdaExpression.sourcePsi),
                        UastBinaryOperator.GREATER,
                        uLambdaExpression.sourcePsi
                    )!!,
                    createReturnExpression(
                        createStringLiteralExpression("exit", uLambdaExpression.sourcePsi), true,
                        uLambdaExpression.sourcePsi
                    ),
                    null,
                    uLambdaExpression.sourcePsi
                )!!
            }

            val newBlockExpression = uastElementFactory.createBlockExpression(
                listOf(conditionalExit) + oldBlockExpression.expressions,
                uLambdaExpression.sourcePsi
            )

            aliveChecker.checkUserDataAlive(newBlockExpression)
            oldBlockExpression to newBlockExpression
        }

        val replaced = runWriteCommand {
            oldBlockExpression.replace(newBlockExpression) ?: kfail("cant replace")
        }
        readAction {
            val uLambdaExpression2 = replaced.getParentOfType<ULambdaExpression>() ?: kfail("cant get lambda")

            aliveChecker.checkUserDataAlive(uLambdaExpression2)

            assertEquals(
                """
                lname@{
                        if (it > 3) return@lname "exit"
                        println(it)
                        println(2)
                        "abc"
                    }
            """.trimIndent(), uLambdaExpression2.sourcePsi?.parent?.text
            )
            assertEquals(
                """
            ULambdaExpression
                UParameter (name = it)
                UBlockExpression
                    UIfExpression
                        UBinaryExpression (operator = >)
                            USimpleNameReferenceExpression (identifier = it)
                            ULiteralExpression (value = 3)
                        UReturnExpression
                            UPolyadicExpression (operator = +)
                                ULiteralExpression (value = "exit")
                    UCallExpression (kind = UastCallKind(name='method_call'), argCount = 1))
                        UIdentifier (Identifier (println))
                        USimpleNameReferenceExpression (identifier = it)
                    UCallExpression (kind = UastCallKind(name='method_call'), argCount = 1))
                        UIdentifier (Identifier (println))
                        ULiteralExpression (value = 2)
                    UReturnExpression
                        UPolyadicExpression (operator = +)
                            ULiteralExpression (value = "abc")
            """.trimIndent(), uLambdaExpression2.asRecursiveLogString().trim()
            )
        }

    }

    @Test
    fun `test create if`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        readAction {
            val condition = psiFactory.createExpression("true").toUElementOfType<UExpression>()
                ?: kfail("cannot create condition")
            val thenBranch = psiFactory.createBlock("{a(b);}").toUElementOfType<UExpression>()
                ?: kfail("cannot create then branch")
            val elseBranch = psiFactory.createExpression("c++").toUElementOfType<UExpression>()
                ?: kfail("cannot create else branch")
            val ifExpression = uastElementFactory.createIfExpression(condition, thenBranch, elseBranch, context)
                ?: kfail("cannot create if expression")
            assertEquals("if (true) {\n        { a(b); }\n    } else c++", ifExpression.sourcePsi?.text)
        }
    }

    @Test
    fun `test qualified reference`(): Unit = timeoutRunBlocking {
        readAction {
            val reference = uastElementFactory.createQualifiedReference("java.util.List", myFixture.file)
            assertEquals("java.util.List", reference?.sourcePsi?.text)
        }
    }



    @Test
    fun `test saving space after receiver`(): Unit = timeoutRunBlocking {
        myFixture.configureByText("myFile.kt", """
            fun f() {
                a
                    .b()
                    .c<caret>()
                    .d()
            }
        """.trimIndent())

        readAction {
            val receiver =
                myFixture.file.findElementAt(myFixture.caretOffset)?.parentOfType<KtDotQualifiedExpression>().toUElementOfType<UExpression>()
                    ?: kfail("Cannot find UExpression")

            val callExpression = uastElementFactory.createCallExpression(
                receiver,
                "e",
                listOf(),
                null,
                UastCallKind.METHOD_CALL,
                null
            ) ?: kfail("Cannot create call expression")

            assertEquals(
                """
                    a
                            .b()
                            .c()
                            .e()
                """.trimIndent(),
                callExpression.sourcePsi?.parentOfType<KtDotQualifiedExpression>()?.text
            )
        }
    }

    @Test
    fun `test initialize field`(): Unit = timeoutRunBlocking {
        val psiFile = myFixture.configureByText("MyClass.kt", """
            class My<caret>Class {
                var field: String?
                fun method(value: String) {
                }
            }
        """.trimIndent())

        val (uField, uParameter) = readAction {
            val uClass =
              myFixture.file.findElementAt(myFixture.caretOffset)?.parentOfType<KtClass>().toUElementOfType<UClass>()
              ?: kfail("Cannot find UClass")
            val uField = uClass.fields.firstOrNull() ?: kfail("Cannot find field")
            val uParameter = uClass.methods.find { it.name == "method"}?.uastParameters?.firstOrNull() ?: kfail("Cannot find parameter")
            uField to uParameter
        }

        WriteCommandAction.runWriteCommandAction(myFixture.project) { generatePlugin.initializeField(uField, uParameter) }
        readAction {
            assertEquals("""
                class MyClass {
                    var field: String?
                    fun method(value: String) {
                        field = value
                    }
                }
            """.trimIndent(), psiFile.text)
        }
    }

    @Test
    fun `test initialize field with same name`(): Unit = timeoutRunBlocking {
        val psiFile = myFixture.configureByText("MyClass.kt", """
            class My<caret>Class {
                var field: String?
                fun method(field: String) {
                }
            }
        """.trimIndent())

        val (uField, uParameter) = readAction {
            val uClass =
              myFixture.file.findElementAt(myFixture.caretOffset)?.parentOfType<KtClass>().toUElementOfType<UClass>()
              ?: kfail("Cannot find UClass")
            val uField = uClass.fields.firstOrNull() ?: kfail("Cannot find field")
            val uParameter = uClass.methods.find { it.name == "method"}?.uastParameters?.firstOrNull() ?: kfail("Cannot find parameter")
            uField to uParameter
        }

        WriteCommandAction.runWriteCommandAction(myFixture.project) { generatePlugin.initializeField(uField, uParameter) }
        readAction {
            assertEquals("""
                class MyClass {
                    var field: String?
                    fun method(field: String) {
                        this.field = field
                    }
                }
            """.trimIndent(), psiFile.text)
        }
    }

    @Test
    fun `test initialize field in constructor`(): Unit = timeoutRunBlocking {
        val psiFile = myFixture.configureByText("MyClass.kt", """
            class My<caret>Class() {
                constructor(value: String): this() {
                }
                var field: String?
            }
        """.trimIndent())

        val (uField, uParameter) = readAction {
            val uClass =
              myFixture.file.findElementAt(myFixture.caretOffset)?.parentOfType<KtClass>().toUElementOfType<UClass>()
              ?: kfail("Cannot find UClass")
            val uField = uClass.fields.firstOrNull() ?: kfail("Cannot find field")
            val uParameter = uClass.methods.find { it.isConstructor && it.uastParameters.isNotEmpty() }?.uastParameters?.firstOrNull()
                             ?: kfail("Cannot find parameter")
            uField to uParameter
        }

        initializeField(uField, uParameter)
        readAction {
            assertEquals("""
                class MyClass() {
                    constructor(value: String): this() {
                        field = value
                    }
                    var field: String?
                }
            """.trimIndent(), psiFile.text)
        }
    }

    @Test
    fun `test initialize field in primary constructor`(): Unit = timeoutRunBlocking {
        val psiFile = myFixture.configureByText("MyClass.kt", """
            class My<caret>Class(value: String) {
                val field: String
            }
        """.trimIndent())

        val (uField, uParameter) = readAction {
            val uClass =
              myFixture.file.findElementAt(myFixture.caretOffset)?.parentOfType<KtClass>().toUElementOfType<UClass>()
              ?: kfail("Cannot find UClass")
            val uField = uClass.fields.firstOrNull() ?: kfail("Cannot find field")
            val uParameter = uClass.methods.find { it.uastParameters.isNotEmpty() }?.uastParameters?.firstOrNull() ?: kfail("Cannot find parameter")
            uField to uParameter
        }

        initializeField(uField, uParameter)
        readAction {
            assertEquals("""
                class MyClass(value: String) {
                    val field: String = value
                }
            """.trimIndent(), psiFile.text)
        }
    }

    @Test
    fun `test initialize field in primary constructor with same name`(): Unit = timeoutRunBlocking {
        val psiFile = myFixture.configureByText("MyClass.kt", """
            class My<caret>Class(field: String) {
                private val field: String
            }
        """.trimIndent())

        val (uField, uParameter) = readAction {
            val uClass =
              myFixture.file.findElementAt(myFixture.caretOffset)?.parentOfType<KtClass>().toUElementOfType<UClass>()
              ?: kfail("Cannot find UClass")
            val uField = uClass.fields.firstOrNull() ?: kfail("Cannot find field")
            val uParameter = uClass.methods.find { it.uastParameters.isNotEmpty() }?.uastParameters?.firstOrNull() ?: kfail("Cannot find parameter")
            uField to uParameter
        }

        initializeField(uField, uParameter)
        readAction {
            assertEquals("""
                class MyClass(private val field: String) {
                }
            """.trimIndent(), psiFile.text)
        }
    }

    @Test
    fun `test initialize field in primary constructor with same name and class body`(): Unit = timeoutRunBlocking {
        val psiFile = myFixture.configureByText("MyClass.kt", """
            class My<caret>Class(field: String) {
                private val field: String

                public fun test() {
                    val i = 0
                }
            }
        """.trimIndent())

        val (uField, uParameter) = readAction {
            val uClass =
                myFixture.file.findElementAt(myFixture.caretOffset)?.parentOfType<KtClass>().toUElementOfType<UClass>()
                    ?: kfail("Cannot find UClass")
            val uField = uClass.fields.firstOrNull() ?: kfail("Cannot find field")
            val uParameter = uClass.methods.find { it.uastParameters.isNotEmpty() }?.uastParameters?.firstOrNull() ?: kfail("Cannot find parameter")
            uField to uParameter
        }

        initializeField(uField, uParameter)
        readAction {
            assertEquals("""
                class MyClass(private val field: String) {
                    public fun test() {
                        val i = 0
                    }
                }
            """.trimIndent(), psiFile.text)
        }
    }

    @Test
    fun `test initialize field in primary constructor with leading blank line`(): Unit = timeoutRunBlocking {
        val psiFile = myFixture.configureByText("MyClass.kt", """
            class My<caret>Class(field: String) {

                private val field: String

                public fun test() {
                    val i = 0
                }
            }
        """.trimIndent())

        val (uField, uParameter) = readAction {
            val uClass =
                myFixture.file.findElementAt(myFixture.caretOffset)?.parentOfType<KtClass>().toUElementOfType<UClass>()
                    ?: kfail("Cannot find UClass")
            val uField = uClass.fields.firstOrNull() ?: kfail("Cannot find field")
            val uParameter = uClass.methods.find { it.uastParameters.isNotEmpty() }?.uastParameters?.firstOrNull() ?: kfail("Cannot find parameter")
            uField to uParameter
        }

        initializeField(uField, uParameter)
        readAction {
            assertEquals("""
                class MyClass(private val field: String) {

                    public fun test() {
                        val i = 0
                    }
                }
            """.trimIndent(), psiFile.text)
        }
    }

    @Test
    fun `test moving lambda from parenthesis`(): Unit = timeoutRunBlocking {
        myFixture.configureByText("myFile.kt", """
            fun a(p: (Int) -> Unit) {}
        """.trimIndent())


        readAction {
            val lambdaExpression = uastElementFactory.createLambdaExpression(
                emptyList(),
                uastElementFactory.createNullLiteral(null),
                null
            ) ?: kfail("Cannot create lambda")

            val callExpression = uastElementFactory.createCallExpression(
                null,
                "a",
                listOf(lambdaExpression),
                null,
                UastCallKind.METHOD_CALL,
                myFixture.file
            ) ?: kfail("Cannot create method call")

            assertEquals("""a{ null }""", callExpression.sourcePsi?.text)
        }
    }

    private fun createTypeFromText(s: String, newClass: PsiElement?): PsiType {
        return JavaPsiFacade.getElementFactory(myFixture.project).createTypeFromText(s, newClass)
    }

    private suspend fun JavaCodeInsightTestFixture.configureByKotlinExpression(fileName: String, text: String): UExpression {
        val file = configureByText(fileName, "private val x = $text") as KtFile
        return readAction {
            val property = file.declarations.singleOrNull() as? KtProperty ?: error("Property 'x' is not found in $file")
            val initializer = property.initializer ?: error("Property initializer not found in $file")
            initializer.toUElementOfType() ?: error("Initializer '$initializer' is not convertable to UAST")
        }
    }

    private fun initializeField(uField: UField, uParameter: UParameter) {
        WriteCommandAction.runWriteCommandAction(myFixture.project) {
            val expression = generatePlugin.initializeField(uField, uParameter)
            assertNotNull(expression)
        }
    }

    @Test
    fun `test method call generation with generics with context`(): Unit = timeoutRunBlocking {
        val file = myFixture.configureByText("file.kt", """
            class A {
                fun <T> method(): List<T> { TODO() }
            }

            fun main(){
               val a = A()
               println(a)
            }
        """.trimIndent()
        ) as KtFile

        readAction {
            val reference = file.findUElementByTextFromPsi<UElement>("println(a)", strict = true)
                .findElementByTextFromPsi<UReferenceExpression>("a")

            val callExpression = uastElementFactory.createCallExpression(
                reference,
                "method",
                emptyList(),
                createTypeFromText(
                    "java.util.List<java.lang.Integer>",
                    null
                ),
                UastCallKind.METHOD_CALL,
                context = reference.sourcePsi
            ) ?: kfail("cannot create method call")

            assertEquals("a.method<kotlin.Int>()", callExpression.uastParent?.sourcePsi?.text)
            assertEquals("""
            UQualifiedReferenceExpression
                USimpleNameReferenceExpression (identifier = a)
                UCallExpression (kind = UastCallKind(name='method_call'), argCount = 0))
                    UIdentifier (Identifier (method))
            """.trimIndent(), callExpression.uastParent?.asRecursiveLogString()?.trim()
            )
        }
    }

    @Test
    fun `test simple reference creating from variable`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        readAction {
            val variable = uastElementFactory.createLocalVariable(
                "a", PsiTypes.intType(), uastElementFactory.createNullLiteral(context), false, context
            )

            val reference = uastElementFactory.createSimpleReference(variable, context) ?: kfail("cannot create reference")
            assertEquals("a", reference.identifier)
        }
    }

    @Test
    fun `test variable declaration without type`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        readAction {
            val expression = psiFactory.createExpression("1 + 2").toUElementOfType<UExpression>()
                ?: kfail("cannot create variable declaration")

            val declaration = uastElementFactory.createLocalVariable("a", null, expression, false, context)

            assertEquals("var a = 1 + 2", declaration.sourcePsi?.text)
        }
    }

    @Test
    fun `test variable declaration with type`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        readAction {
            val expression = psiFactory.createExpression("b").toUElementOfType<UExpression>()
                ?: kfail("cannot create variable declaration")

            val declaration = uastElementFactory.createLocalVariable("a", PsiTypes.doubleType(), expression, false, context)

            assertEquals("var a: kotlin.Double = b", declaration.sourcePsi?.text)
        }
    }

    @Test
    fun `test final variable declaration`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        readAction {
            val expression = psiFactory.createExpression("b").toUElementOfType<UExpression>()
                ?: kfail("cannot create variable declaration")

            val declaration = uastElementFactory.createLocalVariable("a", PsiTypes.doubleType(), expression, true, context)

            assertEquals("val a: kotlin.Double = b", declaration.sourcePsi?.text)
        }
    }

    @Test
    fun `test final variable declaration with unique name`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        readAction {
            val expression = psiFactory.createExpression("b").toUElementOfType<UExpression>()
                ?: kfail("cannot create variable declaration")

            val declaration = uastElementFactory.createLocalVariable("a", PsiTypes.doubleType(), expression, true, context)

            assertEquals("val a: kotlin.Double = b", declaration.sourcePsi?.text)
            assertEquals("""
                ULocalVariable (name = a)
                    USimpleNameReferenceExpression (identifier = b)
            """.trimIndent(), declaration.asRecursiveLogString().trim())
        }
    }

    @Test
    fun `test lambda expression`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        val lambda = readAction {
            val statement = psiFactory.createExpression("System.out.println()").toUElementOfType<UExpression>()
                ?: kfail("cannot create statement")

            val lambda = uastElementFactory.createLambdaExpression(
                listOf(
                    UParameterInfo(PsiTypes.intType(), "a"),
                    UParameterInfo(null, "b")
                ),
                statement,
                context
            ) ?: kfail("cannot create lambda")

            assertEquals("{ a: kotlin.Int, b -> System.out.println() }", lambda.sourcePsi?.text)
            lambda
        }
        val inFunctionBody = lambda.putIntoFunctionBody()
        readAction {
            assertEquals("""
                ULambdaExpression
                    UParameter (name = a)
                        UAnnotation (fqName = org.jetbrains.annotations.NotNull)
                    UParameter (name = b)
                        UAnnotation (fqName = null)
                    UBlockExpression
                        UReturnExpression
                            UQualifiedReferenceExpression
                                UQualifiedReferenceExpression
                                    USimpleNameReferenceExpression (identifier = System)
                                    USimpleNameReferenceExpression (identifier = out)
                                UCallExpression (kind = UastCallKind(name='method_call'), argCount = 0))
                                    UIdentifier (Identifier (println))
                    """.trimIndent(), inFunctionBody.asRecursiveLogString().trim())
        }
    }

    private suspend fun UExpression.putIntoFunctionBody(): UExpression {
        val file = myFixture.configureByText("dummyFile.kt", "fun foo() { TODO() }") as KtFile
        val uMethod = readAction {
            val ktFunction = file.declarations.single { it.name == "foo" } as KtFunction
            ktFunction.toUElementOfType<UMethod>()!!
        }
        return runWriteCommand {
            (uMethod.uastBody as UBlockExpression).expressions.single().replace(this)!!
        }
    }

    private suspend fun <T : UExpression> T.putIntoVarInitializer(): T {
        val file = myFixture.configureByText("dummyFile.kt", "val foo = TODO()") as KtFile
        val uMethod = readAction {
            val ktFunction = file.declarations.single { it.name == "foo" } as KtProperty
            ktFunction.toUElementOfType<UVariable>()!!
        }
        return runWriteCommand {
            @Suppress("UNCHECKED_CAST")
            generatePlugin.replace(uMethod.uastInitializer!!, this, UExpression::class.java) as T
        }
    }

    @Test
    fun `test lambda expression with explicit types`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        val lambda = readAction {
            val statement = psiFactory.createExpression("System.out.println()").toUElementOfType<UExpression>()
                ?: kfail("cannot create statement")

            val lambda = uastElementFactory.createLambdaExpression(
                listOf(
                    UParameterInfo(PsiTypes.intType(), "a"),
                    UParameterInfo(PsiTypes.doubleType(), "b")
                ),
                statement,
                context
            ) ?: kfail("cannot create lambda")

            assertEquals("{ a: kotlin.Int, b: kotlin.Double -> System.out.println() }", lambda.sourcePsi?.text)
            lambda
        }
        val inFunctionBody = lambda.putIntoFunctionBody()
        readAction {
            assertEquals("""
                ULambdaExpression
                    UParameter (name = a)
                        UAnnotation (fqName = org.jetbrains.annotations.NotNull)
                    UParameter (name = b)
                        UAnnotation (fqName = org.jetbrains.annotations.NotNull)
                    UBlockExpression
                        UReturnExpression
                            UQualifiedReferenceExpression
                                UQualifiedReferenceExpression
                                    USimpleNameReferenceExpression (identifier = System)
                                    USimpleNameReferenceExpression (identifier = out)
                                UCallExpression (kind = UastCallKind(name='method_call'), argCount = 0))
                                    UIdentifier (Identifier (println))
            """.trimIndent(), inFunctionBody.asRecursiveLogString().trim())
        }
    }

    @Test
    fun `test lambda expression with simplified block body with context`(): Unit = timeoutRunBlocking {
        val blockContext = dummyContextFile()
        val r = readAction {
            psiFactory.createExpression("return \"10\"").toUElementOfType<UExpression>()
                ?: kfail("cannot create return")
        }

        val block = readAction { uastElementFactory.createBlockExpression(listOf(r), blockContext) }

        val lambdaContext = dummyContextFile()
        val lambda = readAction {
            val lambda = uastElementFactory.createLambdaExpression(listOf(UParameterInfo(null, "a")), block, lambdaContext)
                ?: kfail("cannot create lambda")
            assertEquals("""{ a -> "10" }""".trimMargin(), lambda.sourcePsi?.text)
            lambda
        }
        val inVarInitializer = lambda.putIntoVarInitializer()
        readAction {
            assertEquals("""
                ULambdaExpression
                    UParameter (name = a)
                        UAnnotation (fqName = null)
                    UBlockExpression
                        UReturnExpression
                            UPolyadicExpression (operator = +)
                                ULiteralExpression (value = "10")
                """.trimIndent(), inVarInitializer.asRecursiveLogString().trim())
        }
    }

    @Test
    fun `test suggested name`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        readAction {
            val expression = psiFactory.createExpression("f(a) + 1").toUElementOfType<UExpression>()
                ?: kfail("cannot create expression")
            val variable = uastElementFactory.createLocalVariable(null, PsiTypes.intType(), expression, true, context)

            assertEquals("val v: kotlin.Int = f(a) + 1", variable.sourcePsi?.text)
            assertEquals("""
                ULocalVariable (name = v)
                    UBinaryExpression (operator = +)
                        UCallExpression (kind = UastCallKind(name='method_call'), argCount = 1))
                            UIdentifier (Identifier (f))
                            USimpleNameReferenceExpression (identifier = a)
                        ULiteralExpression (value = 1)
            """.trimIndent(), variable.asRecursiveLogString().trim())
        }
    }

    @Test
    fun `test method call generation with generics restoring`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        readAction {
            val arrays = psiFactory.createExpression("java.util.Arrays").toUElementOfType<UExpression>()
                ?: kfail("cannot create receiver")
            val methodCall = uastElementFactory.createCallExpression(
                arrays,
                "asList",
                listOf(),
                createTypeFromText("java.util.List<java.lang.String>", null),
                UastCallKind.METHOD_CALL,
                context
            ) ?: kfail("cannot create call")
            assertEquals("java.util.Arrays.asList<kotlin.String>()", methodCall.uastParent?.sourcePsi?.text)
        }
    }

    @Test
    fun `test method call generation with generics restoring 2 parameters`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        readAction {
            val collections = psiFactory.createExpression("java.util.Collections").toUElementOfType<UExpression>()
                ?: kfail("cannot create receiver")
            assertEquals("java.util.Collections", collections.asRenderString())
            val methodCall = uastElementFactory.createCallExpression(
                collections,
                "emptyMap",
                listOf(),
                createTypeFromText(
                    "java.util.Map<java.lang.String, java.lang.Integer>",
                    null
                ),
                UastCallKind.METHOD_CALL,
                context
            ) ?: kfail("cannot create call")
            assertEquals("emptyMap<kotlin.String,kotlin.Int>()", methodCall.sourcePsi?.text)
            assertEquals("java.util.Collections.emptyMap<kotlin.String,kotlin.Int>()", methodCall.sourcePsi?.parent?.text)
            assertEquals(
                """
                UQualifiedReferenceExpression
                    UQualifiedReferenceExpression
                        UQualifiedReferenceExpression
                            USimpleNameReferenceExpression (identifier = java)
                            USimpleNameReferenceExpression (identifier = util)
                        USimpleNameReferenceExpression (identifier = Collections)
                    UCallExpression (kind = UastCallKind(name='method_call'), argCount = 0))
                        UIdentifier (Identifier (emptyMap))
                        """.trimIndent(), methodCall.uastParent?.asRecursiveLogString()?.trim()
            )
        }
    }

    private fun dummyContextFile(): KtFile = myFixture.configureByText("file.kt", "fun foo() {}") as KtFile

    @Test
    fun `test method call generation with generics restoring 1 parameter with 1 existing`(): Unit = timeoutRunBlocking {
        val receiver = myFixture.configureByKotlinExpression("receiver.kt", "A")
        val arg = myFixture.configureByKotlinExpression("arg.kt", "\"a\"")
        val context = dummyContextFile()
        readAction {
            val methodCall = uastElementFactory.createCallExpression(
                receiver,
                "kek",
                listOf(arg),
                createTypeFromText(
                    "java.util.Map<java.lang.String, java.lang.Integer>",
                    null
                ),
                UastCallKind.METHOD_CALL,
                context
            ) ?: kfail("cannot create call")

            assertEquals("A.kek<kotlin.String,kotlin.Int>(\"a\")", methodCall.sourcePsi?.parent?.text)
            assertEquals(
                """
                UQualifiedReferenceExpression
                    USimpleNameReferenceExpression (identifier = A)
                    UCallExpression (kind = UastCallKind(name='method_call'), argCount = 1))
                        UIdentifier (Identifier (kek))
                        UPolyadicExpression (operator = +)
                            ULiteralExpression (value = "a")
            """.trimIndent(), methodCall.uastParent?.asRecursiveLogString()?.trim()
            )
        }
    }

    @Test
    fun `test method call generation without generics with context`(): Unit = timeoutRunBlocking {
        val file = myFixture.configureByText("file.kt", """
            class A {
                fun <T> method(t: T): List<T> { TODO() }
            }

            fun main(){
               val a = A()
               println(a)
            }
        """.trimIndent()
        ) as KtFile

        readAction {
            val reference = file.findUElementByTextFromPsi<UElement>("println(a)")
                .findElementByTextFromPsi<UReferenceExpression>("a")

            val callExpression = uastElementFactory.createCallExpression(
                reference,
                "method",
                listOf(uastElementFactory.createIntLiteral(1, file)),
                createTypeFromText(
                    "java.util.List<java.lang.Integer>",
                    null
                ),
                UastCallKind.METHOD_CALL,
                context = reference.sourcePsi
            ) ?: kfail("cannot create method call")

            assertEquals("a.method(1)", callExpression.uastParent?.sourcePsi?.text)
            assertEquals("""
                UQualifiedReferenceExpression
                    USimpleNameReferenceExpression (identifier = a)
                    UCallExpression (kind = UastCallKind(name='method_call'), argCount = 1))
                        UIdentifier (Identifier (method))
                        ULiteralExpression (value = 1)
            """.trimIndent(), callExpression.uastParent?.asRecursiveLogString()?.trim()
            )
        }
    }

    @Test
    fun `test converting lambda to if`(): Unit = timeoutRunBlocking {

        val file = myFixture.configureByText(
            "file.kt", """
            fun foo(call: (Int) -> String): String = call.invoke(2)

            fun main() {
                foo {
                        println(it)
                        println(2)
                        "abc"
                    }
                }
            }
        """.trimIndent()
        ) as KtFile

        val aliveChecker = UserDataChecker()
        val (uLambdaExpression, newLambda) = readAction {
            val uLambdaExpression = file.findUElementByTextFromPsi<UInjectionHost>("\"abc\"")
                .also { aliveChecker.store(it) }
                .getParentOfType<ULambdaExpression>() ?: kfail("cant get lambda")

            val oldBlockExpression = uLambdaExpression.body as UBlockExpression
            aliveChecker.checkUserDataAlive(oldBlockExpression)

            val newLambda = with(uastElementFactory) {
                createLambdaExpression(
                    listOf(UParameterInfo(null, "it")),
                    createIfExpression(
                        createBinaryExpression(
                            createSimpleReference("it", uLambdaExpression.sourcePsi),
                            createIntLiteral(3, uLambdaExpression.sourcePsi),
                            UastBinaryOperator.GREATER,
                            uLambdaExpression.sourcePsi
                        )!!,
                        oldBlockExpression,
                        createReturnExpression(
                            createStringLiteralExpression("exit", uLambdaExpression.sourcePsi), true,
                            uLambdaExpression.sourcePsi
                        ),
                        uLambdaExpression.sourcePsi
                    )!!.also {
                        aliveChecker.checkUserDataAlive(it)
                    },
                    uLambdaExpression.sourcePsi
                )!!
            }
            aliveChecker.checkUserDataAlive(newLambda)
            uLambdaExpression to newLambda
        }

        val uLambdaExpression2 = runWriteCommand {
            uLambdaExpression.replace(newLambda) ?: kfail("cant replace")
        }

        readAction {
            assertEquals(
                """
                { it ->
                        if (it > 3) {
                            println(it)
                            println(2)
                            "abc"
                        } else return@foo "exit"
                    }
            """.trimIndent(), uLambdaExpression2.sourcePsi?.parent?.text
            )
            assertEquals(
                """
            ULambdaExpression
                UParameter (name = it)
                    UAnnotation (fqName = org.jetbrains.annotations.NotNull)
                UBlockExpression
                    UReturnExpression
                        UIfExpression
                            UBinaryExpression (operator = >)
                                USimpleNameReferenceExpression (identifier = it)
                                ULiteralExpression (value = 3)
                            UBlockExpression
                                UCallExpression (kind = UastCallKind(name='method_call'), argCount = 1))
                                    UIdentifier (Identifier (println))
                                    USimpleNameReferenceExpression (identifier = it)
                                UCallExpression (kind = UastCallKind(name='method_call'), argCount = 1))
                                    UIdentifier (Identifier (println))
                                    ULiteralExpression (value = 2)
                                UPolyadicExpression (operator = +)
                                    ULiteralExpression (value = "abc")
                            UReturnExpression
                                UPolyadicExpression (operator = +)
                                    ULiteralExpression (value = "exit")
            """.trimIndent(), uLambdaExpression2.asRecursiveLogString().trim()
            )
            aliveChecker.checkUserDataAlive(uLambdaExpression2)
        }

    }

    @Test
    fun `test removing unnecessary type parameters while replace`(): Unit = timeoutRunBlocking {
        val aClassFile = myFixture.configureByText(
            "A.kt",
            """
                class A {
                    fun <T> method():List<T> = TODO()
                }
            """.trimIndent()
        )

        val callExpression = readAction {
            val reference = psiFactory.createExpression("a")
                .toUElementOfType<UReferenceExpression>() ?: kfail("cannot create reference expression")
            uastElementFactory.createCallExpression(
                reference,
                "method",
                emptyList(),
                createTypeFromText(
                    "java.util.List<java.lang.Integer>",
                    null
                ),
                UastCallKind.METHOD_CALL,
                context = aClassFile
            ) ?: kfail("cannot create method call")
        }

        val tempFile = myFixture.addFileToProject("temp.kt", """
            fun foo(kek: List<Int>) {
                val list: List<Int> = kek
            }
        """.trimIndent())
        val listAssigment = readAction { tempFile.findUElementByTextFromPsi<UVariable>("val list: List<Int> = kek") }

        WriteCommandAction.runWriteCommandAction(myFixture.project) {
            val methodCall = listAssigment.uastInitializer?.replace(callExpression) ?: kfail("cannot replace!")
            // originally result expected be `a.method()` but we expect to clean up type arguments in other plase
            assertEquals("a.method<Int>()", methodCall.sourcePsi?.parent?.text)
        }

    }

    @Test
    fun `test build lambda from returning a variable`(): Unit = timeoutRunBlocking {
        val context = dummyContextFile()
        val lambda = readAction {
            val localVariable = uastElementFactory.createLocalVariable("a", null, uastElementFactory.createNullLiteral(context), true, context)
            val declarationExpression =
                uastElementFactory.createDeclarationExpression(listOf(localVariable), context)
            val returnExpression = uastElementFactory.createReturnExpression(
                uastElementFactory.createSimpleReference(localVariable, context), false, context
            )
            val block = uastElementFactory.createBlockExpression(listOf(declarationExpression, returnExpression), context)

            assertEquals("""
                UBlockExpression
                    UDeclarationsExpression
                        ULocalVariable (name = a)
                            ULiteralExpression (value = null)
                    UReturnExpression
                        USimpleNameReferenceExpression (identifier = a)
            """.trimIndent(), block.asRecursiveLogString().trim())


            val lambda = uastElementFactory.createLambdaExpression(listOf(), block, context) ?: kfail("cannot create lambda expression")
            assertEquals("{ val a = null\na }", lambda.sourcePsi?.text)
            lambda
        }

        val inVarInitializer = lambda.putIntoVarInitializer()
        readAction {
            assertEquals("""
                ULambdaExpression
                    UBlockExpression
                        UDeclarationsExpression
                            ULocalVariable (name = a)
                                ULiteralExpression (value = null)
                        UReturnExpression
                            USimpleNameReferenceExpression (identifier = a)
            """.trimIndent(), inVarInitializer.asRecursiveLogString().trim())
        }
    }

    @Test
    fun `test expand oneline lambda`(): Unit = timeoutRunBlocking {

        val context = dummyContextFile()
        val parameters = listOf(UParameterInfo(PsiTypes.intType(), "a"))
        val oneLineLambda = readAction {
            with(uastElementFactory) {
                createLambdaExpression(
                    parameters,
                    createBinaryExpression(
                        createSimpleReference("a", context),
                        createSimpleReference("a", context),
                        UastBinaryOperator.PLUS, context
                    )!!, context
                )!!
            }
        }.putIntoVarInitializer()

        val lambda = readAction {
            val lambdaReturn = (oneLineLambda.body as UBlockExpression).expressions.single()

            val lambda = with(uastElementFactory) {
                createLambdaExpression(
                    parameters,
                    createBlockExpression(
                        listOf(
                            createCallExpression(
                              null,
                              "println",
                              listOf(createSimpleReference("a", context)),
                              PsiTypes.voidType(),
                              UastCallKind.METHOD_CALL,
                              context
                            )!!,
                            lambdaReturn
                        ),
                        context
                    ), context
                )!!
            }

            assertEquals("{ a: kotlin.Int -> println(a)\na + a }", lambda.sourcePsi?.text)
            lambda
        }

        val inVarInitializer = lambda.putIntoVarInitializer()
        readAction {
            assertEquals("""
                ULambdaExpression
                    UParameter (name = a)
                        UAnnotation (fqName = org.jetbrains.annotations.NotNull)
                    UBlockExpression
                        UCallExpression (kind = UastCallKind(name='method_call'), argCount = 1))
                            UIdentifier (Identifier (println))
                            USimpleNameReferenceExpression (identifier = a)
                        UReturnExpression
                            UBinaryExpression (operator = +)
                                USimpleNameReferenceExpression (identifier = a)
                                USimpleNameReferenceExpression (identifier = a)
            """.trimIndent(), inVarInitializer.asRecursiveLogString().trim())
        }
    }
}
