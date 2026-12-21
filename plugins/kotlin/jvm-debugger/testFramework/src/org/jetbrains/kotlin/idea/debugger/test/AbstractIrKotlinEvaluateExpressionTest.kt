// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.test

import com.intellij.debugger.engine.ContextUtil
import com.intellij.debugger.engine.JavaValue
import com.intellij.debugger.engine.SuspendContextImpl
import com.intellij.debugger.engine.events.SuspendContextCommandImpl
import com.intellij.debugger.engine.evaluation.CodeFragmentFactory
import com.intellij.debugger.engine.evaluation.CodeFragmentKind
import com.intellij.debugger.engine.evaluation.EvaluateException
import com.intellij.debugger.engine.evaluation.TextWithImportsImpl
import com.intellij.debugger.engine.evaluation.expression.EvaluatorBuilderImpl
import com.intellij.debugger.engine.executeOnDMT
import com.intellij.debugger.impl.DebuggerContextImpl
import com.intellij.debugger.impl.DebuggerContextImpl.createDebuggerContext
import com.intellij.debugger.impl.DebuggerUtilsImpl
import com.intellij.debugger.memory.utils.InstanceJavaValue
import com.intellij.debugger.memory.utils.InstanceValueDescriptor
import com.intellij.debugger.settings.DebuggerSettings
import com.intellij.debugger.ui.tree.render.NodeRenderer
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.xdebugger.XDebuggerTestUtil
import com.intellij.xdebugger.frame.XValue
import com.intellij.xdebugger.frame.XValueModifier.XModificationCallback
import com.intellij.xdebugger.impl.breakpoints.XExpressionImpl
import com.intellij.xdebugger.impl.ui.tree.ValueMarkup
import com.sun.jdi.ObjectReference
import com.sun.jdi.request.EventRequest
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.concurrency.await
import org.jetbrains.eval4j.ObjectValue
import org.jetbrains.eval4j.Value
import org.jetbrains.eval4j.jdi.asValue
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils.findLinesWithPrefixesRemoved
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils.findStringWithPrefixes
import org.jetbrains.kotlin.idea.debugger.core.CodeFragmentContextTuner
import org.jetbrains.kotlin.idea.debugger.evaluate.DebugContextProvider
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferenceKeys
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferences
import org.jetbrains.kotlin.idea.debugger.test.util.FramePrinter
import org.jetbrains.kotlin.idea.debugger.test.util.SteppingInstruction
import org.jetbrains.kotlin.idea.test.KotlinBaseTest
import org.jetbrains.kotlin.test.TargetBackend
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private data class CodeFragment(val text: String, val result: String, val kind: CodeFragmentKind)

private data class DebugLabel(val name: String, val localName: String)

private data class Assignment(val variableName: String, val expression: String)

private data class RendererChoice(val variableName: String, val rendererName: String)

private class EvaluationTestData(
    val instructions: List<SteppingInstruction>,
    val fragments: List<CodeFragment>,
    val debugLabels: List<DebugLabel>,
    val assignments: List<Assignment>,
    val rendererChoices: List<RendererChoice>
)

/**
 * The base of the generated evaluate expression tests.
 * The `IGNORE_BACKEND` directive of the test data file applies to the JVM backend.
 */
abstract class AbstractIrKotlinEvaluateExpressionTest(options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions()) {
    private companion object {
        /** The renderer name in `VIEW_AS` that resets the choice of the user. */
        const val AUTO_RENDERER_NAME = "Auto"
        private val ID_PART_REGEX = "id=[0-9]*".toRegex()
        private val NON_WORD_REGEX = "\\W".toRegex()
    }

    protected val kotlinDebugger: KotlinDebuggerTestFixture by kotlinDebuggerTestFixture(options.withTargetBackend(TargetBackend.JVM))

    private val compileWithK2 = options.compileWithK2

