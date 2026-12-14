// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.test

import com.intellij.debugger.actions.MethodSmartStepTarget
import com.intellij.debugger.actions.SmartStepTarget
import com.intellij.debugger.engine.BasicStepMethodFilter
import com.intellij.debugger.engine.ContextUtil
import com.intellij.debugger.engine.DebugProcessImpl
import com.intellij.debugger.engine.JavaStackFrame
import com.intellij.debugger.engine.MethodFilter
import com.intellij.debugger.engine.NamedMethodFilter
import com.intellij.debugger.engine.SuspendContextImpl
import com.intellij.debugger.engine.evaluation.EvaluateException
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl
import com.intellij.debugger.engine.events.SuspendContextCommandImpl
import com.intellij.debugger.impl.DebuggerContextImpl
import com.intellij.debugger.impl.JvmSteppingCommandProvider
import com.intellij.debugger.ui.impl.watch.StackFrameDescriptorImpl
import com.intellij.execution.configurations.JavaParameters
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.jarRepository.JarRepositoryManager
import com.intellij.jarRepository.RemoteRepositoryDescription
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.ui.OrderRoot
import com.intellij.psi.PsiElement
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.xdebugger.frame.XStackFrame
import com.intellij.xdebugger.impl.XSourcePositionImpl
import junit.framework.AssertionFailedError
import org.jetbrains.idea.maven.aether.ArtifactKind
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts.loadDependency
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils.areLogErrorsIgnored
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils.isIgnoredTarget
import org.jetbrains.kotlin.idea.debugger.KotlinPositionManager
import org.jetbrains.kotlin.idea.debugger.core.stackFrame.InlineStackTraceCalculator
import org.jetbrains.kotlin.idea.debugger.core.stackFrame.KotlinStackFrame
import org.jetbrains.kotlin.idea.debugger.core.stepping.KotlinSteppingCommandProvider
import org.jetbrains.kotlin.idea.debugger.getContainingMethod
import org.jetbrains.kotlin.idea.debugger.stepping.smartStepInto.KotlinSmartStepIntoHandler
import org.jetbrains.kotlin.idea.debugger.stepping.smartStepInto.KotlinSmartStepTarget
import org.jetbrains.kotlin.idea.debugger.test.util.FramePrinter
import org.jetbrains.kotlin.idea.debugger.test.util.KotlinOutputChecker
import org.jetbrains.kotlin.idea.debugger.test.util.SteppingInstruction
import org.jetbrains.kotlin.idea.debugger.test.util.SteppingInstructionKind
import org.jetbrains.kotlin.idea.debugger.test.util.render
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.KotlinBaseTest
import org.jetbrains.kotlin.idea.test.allKotlinFiles
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.getElementTextWithContext
import org.jetbrains.kotlin.test.InTextDirectivesUtils
import org.jetbrains.kotlin.test.TargetBackend
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import kotlin.io.path.absolutePathString

@Deprecated("Use kotlinDebuggerTestFixture in a JUnit 5 test")
abstract class KotlinDescriptorTestCaseWithStepping : KotlinDescriptorTestCase() {
    companion object {
        //language=RegExp
        const val BAZEL_DEPENDENCY_LABEL_REGEX = """(classes|sources)\((@[a-zA-Z0-9_\-]+//([a-z0-9_\-]+)?:[a-z0-9._\-]+)\)"""
    }

    private val dp: DebugProcessImpl
        get() = debugProcess ?: throw AssertionError("createLocalProcess() should be called before getDebugProcess()")

    @Volatile
    private var myEvaluationContext: EvaluationContextImpl? = null
    val evaluationContext get() = myEvaluationContext!!

    @Volatile
    private var myDebuggerContext: DebuggerContextImpl? = null
    protected open val debuggerContext get() = myDebuggerContext!!

    @Volatile
    private var myCommandProvider: KotlinSteppingCommandProvider? = null
    private val commandProvider get() = myCommandProvider!!

    private val classPath = mutableListOf<String>()

    private val thrownExceptions = mutableListOf<Throwable>()

    protected val agentList = mutableListOf<BazelDependencyLabelDescriptor>()
    override fun assertAllBreakpointsHit() = false

