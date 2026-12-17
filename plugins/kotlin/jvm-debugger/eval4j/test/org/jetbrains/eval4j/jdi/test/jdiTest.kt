// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.eval4j.jdi.test

import com.intellij.debugger.impl.DebuggerUtilsAsync
import com.sun.jdi.Bootstrap
import com.sun.jdi.ClassLoaderReference
import com.sun.jdi.ObjectReference
import com.sun.jdi.StringReference
import com.sun.jdi.ThreadReference
import com.sun.jdi.VirtualMachine
import com.sun.jdi.VMDisconnectedException
import com.sun.jdi.event.BreakpointEvent
import com.sun.jdi.event.ClassPrepareEvent
import com.sun.jdi.event.VMDeathEvent
import com.sun.jdi.event.VMDisconnectEvent
import org.jetbrains.eval4j.ExceptionThrown
import org.jetbrains.eval4j.InterpreterResult
import org.jetbrains.eval4j.MethodDescription
import org.jetbrains.eval4j.ObjectValue
import org.jetbrains.eval4j.ValueReturned
import org.jetbrains.eval4j.interpreterLoop
import org.jetbrains.eval4j.jdi.JDIEval
import org.jetbrains.eval4j.jdi.asValue
import org.jetbrains.eval4j.jdi.jdiObj
import org.jetbrains.eval4j.jdi.makeInitialFrame
import org.jetbrains.eval4j.obj
import org.jetbrains.eval4j.test.buildTestSuite
import org.jetbrains.eval4j.test.getTestName
import org.jetbrains.org.objectweb.asm.Opcodes
import org.jetbrains.org.objectweb.asm.Type
import org.jetbrains.org.objectweb.asm.tree.MethodNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import java.io.File
import java.net.URI
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.stream.Stream

val DEBUGEE_CLASS = Debugee::class.java

/**
 * Starts the [Debugee] JVM, stops it at a breakpoint in `main`, and gives one dynamic test for each method of
 * `TestData`. Each test evaluates the method in the stopped thread through [JDIEval].
 *
 * Close the returned stream to resume the debuggee and to stop its JVM.
 */
fun jdiEvalTests(): Stream<DynamicTest> {
    val connectors = Bootstrap.virtualMachineManager().launchingConnectors()
    val connector = connectors.first { it.name() == "com.sun.jdi.CommandLineLaunch" }
    println("Using connector $connector")

    val connectorArgs = connector.defaultArguments()

    val debugeeName = DEBUGEE_CLASS.name
    println("Debugee name: $debugeeName")
    connectorArgs["main"]!!.setValue(debugeeName)
    connectorArgs["options"]!!.setValue("-classpath ${debugeeClassPath()}")
    connectorArgs["vmexec"]!!.setValue(connectorArgs["home"]!!.value() + File.separator + "bin" + File.separator + connectorArgs["vmexec"]!!.value())
    connectorArgs["home"]!!.setValue("")

    val vm = connector.launch(connectorArgs)!!
    try {
        val req = vm.eventRequestManager().createClassPrepareRequest()
        req.addClassFilter("*.Debugee")
        req.enable()

        val latch = CountDownLatch(1)
        var classLoader: ClassLoaderReference? = null
        var thread: ThreadReference? = null

        val eventThread = Thread {
            val eventQueue = vm.eventQueue()
            mainLoop@ while (true) {
                val eventSet = eventQueue.remove()
                for (event in eventSet.eventIterator()) {
                    when (event) {
                        is ClassPrepareEvent -> {
                            val _class = event.referenceType()!!
                            if (_class.name() == debugeeName) {
                                for (l in DebuggerUtilsAsync.allLineLocationsSync(_class)) {
                                    if (l.method().name() == "main") {
                                        classLoader = l.method().declaringType().classLoader()
                                        val breakpointRequest = vm.eventRequestManager().createBreakpointRequest(l)
                                        breakpointRequest.enable()
                                        println("Breakpoint: $breakpointRequest")
                                        vm.resume()
                                        break
                                    }
                                }
                            }
                        }
                        is BreakpointEvent -> {
                            println("Suspended at: " + event.location())

                            thread = event.thread()
                            latch.countDown()

                            break@mainLoop
                        }
                        is VMDeathEvent, is VMDisconnectEvent -> {
                            break@mainLoop
                        }
                        else -> {
                        }
                    }
                }
            }
        }
        eventThread.isDaemon = true
        eventThread.start()

        vm.resume()

        assertTrue(latch.await(DEBUGEE_START_TIMEOUT_SECONDS, TimeUnit.SECONDS),
                   "The debuggee did not stop at the breakpoint in main in $DEBUGEE_START_TIMEOUT_SECONDS s")

        val tests = buildTestSuite { methodNode, ownerClass, expected ->
            dynamicTest(getTestName(methodNode.name)) {
                runJdiEvalTest(methodNode, ownerClass, expected, vm, classLoader!!, thread!!)
            }
        }
        return tests.stream().onClose { shutDown(vm) }
    }
    catch (e: Throwable) {
        shutDown(vm)
        throw e
    }
}

