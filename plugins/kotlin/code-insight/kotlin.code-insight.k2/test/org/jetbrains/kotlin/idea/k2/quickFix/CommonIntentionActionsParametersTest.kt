// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.quickFix

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.lang.jvm.actions.ChangeParametersRequest
import com.intellij.lang.jvm.actions.ExpectedParameter
import com.intellij.lang.jvm.actions.annotationRequest
import com.intellij.lang.jvm.actions.createChangeParametersActions
import com.intellij.lang.jvm.actions.expectedParameter
import com.intellij.lang.jvm.actions.intAttribute
import com.intellij.lang.jvm.actions.setMethodParametersRequest
import com.intellij.lang.jvm.types.JvmType
import com.intellij.psi.PsiType
import com.intellij.psi.PsiTypes
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndGet
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.uast.UMethod
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class CommonIntentionActionsParametersTest {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)
    private val project get() = myFixture.project

    @BeforeEach
    fun setUp() {
        myFixture.configureByText("Anno.kt", "annotation class Anno(val i: Int)")
        myFixture.configureByText("ClassRef.kt", "annotation class ClassRef(val klass: KClass<*>)")
        myFixture.configureByText("Root.kt", "annotation class Root(val children: Array<Child>")
        myFixture.configureByText("Child.kt", "annotation class Child(val s: String)")
    }

    @OptIn(KaAllowAnalysisOnEdt::class)
    @Test
    fun testSetParameters() {
        myFixture.configureByText(
            "foo.kt",
            """
            class Foo {
                fun ba<caret>r() {}
            }
            """.trimIndent()
        )

        myFixture.launchAction(
            runInEdtAndGet {
                allowAnalysisOnEdt {
                    createChangeParametersActions(
                        myFixture.atCaret<UMethod>().javaPsi,
                        setMethodParametersRequest(
                            linkedMapOf<String, JvmType>(
                                "i" to PsiTypes.intType(),
                                "file" to PsiType.getTypeByName("java.io.File", project, myFixture.file.resolveScope)
                            ).entries
                        )
                    ).findWithText("Change method parameters to '(i: Int, file: File)'")
                }
            }
        )
        myFixture.checkResult(
            """
            import java.io.File

            class Foo {
                fun bar(i: Int, file: File) {}
            }
            """.trimIndent(),
            true
        )
    }

    @OptIn(KaAllowAnalysisOnEdt::class)
    @Test
    fun testSetConstructorParameters() {
        myFixture.configureByText(
            "foo.kt",
            """
           class Foo(<caret>) {
           }
           """.trimIndent()
        )

        val action = runInEdtAndGet {
            allowAnalysisOnEdt {
                createChangeParametersActions(
                    myFixture.atCaret<UMethod>().javaPsi,
                    setMethodParametersRequest(
                        linkedMapOf<String, JvmType>(
                            "i" to PsiTypes.intType(),
                            "file" to PsiType.getTypeByName("java.io.File", project, myFixture.file.resolveScope)
                        ).entries
                    )
                ).find { it.text.contains("Change signature of Foo") }
            }
        }
        if (action == null) fail<Nothing>("Change signature intention not found")
        myFixture.launchAction(action)
        myFixture.checkResult(
            """
        import java.io.File

        class Foo(i: Int, file: File) {
        }
        """.trimIndent(),
            true
        )
    }

    @Test
    fun testAddParameterToTheEnd() {
        myFixture.configureByText(
            "foo.kt",
            """
            class Foo {
                fun ba<caret>r(@Anno(3) a: Int) {}
            }
            """.trimIndent()
        )

        runParametersTransformation("Change method parameters to '(a: Int, file: File)'") { currentParameters ->
            currentParameters + expectedParameter(
                PsiType.getTypeByName("java.io.File", project, myFixture.file.resolveScope), "file",
                listOf(annotationRequest("Anno", intAttribute("i", 8)))
            )
        }

        myFixture.checkResult(
            """
            import java.io.File

            class Foo {
                fun bar(@Anno(3) a: Int, @Anno(i = 8) file: File) {}
            }
            """.trimIndent(), true
        )
    }


    @Test
    fun testAddParameterToTheBeginning() {
        myFixture.configureByText(
            "foo.kt",
            """
            class Foo {
                fun ba<caret>r(@Anno(3) a: Int) {}
            }
            """.trimIndent()
        )

        runParametersTransformation("Change method parameters to '(file: File, a: Int)'") { currentParameters ->
            listOf(
                expectedParameter(
                    PsiType.getTypeByName("java.io.File", project, myFixture.file.resolveScope), "file",
                    listOf(annotationRequest("Anno", intAttribute("i", 8)))
                )
            ) + currentParameters
        }

        myFixture.checkResult(
            """
            import java.io.File

            class Foo {
                fun bar(@Anno(i = 8) file: File, @Anno(3) a: Int) {}
            }
            """.trimIndent(), true
        )
    }

    @Test
    fun testReplaceInTheMiddle() {
        myFixture.configureByText(
            "foo.kt",
            """
            class Foo {
                fun ba<caret>r(@Anno(1) a: Int, @Anno(2) b: Int, @Anno(3) c: Int) {}
            }
            """.trimIndent()
        )

        runParametersTransformation("Change method parameters to '(a: Int, file: File, c: Int)'") { currentParameters ->
            ArrayList<ExpectedParameter>(currentParameters).apply {
                this[1] = expectedParameter(
                    PsiType.getTypeByName("java.io.File", project, myFixture.file.resolveScope), "file",
                    listOf(annotationRequest("Anno", intAttribute("i", 8)))
                )
            }
        }

        myFixture.checkResult(
            """
            import java.io.File

            class Foo {
                fun bar(@Anno(1) a: Int, @Anno(i = 8) file: File, @Anno(3) c: Int) {}
            }
            """.trimIndent(), true
        )
    }

    @Test
    fun testChangeTypeWithComplexAnnotations() {
        myFixture.configureByText(
            "foo.kt",
            """
            class Foo {
                fun ba<caret>r(@Anno(1) @Root([Child("a"), Child("b")]) a: Int) {}
            }
            """.trimIndent()
        )

        runParametersTransformation("Change method parameters to '(a: Long)'") { currentParameters ->
            ArrayList<ExpectedParameter>(currentParameters).apply {
                this[0] = expectedParameter(PsiTypes.longType(), this[0].semanticNames.first(), this[0].expectedAnnotations)
            }
        }

        myFixture.checkResult(
            """
            class Foo {
                fun bar(@Anno(i = 1) @Root(children = [Child(s = "a"), Child(s = "b")]) a: Long) {}
            }
            """.trimIndent(), true
        )
    }

    @OptIn(KaAllowAnalysisOnEdt::class)
    private fun runParametersTransformation(
        actionName: String,
        transformation: (List<ChangeParametersRequest.ExistingParameterWrapper>) -> List<ExpectedParameter>
    ) {
        myFixture.launchAction(
            runInEdtAndGet {
                val psiMethod = myFixture.atCaret<UMethod>().javaPsi
                val currentParameters = psiMethod.parameters.map { ChangeParametersRequest.ExistingParameterWrapper(it) }
                allowAnalysisOnEdt {
                    createChangeParametersActions(
                        psiMethod,
                        SimpleChangeParametersRequest(
                            transformation(currentParameters)
                        )
                    ).findWithText(actionName)
                }
            }
        )
    }

    private fun List<IntentionAction>.findWithText(text: String): IntentionAction =
        this.filter { it.isAvailable(myFixture.project, myFixture.editor, myFixture.file) }.firstOrNull { it.text == text }
            ?: fail("intention with text '$text' was not found, only ${this.joinToString { "\"${it.text}\"" }} available")

    companion object {
        private val projectFixture = lightJavaProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk())
    }
}

private class SimpleChangeParametersRequest(private val list: List<ExpectedParameter>) : ChangeParametersRequest {
    override fun getExpectedParameters(): List<ExpectedParameter> = list

    override fun isValid(): Boolean = true
}