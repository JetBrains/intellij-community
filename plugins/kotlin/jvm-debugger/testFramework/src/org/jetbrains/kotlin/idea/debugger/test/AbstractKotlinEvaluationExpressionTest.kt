// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.debugger.test

import com.intellij.debugger.engine.JavaValue
import com.intellij.xdebugger.XDebuggerTestUtil
import com.intellij.xdebugger.XExpression
import com.intellij.xdebugger.XTestEvaluationCallback
import com.intellij.xdebugger.XTestValueNode
import com.intellij.xdebugger.evaluation.EvaluationMode
import com.intellij.xdebugger.frame.XNamedValue
import com.intellij.xdebugger.frame.XStackFrame
import com.intellij.xdebugger.frame.XValue
import com.intellij.xdebugger.frame.XValueContainer
import com.intellij.xdebugger.frame.XValuePlace
import com.intellij.xdebugger.impl.breakpoints.XExpressionImpl
import com.sun.jdi.ArrayReference
import com.sun.jdi.StringReference
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils.findLinesWithPrefixesRemoved
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferences
import org.jetbrains.kotlin.idea.debugger.test.util.iterator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import java.util.concurrent.TimeoutException

private const val NO_EXPRESSION = "<none>"

/**
 * Asserts the text returned by [XValue.calculateEvaluationExpression] for a
 * named node in the Variables view — e.g. the text that fills the Evaluate Expression dialog
 * when that node is selected.
 * ```
 * // VARIABLE_PATH: foo.bar
 * // EVAL_EXPRESSION: foo.bar
 *
 * class Foo(val bar: String)
 *
 * fun main() {
 *     val foo = Foo("baz")
 *     //Breakpoint!
 *     println()
 * }
 * ```
 *
 * `VARIABLE_PATH` is a dot-separated chain of variable / field names rooted in the current stack frame
 * (e.g. `foo` or `foo.bar`), or rooted in the value of a Kotlin watch: `{foo as Foo}.bar`.
 * `EVAL_EXPRESSION` is the text the IDE is expected to fill the Evaluate Expression dialog with, [NO_EXPRESSION] if there is none.
 * If `EVAL_RESULT` is present for each path, the test also evaluates each expression and checks its value
 * ([NO_EXPRESSION] for a path with no expression).
 * An evaluation error is shown as `error: <message>`.
 */
abstract class AbstractKotlinEvaluationExpressionTest(options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions()) {
    protected val kotlinDebugger: KotlinDebuggerTestFixture by kotlinDebuggerTestFixture(options)

    /** Runs the test of [testDataFilePath]. The generated `@Test` methods call it. */
    protected fun runTest(testDataFilePath: String) {
        kotlinDebugger.runTest(javaClass, testDataFilePath, KotlinDebuggerTestRun(::doMultiFileTest, throwExceptionsIfAny = ::throwExceptionsIfAny))
    }

    private val capturedFailures = mutableListOf<Throwable>()