    private fun initContexts(suspendContext: SuspendContextImpl) {
        myEvaluationContext = createEvaluationContext(suspendContext)
        myDebuggerContext = createDebuggerContext(suspendContext)
        myCommandProvider = JvmSteppingCommandProvider.EP_NAME.extensions.firstNotNullOf { it as? KotlinSteppingCommandProvider }
    }

    private fun SuspendContextImpl.getFirstFrame(): KotlinStackFrame? {
        val frameProxy = getFrameProxy(this) ?: return null
        val descriptor = StackFrameDescriptorImpl(frameProxy)
        val frames = if (myInProgress) {
            KotlinPositionManager(debugProcess).createStackFrames(descriptor)
        } else {
            InlineStackTraceCalculator.calculateInlineStackTrace(descriptor)
        }

        return frames?.firstOrNull() as? KotlinStackFrame
    }

    override fun createEvaluationContext(suspendContext: SuspendContextImpl): EvaluationContextImpl? {
        return try {
            val firstFrame = suspendContext.getFirstFrame()
            val proxy = firstFrame?.stackFrameProxy ?: suspendContext.frameProxy
            assertNotNull(proxy)
            EvaluationContextImpl(suspendContext, proxy, proxy?.thisObject())
        } catch (e: EvaluateException) {
            error(e)
            null
        }
    }

    internal fun process(instructions: List<SteppingInstruction>) {
        instructions.forEach(this::process)
    }

    protected open fun doOnBreakpoint(action: SuspendContextImpl.() -> Unit) {
        super.onBreakpoint {
            try {
                initContexts(it)
                it.printKotlinContext()
                it.action()
            } catch (e: AssertionError) {
                throw e
            } catch (e: Throwable) {
                e.printStackTrace()
                resume(it)
            }
        }
    }

    internal fun finish() {
        doOnBreakpoint {
            resume(this)
        }
    }

    private fun SuspendContextImpl.doStepInto(ignoreFilters: Boolean, smartStepFilter: MethodFilter?) {
        val stepIntoCommand =
            runReadAction { commandProvider.getStepIntoCommand(this, ignoreFilters, smartStepFilter) }
                ?: dp.createStepIntoCommand(this, ignoreFilters, smartStepFilter)

        managerThread.schedule(stepIntoCommand)
    }

    private fun SuspendContextImpl.doStepOut() {
        val stepOutCommand = runReadAction { commandProvider.getStepOutCommand(this, debuggerContext) }
            ?: dp.createStepOutCommand(this)

        managerThread.schedule(stepOutCommand)
    }

    private fun SuspendContextImpl.doRunToCursor(lineIndex: Int, fileName: String) {
        val runToCursorCommand = runReadAction {
            val allKotlinFiles = project.allKotlinFiles()
            val ktFile = allKotlinFiles.singleOrNull { it.name == fileName } ?: error("No file with name $fileName")
            val virtualFile = ktFile.virtualFile
            val xSourcePosition = XSourcePositionImpl.create(virtualFile, lineIndex + 1) // need next line
            commandProvider.getRunToCursorCommand(this, xSourcePosition, false) ?: dp.createRunToCursorCommand(this, xSourcePosition, false)
        }

        managerThread.schedule(runToCursorCommand)
    }

    override fun setUp() {
        super.setUp()
        atDebuggerTearDown { classPath.clear() }
    }

    private fun SuspendContextImpl.doStepOver(ignoreBreakpoints: Boolean = false) {
        val stepOverCommand = runReadAction {
            val sourcePosition = debuggerContext.sourcePosition
            commandProvider.getStepOverCommand(this, ignoreBreakpoints, sourcePosition)
        } ?: dp.createStepOverCommand(this, ignoreBreakpoints)

        managerThread.schedule(stepOverCommand)
    }