private const val DEBUGEE_START_TIMEOUT_SECONDS = 60L

/**
 * The debuggee needs only [Debugee] and the `TestData` classes, and all of them are in the test classes root.
 * The test class loader can give no code source, so the root comes from the URL of the class file.
 */
private fun debugeeClassPath(): String {
    val classFile = DEBUGEE_CLASS.name.replace('.', '/') + ".class"
    val url = DEBUGEE_CLASS.classLoader.getResource(classFile)!!
    return when (url.protocol) {
        "jar" -> Path.of(URI(url.path.substringBefore("!/"))).toString()
        "file" -> Path.of(url.toURI()).toString().removeSuffix(classFile.replace('/', File.separatorChar))
        else -> error("Unsupported URL of $classFile: $url")
    }
}

/**
 * Resumes the debuggee, so that `main` ends, and waits for the end of its JVM.
 * Stops the JVM when it does not end in time.
 */
private fun shutDown(vm: VirtualMachine) {
    val process = vm.process()
    try {
        vm.resume()
    }
    catch (_: VMDisconnectedException) {
    }
    if (process != null && !process.waitFor(DEBUGEE_START_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        try {
            vm.exit(1)
        }
        catch (_: VMDisconnectedException) {
        }
        process.destroyForcibly()
    }
}

private fun runJdiEvalTest(
    methodNode: MethodNode,
    ownerClass: Class<*>,
    expected: InterpreterResult?,
    vm: VirtualMachine,
    classLoader: ClassLoaderReference,
    thread: ThreadReference,
) {
    val eval = JDIEval(vm, classLoader, thread, 0)

    val args = if ((methodNode.access and Opcodes.ACC_STATIC) == 0) {
        // Instance method
        val newInstance = eval.newInstance(Type.getType(ownerClass))
        val thisValue =
            eval.invokeMethod(newInstance, MethodDescription(ownerClass.name, "<init>", "()V", false), listOf(), true)
        listOf(thisValue)
    } else {
        listOf()
    }

    val value = interpreterLoop(
        methodNode,
        makeInitialFrame(methodNode, args),
        eval
    )

    fun ObjectReference?.callToString(): String? {
        if (this == null) return "null"
        return (eval.invokeMethod(
            this.asValue(),
            MethodDescription(
                "java/lang/Object",
                "toString",
                "()Ljava/lang/String;",
                false
            ),
            listOf()
        ).jdiObj as StringReference).value()

    }

    if (expected is ValueReturned && value is ValueReturned && value.result is ObjectValue) {
        assertEquals(expected.result.obj().toString(), value.result.jdiObj.callToString())
    } else if (expected is ExceptionThrown && value is ExceptionThrown && expected.exception.obj() is ClassCastException) {
        assertEquals(ClassCastException::class.java.name, (value.exception.obj() as ObjectReference).referenceType().name())
    } else if (expected is ExceptionThrown && value is ExceptionThrown) {
        val valueObj = value.exception.obj()
        val actual = if (valueObj is ObjectReference) valueObj.callToString() else valueObj.toString()
        assertEquals(expected.exception.obj().toString(), actual)
    } else {
        assertEquals(expected, value)
    }
}
