// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.test

import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferences
import org.jetbrains.kotlin.idea.debugger.test.util.SteppingInstruction
import org.jetbrains.kotlin.idea.debugger.test.util.SteppingInstructionKind

/**
 * The base of the generated stepping tests.
 * Each test runs the steps of one kind, or the `// STEP_*` instructions of the test data file for [doCustomTest].
 * A generated class with a name that ends with `SmartStepInto` uses the `// IGNORE_K2_SMART_STEP_INTO` directive in place of `IGNORE_K2`.
 */
abstract class AbstractIrKotlinSteppingTest(options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions()) {
    private enum class Category(val instruction: SteppingInstructionKind?) {
        StepIntoIgnoreFilters(SteppingInstructionKind.StepIntoIgnoreFilters),
        StepInto(SteppingInstructionKind.StepInto),
        StepOut(SteppingInstructionKind.StepOut),
        StepOver(SteppingInstructionKind.StepOver),
        SmartStepInto(SteppingInstructionKind.SmartStepInto),
        Custom(null)
    }

    protected val kotlinDebugger: KotlinDebuggerTestFixture by kotlinDebuggerTestFixture(options.withK2IgnoreDirective { testClass ->
        if (testClass.simpleName.endsWith("SmartStepInto")) "// IGNORE_K2_SMART_STEP_INTO" else IgnoreTests.DIRECTIVES.IGNORE_K2
    })

    private var category: Category? = null

    /** Runs [test] for [testDataFilePath]. The generated `@Test` methods call it. */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        test(testDataFilePath)
    }

    /**
     * Runs the test of [testDataFilePath] without a step category. A generated `@Test` method of a model without a test method calls it.
     * The subclass must override [doMultiFileTest].
     */
    protected fun runTest(testDataFilePath: String) {
        runSteppingTest(testDataFilePath)
    }

    protected fun doStepIntoTest(path: String) = doTest(path, Category.StepInto)
    protected fun doStepOutTest(path: String) = doTest(path, Category.StepOut)
    protected fun doStepOverTest(path: String) = doTest(path, Category.StepOver)
    protected fun doSmartStepIntoTest(path: String) = doTest(path, Category.SmartStepInto)
    protected fun doCustomTest(path: String) = doTest(path, Category.Custom)

    private fun doTest(path: String, category: Category) {
        this.category = category
        runSteppingTest(path)
    }

    /** Runs the test of [path] with the hooks of [createTestRun]. */
    protected open fun runSteppingTest(path: String) {
        kotlinDebugger.runTest(javaClass, path, createTestRun())
    }

    /** The hooks of the test run. */
    protected open fun createTestRun(): KotlinDebuggerTestRun = KotlinDebuggerTestRun(::doMultiFileTest)

    /** Queues the steps of the test. */
    protected open fun doMultiFileTest(files: TestFiles, preferences: DebuggerPreferences) {
        val category = this.category ?: error("Category is not specified")
        val specificKind = category.instruction
        if (specificKind != null) {
            val instruction = SteppingInstruction.parseSingle(files.wholeFile, specificKind)
                ?: SteppingInstruction(specificKind, 1)
            kotlinDebugger.process(listOf(instruction))
        } else {
            val instructions = SteppingInstruction.parse(files.wholeFile)
            kotlinDebugger.process(instructions)
        }
        kotlinDebugger.finish()
    }
}