    private fun process(instruction: SteppingInstruction) {
        fun loop(count: Int, block: SuspendContextImpl.() -> Unit) {
            repeat(count) {
                doOnBreakpoint(block)
            }
        }

        when (instruction.kind) {
            SteppingInstructionKind.RunToCursor -> doOnBreakpoint { doRunToCursor(instruction.lineIndex, instruction.fileName) }
            SteppingInstructionKind.StepInto -> loop(instruction.arg) { doStepInto(false, null) }
            SteppingInstructionKind.StepIntoIgnoreFilters -> loop(instruction.arg) { doStepInto(true, null) }
            SteppingInstructionKind.StepOut -> loop(instruction.arg) { doStepOut() }
            SteppingInstructionKind.StepOver -> loop(instruction.arg) { doStepOver() }
            SteppingInstructionKind.ForceStepOver -> loop(instruction.arg) { doStepOver(ignoreBreakpoints = true) }
            SteppingInstructionKind.SmartStepInto -> loop(instruction.arg) { doSmartStepInto() }
            SteppingInstructionKind.SmartStepIntoByIndex -> doOnBreakpoint { doSmartStepInto(instruction.arg) }
            SteppingInstructionKind.Resume -> loop(instruction.arg) { resume(this) }
            SteppingInstructionKind.SmartStepTargetsExpectedNumber ->
                doOnBreakpoint {
                    checkNumberOfSmartStepTargets(instruction.arg, this)
                    resume(this)
                }
        }
    }

    private fun checkNumberOfSmartStepTargets(expectedNumber: Int, suspendContext: SuspendContextImpl) {
        val smartStepFilters = createSmartStepIntoFilters(suspendContext)
        try {
            val actualTargets = smartStepFilters.joinToString(prefix = "[", postfix = "]") {
                if (it is NamedMethodFilter) it.methodName else it.toString()
            }
            val location = debuggerContext.suspendContext?.location
            assertEquals(
                "Actual and expected numbers of smart step targets do not match, targets: $actualTargets location: $location",
                expectedNumber,
                smartStepFilters.size
            )
        } catch (ex: AssertionFailedError) {
            thrownExceptions.add(ex)
        }
    }

    private fun SuspendContextImpl.doSmartStepInto(chooseFromList: Int = 0) {
        this.doSmartStepInto(chooseFromList, false)
    }

    override fun throwExceptionsIfAny() {
        if (thrownExceptions.isNotEmpty()) {
            if (!isTestIgnored()) {
                throw AssertionError(
                    "Test failed with exceptions:\n${thrownExceptions.renderStackTraces()}"
                )
            } else {
                (checker as? KotlinOutputChecker)?.threwException = true
            }
        }
    }

    private fun List<Throwable>.renderStackTraces(): String {
        val outputStream = ByteArrayOutputStream()
        PrintStream(outputStream, true, StandardCharsets.UTF_8).use {
            for (throwable in this) {
                throwable.printStackTrace(it)
            }
        }
        return outputStream.toString(StandardCharsets.UTF_8)
    }

    fun isTestIgnored(): Boolean {
        val outputFile = getExpectedOutputFile()
        return outputFile.exists() && isIgnoredTarget(TargetBackend.JVM, outputFile)
    }

    override fun areLogErrorsIgnored(): Boolean {
        return isTestIgnored() || areLogErrorsIgnored(dataFile())
    }

    private fun SuspendContextImpl.printKotlinContext() {
        if (frameProxy == null) {
            println("Context thread is null", ProcessOutputTypes.SYSTEM)
            return
        }

        val position = ContextUtil.getSourcePosition(this)
        runReadActionBlocking {
            println(position?.render() ?: "null", ProcessOutputTypes.SYSTEM)
            extraPrintContext(this)
        }
    }

    protected open fun extraPrintContext(context: SuspendContextImpl) {}

    private fun SuspendContextImpl.doSmartStepInto(chooseFromList: Int, ignoreFilters: Boolean) {
        val filters = createSmartStepIntoFilters(this)
        if (chooseFromList == 0) {
            if (filters.isEmpty()) {
                throw AssertionError("Couldn't find any smart step into targets at: \n${getElementText()}")
            }
            filters.forEach {
                doStepInto(ignoreFilters, it)
            }
        } else {
            try {
                doStepInto(ignoreFilters, filters[chooseFromList - 1])
            } catch (e: IndexOutOfBoundsException) {
                throw AssertionError("Couldn't find smart step into command at: \n${getElementText()}", e)
            }
        }
    }

    private fun getElementText() = runReadAction {
        val elementAt = debuggerContext.sourcePosition.elementAt ?: return@runReadAction "<no-element>"
        elementAt.getElementTextWithContext()
    }