    private fun throwExceptionsIfAny() {
        if (capturedFailures.isNotEmpty()) {
            kotlinDebugger.failUnlessIgnored("Test failed with exceptions:\n${capturedFailures.map { it.message }.joinToString("\n")}")
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun doMultiFileTest(files: TestFiles, preferences: DebuggerPreferences) {
        val expectations = parseExpectations(files.wholeFile.content)
        check(expectations.isNotEmpty()) {
            "No `// VARIABLE_PATH:` / `// EVAL_EXPRESSION:` directives found in ${files.wholeFile.name}"
        }
        for (i in 0..kotlinDebugger.countBreakpointsNumber(files.wholeFile)) {
            kotlinDebugger.doOnBreakpoint {
                kotlinDebugger.processStackFramesOnPooledThread {
                    try {
                        val rootValues = XDebuggerTestUtil.collectChildren(first())
                        for ((path, expected, expectedResult) in expectations) {
                            val target = resolvePath(first(), rootValues, path)
                                ?: error("Could not resolve variable path `$path` from frame children: " +
                                         rootValues.mapNotNull { (it as? XNamedValue)?.name })
                            // The Variables view calculates the value of a node before the user can evaluate the node.
                            XTestValueNode().also { target.computePresentation(it, XValuePlace.TREE) }
                                .waitFor(XDebuggerTestUtil.TIMEOUT_MS.toLong())
                            val expression = evaluationExpression(target)
                            val actual = expression?.expression ?: NO_EXPRESSION
                            assertEquals(
                                expected, actual,
                                "Expected evaluation expression for variable path `$path` to look like: `$expected`, " +
                                        "and got: `$actual`",
                            )
                            if (expression != null && expectedResult != null) {
                                var actualResult: String? = null
                                val callback = object : XTestEvaluationCallback() {
                                    override fun evaluated(result: XValue) {
                                        val value = (result as JavaValue).descriptor.value
                                        actualResult = when (value) {
                                            is StringReference -> value.value()
                                            is ArrayReference -> value.values.joinToString(prefix = "[", postfix = "]")
                                            else -> value.toString()
                                        }
                                        super.evaluated(result)
                                    }
                                }
                                checkNotNull(first().evaluator).evaluate(expression, callback, first().sourcePosition)
                                val result = callback.waitFor(XDebuggerTestUtil.TIMEOUT_MS.toLong())
                                val error = result.second
                                assertEquals(expectedResult, if (error != null) "error: $error" else actualResult, "Wrong value for `$actual`")
                            }
                        }
                    } catch (t: Throwable) {
                        capturedFailures.add(t)
                    } finally {
                        kotlinDebugger.resume(this@doOnBreakpoint)
                    }
                }
            }
        }
    }

    /** The evaluation expression of [value], or `null` if the debugger has none (the promise is rejected or empty). */
    private fun evaluationExpression(value: XValue): XExpression? {
        // the handler keeps an expected rejection from being logged as an error
        val promise = value.calculateEvaluationExpression().onError {}
        return try {
            promise.blockingGet(XDebuggerTestUtil.TIMEOUT_MS)
        } catch (e: TimeoutException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun resolvePath(frame: XStackFrame, roots: List<XValue>, path: String): XValue? {
        val watchEnd = if (path.startsWith("{")) path.indexOf('}') else -1
        val variables: List<String>
        var current: XValue
        if (watchEnd > 0) {
            current = evaluateWatch(frame, path.substring(1, watchEnd))
            variables = path.substring(watchEnd + 1).removePrefix(".").split('.').filter { it.isNotEmpty() }
        } else {
            val names = path.split('.')
            current = roots.firstOrNull { (it as? XNamedValue)?.name == names[0] } ?: return null
            variables = names.drop(1)
        }
        for (v in variables) {
            current = (current as XValueContainer).iterator().asSequence()
                .filterIsInstance<XValue>()
                .firstOrNull { (it as? XNamedValue)?.name == v } ?: return null
        }
        return current
    }

    private fun evaluateWatch(frame: XStackFrame, text: String): XValue {
        val callback = XTestEvaluationCallback()
        val expression = XExpressionImpl(text, KotlinLanguage.INSTANCE, null, EvaluationMode.EXPRESSION)
        checkNotNull(frame.evaluator).evaluate(expression, callback, frame.sourcePosition)
        val result = callback.waitFor(XDebuggerTestUtil.TIMEOUT_MS.toLong())
        assertNull(result.second, "Cannot evaluate the watch `$text`: ${result.second}")
        return result.first
    }

    private data class Expectation(val path: String, val expression: String, val result: String?)

    private fun parseExpectations(content: String): List<Expectation> {
        val paths = findLinesWithPrefixesRemoved(content, "// VARIABLE_PATH: ")
        val expressions = findLinesWithPrefixesRemoved(content, "// EVAL_EXPRESSION: ")
        val results = findLinesWithPrefixesRemoved(content, "// EVAL_RESULT: ")
        check(paths.size == expressions.size) {
            "Mismatched directive counts: ${paths.size} `// VARIABLE_PATH:` vs " +
            "${expressions.size} `// EVAL_EXPRESSION:` (each path needs its expression on the next line)"
        }
        check(results.isEmpty() || results.size == paths.size) {
            "An `EVAL_RESULT` directive must exist for each variable path"
        }
        return paths.indices.map { Expectation(paths[it], expressions[it], results.getOrNull(it)) }
    }
}
