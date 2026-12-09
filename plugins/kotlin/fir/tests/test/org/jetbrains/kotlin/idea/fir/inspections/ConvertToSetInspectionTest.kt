// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.inspections

import com.intellij.codeInsight.intention.EmptyIntentionAction
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeInsight.inspections.ConvertArgumentToSetInspection
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class ConvertToSetInspectionTest15 {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun `test regular minus`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        runTests(
        receiverTypes = listOf("Iterable<Int>", "Set<Int>", "Sequence<Int>"),
        functionNames = listOf("minus"),
        argumentTypes = listOf("Iterable<Int>", "Sequence<Int>", "Array<Int>", "ArrayList<Int>"),
        generator = ::generateFunctionCall
    )
    }

    @Test
    fun `test regular minus no conversion`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        runTests(
        receiverTypes = listOf("Iterable<Int>", "Set<Int>", "Sequence<Int>"),
        functionNames = listOf("minus"),
        argumentTypes = listOf("Set<Int>", "HashSet<Int>, MutableSet<Int>"),
        generator = { parameters -> generateFunctionCall(parameters, applyConversion = false) }
    )
    }

    @Test
    fun `test infix minus`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        runTests(
        receiverTypes = listOf(
            "Iterable<Int>", "Set<Int>", "Sequence<Int>",
            "Map<Int, String>", "MutableMap<Int, String>"
        ),
        functionNames = listOf("-"),
        argumentTypes = listOf("Iterable<Int>", "List<Int>", "Sequence<Int>", "Array<Int>", "ArrayList<Int>"),
        generator = ::generateInfixFunctionCall
    )
    }

    @Test
    fun `test infix minus no conversion`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        runTests(
        receiverTypes = listOf(
            "Iterable<Int>", "Set<Int>", "Sequence<Int>",
            "Map<Int, String>", "MutableMap<Int, String>"
        ),
        functionNames = listOf("-"),
        argumentTypes = listOf("Set<Int>", "HashSet<Int>, MutableSet<Int>"),
        generator = { parameters -> generateInfixFunctionCall(parameters, applyConversion = false) }
    )
    }

    @Test
    fun `test intersect and subtract for generic types`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        runTests(
        receiverTypes = listOf("Iterable<Int>", "Set<Int>", "Array<Int>", "ArrayList<Int>"),
        functionNames = listOf("intersect"),
        argumentTypes = listOf("Iterable<Int>", "Sequence<Int>", "Array<Int>", "List<Int>", "ArrayList<Int>", "java.util.ArrayList<Int>"),
        generator = ::generateFunctionCall
    )
    }

    @Test
    fun `test intersect and subtract for generic types no conversion`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        runTests(
        receiverTypes = listOf("Iterable<Int>", "Set<Int>", "Array<Int>", "ArrayList<Int>"),
        functionNames = listOf("intersect", "subtract"),
        argumentTypes = listOf("Set<Int>", "HashSet<Int>, MutableSet<Int>", "LinkedList<Int>"),
        generator = { parameters -> generateFunctionCall(parameters, applyConversion = false) }
    )
    }

    @Test
    fun `test intersect and subtract for primitive arrays`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val primitiveTypes = listOf("Byte", "Short", "Int", "Long", "Float", "Double", "Boolean", "Char")
        val functions = listOf("intersect", "subtract")
        for (primitiveType in primitiveTypes) {
            for (function in functions) {
                doTest(
                    generateFunctionCall(
                        CodeSampleParameters(
                            "${primitiveType}Array",
                            function,
                            "Iterable<${primitiveType}>"
                        )
                    )
                )
            }
        }
    }

    @Test
    fun `test intersect and subtract for primitive arrays no conversion`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val primitiveTypes = listOf("Byte", "Short", "Int", "Long", "Float", "Double", "Boolean", "Char")
        val functions = listOf("intersect", "subtract")
        for (primitiveType in primitiveTypes) {
            for (function in functions) {
                doTest(
                    generateFunctionCall(
                        CodeSampleParameters(
                            "${primitiveType}Array",
                            function,
                            "Set<${primitiveType}>"
                        ),
                        applyConversion = false
                    )
                )
            }
        }
    }

    @Test
    fun `test MutableCollection removeAll and retainAll`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        runTests(
        receiverTypes = listOf("MutableCollection<Int>", "MutableSet<Int>", "HashSet<Int>"),
        functionNames = listOf("removeAll" , "retainAll"),
        argumentTypes = listOf("Iterable<Int>", "Sequence<Int>", "Array<Int>", "ArrayList<Int>"),
        generator = ::generateFunctionCall
    )
    }

    @Test
    fun `test MutableCollection removeAll and retainAll no conversion`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        runTests(
        receiverTypes = listOf("MutableCollection<Int>", "MutableSet<Int>", "HashSet<Int>"),
        functionNames = listOf("removeAll", "retainAll"),
        argumentTypes = listOf("Set<Int>", "HashSet<Int>, MutableSet<Int>"),
        generator = { parameters -> generateInfixFunctionCall(parameters, applyConversion = false) }
    )
    }

    @Test
    fun `test MutableCollection minusAssign`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val receivers = listOf("MutableCollection<Int>", "MutableSet<Int>", "HashSet<Int>")
        val arguments = listOf("Iterable<Int>", "Sequence<Int>", "Array<Int>", "ArrayList<Int>")
        for (receiver in receivers) {
            for (argument in arguments) {
                doTest(
                    generateInfixFunctionCall(
                        CodeSampleParameters(
                            receiver,
                            "-=",
                            argument
                        )
                    )
                )
            }
        }
    }

    @Test
    fun `test MutableCollection minusAssign no conversion`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val receivers = listOf("MutableCollection<Int>", "MutableSet<Int>", "HashSet<Int>")
        val arguments = listOf("Set<Int>", "HashSet<Int>, MutableSet<Int>")
        for (receiver in receivers) {
            for (argument in arguments) {
                doTest(
                    generateInfixFunctionCall(
                        CodeSampleParameters(
                            receiver,
                            "-=",
                            argument
                        ),
                        applyConversion = false
                    )
                )
            }
        }
    }

    @Test
    fun `test constant initializers no conversion`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val initializers = listOf("arrayOf", "listOf", "setOf", "sequenceOf")
        for (function in initializers) {
            doTest(CodeSample(
                before = """
                    fun f(a: Iterable<Int>) {
                        a - <caret>${function}(1, 2, 3)
                    }
                """.trimIndent(),
                after = null,
                name = "Iterable<Int> - ${function}"
            ))
        }
    }

    @Test
    fun `test empty initializers no conversion`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val initializers = listOf("emptyArray", "emptyList", "emptySet", "emptySequence")
        for (function in initializers) {
            doTest(CodeSample(
                before = """
                    fun f(a: Iterable<Int>) {
                        a - <caret>${function}()
                    }
                """.trimIndent(),
                after = null,
                name = "Iterable<Int> - ${function}"
            ))
        }
    }

    @Test
    fun `test mutable initializers`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val initializers = listOf("arrayListOf", "mutableListOf")
        for (function in initializers) {
            doTest(CodeSample(
                before = """
                    fun f(a: Iterable<Int>) {
                        a - <caret>${function}(1, 2, 3)
                    }
                """.trimIndent(),
                after = """
                    fun f(a: Iterable<Int>) {
                        a - ${function}(1, 2, 3).toSet()
                    }
                """.trimIndent(),
                name = "Iterable<Int> - ${function}"
            ))
        }
    }

    private class CodeSample(
        val before: String,
        val after: String?,
        val name: String
    ) {
        val problemExpected = after != null
    }

    private data class CodeSampleParameters(
        val receiverType: String,
        val functionName: String,
        val argumentType: String
    )

    private suspend fun runTests(
        receiverTypes: List<String>,
        functionNames: List<String>,
        argumentTypes: List<String>,
        generator: (CodeSampleParameters) -> CodeSample
    ) {
        val examples = receiverTypes.flatMap { receiver ->
            functionNames.flatMap { function ->
                argumentTypes.map { argument ->
                    generator(CodeSampleParameters(receiver, function, argument))
                }
            }
        }

        examples.forEach { doTest(it) }
    }

    private suspend fun doTest(sample: CodeSample) {
        val convertArgumentToSetInspection = ConvertArgumentToSetInspection()
        myFixture.enableInspections(convertArgumentToSetInspection)

        assertTrue(sample.before.contains("<caret>"), "${sample.name}: <caret> is missing")

        val fileName = "foo.kt"
        val highlightDescription = KotlinBundle.message("can.convert.argument.to.set")

        withCustomCompilerOptions(sample.before, myFixture.project, myFixture.module) {
            timeoutRunBlocking(timeout = 1.minutes, context = Dispatchers.EDT) { ConfigLibraryUtil.configureKotlinRuntimeAndSdk(myFixture.module, IdeaTestUtil.getMockJdk18()) }
            try {
                myFixture.configureByText(fileName, sample.before)
                val highlightInfos = myFixture.doHighlighting(HighlightSeverity.WEAK_WARNING).filter {
                    it.description == highlightDescription
                }

                assertTrue(
                    sample.problemExpected == highlightInfos.isNotEmpty(),
                    if (!sample.problemExpected)
                        "${sample.name}: No problems should be detected at caret\n" +
                                "Detected problems: ${highlightInfos.joinToString { it.description }}"
                    else
                        "${sample.name}: Expected at least one problem at caret"
                )

                if (sample.problemExpected && highlightInfos.isNotEmpty()) {
                    val localFixActions:MutableList<IntentionAction> = ArrayList()
                    highlightInfos.forEach { info ->
                        info.findRegisteredQuickFix<Any?> { desc, _ ->
                            if (desc.action !is EmptyIntentionAction) {
                                localFixActions.add(desc.action)
                            }
                            null
                        }
                    }

                    assertTrue(
                        localFixActions.isNotEmpty(),
                        "${sample.name}: No fix action found"
                    )

                    val localFixAction = localFixActions.singleOrNull()
                    assertTrue(
                        localFixAction != null,
                        "${sample.name}: More than one fix action found"
                    )

                    if (localFixAction != null) {
                        timeoutRunBlocking(timeout = 1.minutes, context = Dispatchers.EDT) {
                            myFixture.project.executeWriteCommand(localFixAction.text, null) {
                                localFixAction.invoke(myFixture.project, myFixture.editor, myFixture.file)
                            }
                        }

                        if (sample.after != null) {
                            myFixture.checkResult(sample.after)
                        }
                    }
                }
            } finally {
                myFixture.disableInspections(convertArgumentToSetInspection)
            }
        }
    }

    private fun generateFunctionCall(
        parameters: CodeSampleParameters,
        applyConversion: Boolean = true
    ): CodeSample {
        return CodeSample(
            """
                fun f(a: ${parameters.receiverType}, b: ${parameters.argumentType}) {
                    a.${parameters.functionName}(<caret>b)
                }
            """.trimIndent(),
            if (applyConversion)
                """
                    fun f(a: ${parameters.receiverType}, b: ${parameters.argumentType}) {
                        a.${parameters.functionName}(b.toSet())
                    }
                """.trimIndent()
            else null,
            "${parameters.receiverType}.${parameters.functionName}(${parameters.argumentType})"
        )
    }

    private fun generateInfixFunctionCall(
        parameters: CodeSampleParameters,
        applyConversion: Boolean = true
    ): CodeSample {
        return CodeSample(
            """
                fun f(a: ${parameters.receiverType}, b: ${parameters.argumentType}) {
                    a ${parameters.functionName} <caret>b
                }
            """.trimIndent(),
            if (applyConversion)
                """
                    fun f(a: ${parameters.receiverType}, b: ${parameters.argumentType}) {
                        a ${parameters.functionName} b.toSet()
                    }
                """.trimIndent()
            else null,
            "${parameters.receiverType}.${parameters.functionName}(${parameters.argumentType})"
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