    private fun createSmartStepIntoFilters(suspendContext: SuspendContextImpl): List<MethodFilter> {
        val stepTargets = KotlinSmartStepIntoHandler()
            .findSmartStepTargetsSync(debuggerContext.sourcePosition, debuggerSession, suspendContext)

        // the resulting order is different from the order in code when stepping some methods are filtered
        // due to de-prioritisation in JvmSmartStepIntoHandler.reorderWithSteppingFilters
        if (runReadAction { stepTargets.none { DebugProcessImpl.isClassFiltered(it.className)} }) {
            try {
                assertEquals("Smart step targets are not sorted by position in tree",
                             stepTargets.sortedByPositionInTree().map { runReadAction { it.presentation } },
                             stepTargets.map { runReadAction { it.presentation } })
            } catch (e: AssertionFailedError) {
                thrownExceptions.add(e)
            }
        }
        return runReadAction {
            stepTargets.mapNotNull { stepTarget ->
                when (stepTarget) {
                    is KotlinSmartStepTarget -> stepTarget.createMethodFilter()
                    is MethodSmartStepTarget -> BasicStepMethodFilter(stepTarget.method, stepTarget.getCallingExpressionLines())
                    else -> null
                }
            }
        }
    }

    private fun List<SmartStepTarget>.sortedByPositionInTree(): List<SmartStepTarget> {
        if (isEmpty()) return emptyList()
        val sorted = mutableListOf<SmartStepTarget>()
        runReadAction {
            val elementAt = debuggerContext.sourcePosition.elementAt ?: error("Can not sort smart targets source position element is not defined")
            val searchEntryPoint = elementAt.getContainingMethod() ?: error("Can not sort smart targets as cannot find the containing element")
            searchEntryPoint.accept(object : KtTreeVisitorVoid() {
                override fun visitElement(element: PsiElement) {
                    val target = find { it.highlightElement === element }
                    if (target != null) {
                        sorted.add(target)
                    }
                    super.visitElement(element)
                }
            })
        }
        assert(sorted.size == size) { "Tree visitor was supposed to find all $size smart targets, but only ${sorted.size} found" }
        return sorted
    }

    protected fun SuspendContextImpl.runActionInSuspendCommand(action: SuspendContextImpl.() -> Unit) {
        if (myInProgress) {
            action()
        } else {
            val command = object : SuspendContextCommandImpl(this@runActionInSuspendCommand) {
                override fun contextAction(suspendContext: SuspendContextImpl) {
                    action(suspendContext)
                }
            }

            // Try to execute the action inside a command if we aren't already inside it.
            managerThread.invoke(command)
        }
    }

    protected fun processStackFramesOnPooledThread(callback: List<XStackFrame>.() -> Unit) {
        val frameProxy = debuggerContext.frameProxy ?: error("Frame proxy is absent")
        val debugProcess = debuggerContext.debugProcess ?: error("Debug process is absent")
        val nodeManager = debugProcess.xdebugProcess!!.nodeManager
        val descriptor = nodeManager.getStackFrameDescriptor(null, frameProxy)
        // A Java frame, as in JavaExecutionStack.
        val stackFrames = debugProcess.positionManager.createStackFrames(descriptor)
            ?.takeIf { it.isNotEmpty() }
            ?: listOf(JavaStackFrame(descriptor, true))

        ApplicationManager.getApplication().executeOnPooledThread {
            stackFrames.callback()
        }
    }

    protected fun countBreakpointsNumber(file: KotlinBaseTest.TestFile) =
        InTextDirectivesUtils.findLinesWithPrefixesRemoved(file.content, "//Breakpoint!").size

    override fun addDependenciesByLabels(compilerFacility: DebuggerTestCompilerFacility, libraryLabels: List<String>, agentLabels: List<String>) {
        val dependencies = mutableListOf<OrderRoot>()
        for (libraryLabel in libraryLabels) {
            val bazelLabelDescriptor = BazelDependencyLabelDescriptor.fromString(libraryLabel)
            dependencies.add(loadDependency(bazelLabelDescriptor.label, bazelLabelDescriptor.type))
        }
        for (agentLabel in agentLabels) {
            val bazelLabelDescriptor = BazelDependencyLabelDescriptor.fromString(agentLabel)
            agentList.add(bazelLabelDescriptor)
            dependencies.add(loadDependency(bazelLabelDescriptor.label, bazelLabelDescriptor.type))
        }
        compilerFacility.addDependencies(dependencies.map { it.file.presentableUrl })
        addLibraries(dependencies, module)
    }