    private var isMultipleBreakpointsTest = false
    private var isFrameTest = false

    private var originalEnableKotlinEvaluatorInJavaContext: Boolean = false

    @BeforeEach
    fun setUpEvaluation() {
        allowEvaluationInJavaContext()
        // A return value node would add a variable to the printed frame.
        kotlinDebugger.debugger.setSettingForTest(
            { DebuggerSettings.getInstance().WATCH_RETURN_VALUES }, { DebuggerSettings.getInstance().WATCH_RETURN_VALUES = it }, false
        )
        kotlinDebugger.debugger.atDebuggerTearDown { restoreEvaluationInJavaContext() }
    }

    private fun allowEvaluationInJavaContext() {
        Registry.get("debugger.enable.kotlin.evaluator.in.java.context").let {
            originalEnableKotlinEvaluatorInJavaContext = it.asBoolean()
            it.setValue(true)
        }
    }

    private fun restoreEvaluationInJavaContext() {
        Registry.get("debugger.enable.kotlin.evaluator.in.java.context")
            .setValue(originalEnableKotlinEvaluatorInJavaContext)
    }


    private val exceptions = ConcurrentHashMap<String, Throwable>()

    /** Runs [test] for [testDataFilePath]. The generated `@Test` methods call it. */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        test(testDataFilePath)
    }

    /** Runs the test of [testDataFilePath] with one breakpoint. A generated `@Test` method of a model without a test method calls it. */
    protected fun runTest(testDataFilePath: String) {
        doTest(testDataFilePath)
    }

    fun doSingleBreakpointTest(path: String) {
        isMultipleBreakpointsTest = false
        doTest(path)
    }

    fun doJvmMultiModuleTest(path: String) {
        isMultipleBreakpointsTest = false
        doTest(path)
    }

    fun doMultipleBreakpointsTest(path: String) {
        isMultipleBreakpointsTest = true
        doTest(path)
    }

    private fun doTest(path: String) {
        kotlinDebugger.runTest(javaClass, path, KotlinDebuggerTestRun(::doMultiFileTest, throwExceptionsIfAny = ::throwExceptionsIfAny))
    }

    private fun doMultiFileTest(files: TestFiles, preferences: DebuggerPreferences) {
        val wholeFile = files.wholeFile

        val instructions = SteppingInstruction.parse(wholeFile)
        val expressions = loadExpressions(wholeFile)
        val blocks = loadCodeBlocks(files.originalFile)
        val debugLabels = loadDebugLabels(wholeFile)
        val assignments = loadAssignments(wholeFile)
        val rendererChoices = loadRendererChoices(wholeFile)

        val data = EvaluationTestData(instructions, expressions + blocks, debugLabels, assignments, rendererChoices)

        isFrameTest = preferences[DebuggerPreferenceKeys.PRINT_FRAME]

        if (isMultipleBreakpointsTest) {
            performMultipleBreakpointTest(data)
        } else {
            performSingleBreakpointTest(data)
        }
    }

    private fun performSingleBreakpointTest(data: EvaluationTestData) {
        kotlinDebugger.process(data.instructions)

        kotlinDebugger.doOnBreakpoint {
            val suspendContext = this
            executeOnDMT(suspendContext) {
                try {
                    createDebugLabels(data.debugLabels)
                } catch (e: Throwable) {
                    printFrameIfNeeded(suspendContext) {
                        kotlinDebugger.resume(this)
                    }
                    throw e
                }

                changeVariables(suspendContext, data.assignments, data.rendererChoices) {
                    try {
                        for ((expression, expected, kind) in data.fragments) {
                            mayThrow(expression) {
                                if (kotlinDebugger.wasUsedOnlyDefaultSuspendPolicy) {
                                    // It would be more correct to extract the policy from the breakpoint declaration (in test),
                                    // but it is not a very easy task
                                    assertEquals(EventRequest.SUSPEND_ALL, suspendPolicy, "Invalid suspend policy on breakpoint")
                                }
                                evaluate(this, expression, kind, expected)
                            }
                        }
                    } finally {
                        printFrameIfNeeded(this) {
                            kotlinDebugger.resume(this)
                        }
                    }
                }
            }
        }

        kotlinDebugger.finish()
    }

    private fun printFrameIfNeeded(suspendContext: SuspendContextImpl, completion: SuspendContextImpl.() -> Unit) {
        if (!isFrameTest) {
            completion(suspendContext)
            return
        }
        kotlinDebugger.printFrame(suspendContext, completion)
    }

    /**
     * Changes the top frame variables with the Set Value and the View As actions of the variables view.
     * Then runs [completion] in a new command.
     */
    private fun changeVariables(
        suspendContext: SuspendContextImpl,
        assignments: List<Assignment>,
        rendererChoices: List<RendererChoice>,
        completion: SuspendContextImpl.() -> Unit
    ) {
        if (assignments.isEmpty() && rendererChoices.isEmpty()) {
            completion(suspendContext)
            return
        }

        // The Kotlin evaluator of the new values gets the debugger context from the context element
        val debuggerContext = createEvaluationDebuggerContext(suspendContext)
        val contextElement = runReadAction { debuggerContext.getContextElement() }
        DebugContextProvider.supplyTestDebugContext(contextElement!!, debuggerContext)
        tuneContextElement(debuggerContext)?.let { DebugContextProvider.supplyTestDebugContext(it, debuggerContext) }

        kotlinDebugger.processStackFramesOnPooledThread {
            val variables = XDebuggerTestUtil.collectChildren(first())
            for ((variableName, expression) in assignments) {
                mayThrow("$variableName = $expression") {
                    val variable = findVariable(variables, variableName)
                    // The variables view allows Set Value only after it shows the value
                    XDebuggerTestUtil.computePresentation(variable)
                    val modifier = variable.modifier ?: error("The value of $variableName cannot be set")
                    val result = CompletableFuture<Unit>()
                    modifier.setValue(XExpressionImpl(expression, KotlinLanguage.INSTANCE, null), object : XModificationCallback {
                        override fun valueModified() {
                            result.complete(Unit)
                        }

                        override fun errorOccurred(errorMessage: String) {
                            result.completeExceptionally(AssertionError("Cannot set $variableName = $expression: $errorMessage"))
                        }
                    })
                    result.get(XDebuggerTestUtil.TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
                }
            }
            for ((variableName, rendererName) in rendererChoices) {
                mayThrow("$variableName as $rendererName") {
                    val variable = findVariable(variables, variableName) as JavaValue
                    XDebuggerTestUtil.computePresentation(variable)
                    val options = viewAsOptions(suspendContext, variable)
                    kotlinDebugger.print("View As options of $variableName: ${options.joinToString { it.name }}\n", ProcessOutputTypes.SYSTEM)
                    // "Auto" resets the choice, as the Auto action of View As does
                    val renderer = if (rendererName == AUTO_RENDERER_NAME) null
                    else options.find { it.name == rendererName }
                        ?: error("View As does not offer the renderer $rendererName, only ${options.map { it.name }}")
                    selectRenderer(suspendContext, variable, renderer)
                    kotlinDebugger.print("View as $rendererName:\n" + FramePrinter(suspendContext).print(variable), ProcessOutputTypes.SYSTEM)
                }
            }
            suspendContext.managerThread.schedule(object : SuspendContextCommandImpl(suspendContext) {
                override fun contextAction(suspendContext: SuspendContextImpl) {
                    completion(suspendContext)
                }

                override fun commandCancelled() = error(message = "Test was cancelled")
            })
        }
    }

    /** Returns the renderers that the View As action of the variables view offers for [variable]. */
    private fun viewAsOptions(suspendContext: SuspendContextImpl, variable: JavaValue): List<NodeRenderer> {
        val options = CompletableFuture<List<NodeRenderer>>()
        suspendContext.managerThread.schedule(object : SuspendContextCommandImpl(suspendContext) {
            override fun contextAction(suspendContext: SuspendContextImpl) {
                variable.evaluationContext.debugProcess.getApplicableRenderers(variable.descriptor.type)
                    .whenComplete { renderers, error -> if (error != null) options.completeExceptionally(error) else options.complete(renderers) }
            }

            override fun commandCancelled() {
                options.completeExceptionally(IllegalStateException("The command was cancelled"))
            }
        })
        return options.get(XDebuggerTestUtil.TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
    }

    /**
     * Selects [renderer] for [variable] with the View As action of the variables view.
     * Then the debugger computes the value again, as it does after a step.
     */
    private fun selectRenderer(suspendContext: SuspendContextImpl, variable: JavaValue, renderer: NodeRenderer?) {
        val done = CompletableFuture<Unit>()
        suspendContext.managerThread.schedule(object : SuspendContextCommandImpl(suspendContext) {
            override fun contextAction(suspendContext: SuspendContextImpl) {
                variable.descriptor.setRenderer(renderer)
                variable.descriptor.setContext(variable.evaluationContext)
                done.complete(Unit)
            }

            override fun commandCancelled() {
                done.completeExceptionally(IllegalStateException("The command was cancelled"))
            }
        })
        done.get(XDebuggerTestUtil.TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
    }

    /**
     * Finds a variable by [path], for example `x`, `x[1]` for an element of the array `x`, or `x.y` for the field `y` of `x`.
     */
    private fun findVariable(variables: List<XValue>, path: String): XValue {
        val child = Regex("""(.+)(?:\.(\w+)|\[(\d+)])""").matchEntire(path) ?: return XDebuggerTestUtil.findVar(variables, path)
        val parent = findVariable(variables, child.groupValues[1])
        XDebuggerTestUtil.computePresentation(parent)
        val childName = child.groupValues[2].ifEmpty { child.groupValues[3] }
        return XDebuggerTestUtil.findVar(XDebuggerTestUtil.collectChildren(parent), childName)
    }

    private fun performMultipleBreakpointTest(data: EvaluationTestData) {
        for ((expression, expected) in data.fragments) {
            kotlinDebugger.doOnBreakpoint {
                mayThrow(expression) {
                    try {
                        evaluate(this, expression, CodeFragmentKind.EXPRESSION, expected)
                    } finally {
                        printFrameIfNeeded(this) { kotlinDebugger.resume(this) }
                    }
                }
            }
        }
        kotlinDebugger.finish()
    }

    private fun evaluate(suspendContext: SuspendContextImpl, text: String, codeFragmentKind: CodeFragmentKind, expectedResult: String?) {
        val textWithImports = TextWithImportsImpl(codeFragmentKind, text, "", KotlinFileType.INSTANCE)
        return evaluate(suspendContext, textWithImports, expectedResult)
    }

    private fun evaluate(suspendContext: SuspendContextImpl, item: TextWithImportsImpl, expectedResult: String?) {
        val evaluationContext = kotlinDebugger.evaluationContext
        val sourcePosition = ContextUtil.getSourcePosition(suspendContext)

        val debuggerContext = createEvaluationDebuggerContext(suspendContext)
        val contextElement = tuneContextElement(debuggerContext)!!

        val codeFragmentFactory = CodeFragmentFactory.EXTENSION_POINT_NAME.extensions
            .first { it.fileType == KotlinFileType.INSTANCE }

        assert(codeFragmentFactory.isContextAccepted(contextElement)) {
            val text = runReadAction { contextElement.text }
            "KotlinCodeFragmentFactory should be accepted for context element otherwise default evaluator will be called. " +
                    "ContextElement = $text"
        }

        DebugContextProvider.supplyTestDebugContext(contextElement, debuggerContext)

        with(kotlinDebugger) { suspendContext.runActionInSuspendCommand {
            try {
                val evaluator = runReadAction {
                    EvaluatorBuilderImpl.build(
                        item,
                        contextElement,
                        sourcePosition,
                        kotlinDebugger.debugger.project
                    )
                }

                val value = evaluator.evaluate(evaluationContext)
                val actualResult = value.asValue().asString()
                if (expectedResult != null) {
                    assertEquals(
                        expectedResult, actualResult,
                        "Evaluate expression returns wrong result for ${item.text}:\n" +
                                "expected = $expectedResult\n" +
                                "actual   = $actualResult\n",
                    )
                }
            } catch (e: EvaluateException) {
                val actualMessage = e.message?.replaceFirst(
                    ID_PART_REGEX,
                    "id=ID"
                )

                // Remove any non-word characters to allow trivial differences in punctuation.
                assertEquals(
                    expectedResult?.replace(NON_WORD_REGEX, ""),
                    actualMessage?.replace(NON_WORD_REGEX, ""),
                    "Evaluate expression throws wrong exception for ${item.text}:\n" +
                            "expected = $expectedResult\n" +
                            "actual   = $actualMessage\n",
                )
            }
        } }
    }

    private fun createEvaluationDebuggerContext(suspendContext: SuspendContextImpl): DebuggerContextImpl {
        // Default test debuggerContext doesn't provide a valid stackFrame so we have to create one more for evaluation purposes.
        val frameProxy = suspendContext.frameProxy
        val threadProxy = frameProxy?.threadProxy()
        val debuggerContext = createDebuggerContext(kotlinDebugger.debuggerSession, suspendContext, threadProxy, frameProxy)
        debuggerContext.initCaches()
        return debuggerContext
    }

    private fun tuneContextElement(debuggerContext: DebuggerContextImpl): PsiElement? = runReadAction {
        CodeFragmentContextTuner.getInstance().tuneContextElement(debuggerContext.getContextElement())
    }

    private fun mayThrow(expression: String, f: () -> Unit) {
        try {
            f()
        } catch (e: Throwable) {
            exceptions[expression] = e
        }
    }

    private fun throwExceptionsIfAny() {
        if (exceptions.isNotEmpty()) {
            if (!kotlinDebugger.isTestIgnored()) {
                for (exc in exceptions.values) {
                    exc.printStackTrace()
                }
            }
            val expressionsText = exceptions.entries.joinToString("\n") { (k, v) -> "expression: $k, exception: ${v.message}" }
            kotlinDebugger.failUnlessIgnored("Test failed:\n$expressionsText")
        }
    }

    private fun Value.asString(): String {
        if (this is ObjectValue && this.value is ObjectReference) {
            return this.toString().replaceFirst(ID_PART_REGEX, "id=ID")
        }
        return this.toString()
    }

    private fun loadExpressions(testFile: KotlinBaseTest.TestFile): List<CodeFragment> {
        val directives = findLinesWithPrefixesRemoved(testFile.content, "// EXPRESSION: ")

        val expected = findLinesWithPrefixesRemoved(testFile.content, "// RESULT: ")
        assert(directives.size == expected.size) { "Sizes of test directives are different" }

        fun findSpecificExpected(testDirective: String): List<String> {
            val specificExpected = findLinesWithPrefixesRemoved(testFile.content, "// $testDirective: ")
            assert(specificExpected.isEmpty() || expected.size == specificExpected.size) {
                "A '$testDirective' directive must exist below each 'RESULT' directive"
            }
            return specificExpected
        }

        val expectedK2Compiler = findSpecificExpected("RESULT_K2_COMPILER")
        val expectedK2Ide = findSpecificExpected("RESULT_K2_IDE")

        val effectiveExpected = when {
            compileWithK2 && expectedK2Compiler.isNotEmpty() -> expectedK2Compiler
            expectedK2Ide.isNotEmpty() -> expectedK2Ide
            else -> expected
        }

        return directives.zip(effectiveExpected).map { (text, result) -> CodeFragment(text, result, CodeFragmentKind.EXPRESSION) }
    }

    private fun loadCodeBlocks(wholeFile: File): List<CodeFragment> {
        val regexp = (Regex.escape(wholeFile.name) + ".fragment\\d*").toRegex()
        val fragmentFiles = wholeFile.parentFile.listFiles { _, name -> regexp.matches(name) } ?: emptyArray()

        val codeFragments = mutableListOf<CodeFragment>()

        for (fragmentFile in fragmentFiles) {
            val contents = FileUtil.loadFile(fragmentFile, true)
            val value = findStringWithPrefixes(contents, "// RESULT: ") ?: error("'RESULT' directive is missing in $fragmentFile")
            codeFragments += CodeFragment(contents, value, CodeFragmentKind.CODE_BLOCK)
        }

        return codeFragments
    }

    private fun loadDebugLabels(testFile: KotlinBaseTest.TestFile): List<DebugLabel> {
        return findLinesWithPrefixesRemoved(testFile.content, "// DEBUG_LABEL: ")
            .map { text ->
                val labelParts = text.split("=")
                assert(labelParts.size == 2) { "Wrong format for DEBUG_LABEL directive: // DEBUG_LABEL: {localVariableName} = {labelText}" }

                val localName = labelParts[0].trim()
                val name = labelParts[1].trim()
                DebugLabel(name, localName)
            }
    }

    private fun loadAssignments(testFile: KotlinBaseTest.TestFile): List<Assignment> {
        return findLinesWithPrefixesRemoved(testFile.content, "// SET_VALUE: ")
            .map { text ->
                val parts = text.split("=", limit = 2)
                assert(parts.size == 2) { "Wrong format for SET_VALUE directive: // SET_VALUE: {localVariableName} = {expression}" }
                Assignment(parts[0].trim(), parts[1].trim())
            }
    }

    private fun loadRendererChoices(testFile: KotlinBaseTest.TestFile): List<RendererChoice> {
        return findLinesWithPrefixesRemoved(testFile.content, "// VIEW_AS: ")
            .map { text ->
                val parts = text.split("=", limit = 2)
                assert(parts.size == 2) { "Wrong format for VIEW_AS directive: // VIEW_AS: {localVariableName} = {rendererName}" }
                RendererChoice(parts[0].trim(), parts[1].trim())
            }
    }

    private suspend fun createDebugLabels(labels: List<DebugLabel>) {
        if (labels.isEmpty()) {
            return
        }

        val evaluationContext = kotlinDebugger.evaluationContext
        val debugProcess = kotlinDebugger.debugProcess
        val valueMarkers = checkNotNull(DebuggerUtilsImpl.getValueMarkers(debugProcess))

        for ((name, localName) in labels) {
            val localVariable = evaluationContext.frameProxy!!.visibleVariableByName(localName)
            assert(localVariable != null) { "Cannot find localVariable for label: name = $localName" }

            val localVariableValue = evaluationContext.frameProxy!!.getValue(localVariable) as? ObjectReference
            assert(localVariableValue != null) { "Local variable $localName should be an ObjectReference" }

            // just need a wrapper XValue to pass into markValue
            val instanceValue = InstanceJavaValue(
                InstanceValueDescriptor(kotlinDebugger.debugger.project, localVariableValue),
                evaluationContext,
                debugProcess.xdebugProcess?.nodeManager
            )
            val marked = withTimeoutOrNull(XDebuggerTestUtil.TIMEOUT_MS.toLong()) {
                valueMarkers.markValue(instanceValue, ValueMarkup(name, null, name)).await()
                true
            }
            assertTrue(marked == true, "Timed out marking $localName")
        }
    }
}