    override fun createJavaParameters(mainClass: String?): JavaParameters {
        val params = super.createJavaParameters(mainClass)
        for (entry in classPath) {
            params.classPath.add(entry)
        }

        for (dependencyDescriptor in agentList) {
            val dependency = loadDependency(dependencyDescriptor.label, dependencyDescriptor.type)
            if (dependency.type == OrderRootType.CLASSES) {
                params.vmParametersList.add("-javaagent:${dependency.file.presentableUrl}")
            }
        }
        return params
    }

    protected fun addLibraries(compilerFacility: DebuggerTestCompilerFacility, libraries: List<Path>) {
        compilerFacility.addDependencies(libraries.map { it.absolutePathString() })
        runInEdtAndWait {
            ConfigLibraryUtil.addLibrary(module, "ARTIFACTS") {
                libraries.forEach { library ->
                    classPath.add(library.absolutePathString()) // for sandbox jvm
                    addRoot(library.absolutePathString(), OrderRootType.CLASSES)
                }
            }
        }

    }

    private fun addLibraries(artifacts: MutableList<OrderRoot>, module: Module) {
        runInEdtAndWait {
            ConfigLibraryUtil.addLibrary(module, "ARTIFACTS") {
                for (artifact in artifacts) {
                    classPath.add(artifact.file.presentableUrl) // for sandbox jvm
                    addRoot(artifact.file, artifact.type)
                }
            }
        }
    }


    protected open fun jarRepositories() : List<RemoteRepositoryDescription> {
        return RemoteRepositoryDescription.DEFAULT_REPOSITORIES
    }

    protected fun loadDependencies(
        description: JpsMavenRepositoryLibraryDescriptor
    ): MutableList<OrderRoot> {

        return JarRepositoryManager.loadDependenciesSync(
            project, description, setOf(ArtifactKind.ARTIFACT, ArtifactKind.SOURCES),
            jarRepositories(), null
        ) ?: throw AssertionError("Maven Dependency not found: $description")
    }

    /*
     * Prints stack traces with variables on a current breakpoint.
     *
     * Internally the function computes children of `com.intellij.debugger.engine.JavaStackFrame`,
     * which is a non-blocking operation that is scheduled as a separate action on the debugger thread.
     * If a debug process is resumed before the children of a stack frame are computed, an exception will
     * occur and nothing will be printed.
     */
    protected fun printFrame(suspendContext: SuspendContextImpl, completion: SuspendContextImpl.() -> Unit) {
        processStackFramesOnPooledThread {
            for (stackFrame in this) {
                val result = FramePrinter(suspendContext).print(stackFrame)
                print(result, ProcessOutputTypes.SYSTEM)
            }
            assert(debugProcess.isAttached)
            suspendContext.managerThread.schedule(object : SuspendContextCommandImpl(suspendContext) {
                override fun contextAction(suspendContext: SuspendContextImpl) {
                    completion(suspendContext)
                }
                override fun commandCancelled() = error(message = "Test was cancelled")
            })
        }
    }

    protected data class BazelDependencyLabelDescriptor(val type: OrderRootType, val label: String) {
        companion object {
            fun fromString(text: String): BazelDependencyLabelDescriptor {
                val regex = Regex(pattern = BAZEL_DEPENDENCY_LABEL_REGEX)
                val result = regex.matchEntire(text) ?: error("Unable to parse '$text' in // ATTACH_LABEL: specification")
                val (_, type: String, label: String) = result.groupValues
                return BazelDependencyLabelDescriptor(Type.valueOf(type.uppercase()).toOrderRootType(), label)
            }

            private enum class Type {
                CLASSES,
                SOURCES;

                fun toOrderRootType() : OrderRootType = when (this) {
                    SOURCES -> OrderRootType.SOURCES
                    CLASSES -> OrderRootType.CLASSES
                }
            }
        }
    }
}
