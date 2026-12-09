// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.debugger.test

import com.google.common.collect.Lists
import com.intellij.debugger.SourcePosition
import com.intellij.debugger.engine.DebugProcess
import com.intellij.debugger.engine.DebugProcessEvents
import com.intellij.debugger.engine.DebugProcessImpl
import com.intellij.debugger.engine.events.DebuggerCommandImpl
import com.intellij.debugger.engine.withDebugContext
import com.intellij.debugger.jdi.VirtualMachineProxyImpl
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.RunAll.Companion.runAll
import com.sun.jdi.Location
import com.sun.jdi.ReferenceType
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.backend.common.output.OutputFile
import org.jetbrains.kotlin.idea.debugger.KotlinPositionManager
import org.jetbrains.kotlin.idea.debugger.core.KotlinPositionManagerFactory
import org.jetbrains.kotlin.idea.debugger.test.mock.MockLocation
import org.jetbrains.kotlin.idea.debugger.test.mock.MockVirtualMachine
import org.jetbrains.kotlin.idea.debugger.test.mock.SmartMockReferenceTypeContext
import org.jetbrains.kotlin.idea.test.KotlinCompilerStandalone
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.allKotlinFiles
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import java.io.File
import java.io.IOException
import java.nio.file.Files.createTempDirectory
import java.util.regex.Pattern
import java.util.zip.ZipFile

abstract class AbstractPositionManagerTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())

    private val project
        get() = myFixture.project

    @BeforeEach
    fun setUpTestDataPath() {
        myFixture.testDataPath = DEBUGGER_TESTDATA_PATH_BASE
    }

    private var debugProcess: DebugProcessImpl? = null

    /**
     * Runs [doTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    protected fun doTest(fileName: String) {
        val path = getPath(fileName)

        if (fileName.endsWith(".kt")) {
            myFixture.configureByFile(path)
        } else {
            File(path).walkTopDown().filter(File::isFile).forEach { file ->
                myFixture.configureByFile(getPath(file.path))
            }
        }

        performTest()
    }

    private fun performTest() {
        val breakpoints = mutableListOf<Breakpoint>()
        val sources = runReadActionBlocking {
            project.allKotlinFiles().map { file ->
                val text = file.text
                breakpoints.addAll(extractBreakpointsInfo(file, text))
                file.name to text
            }
        }
        if (sources.isEmpty()) return

        val tempDir = createTempDirectory("debugger-test-").toFile()
        try {
            val sourceFiles = sources.map { (name, text) ->
                val file = File(tempDir, name)
                file.writeText(text)
                file
            }

            val compiler = KotlinCompilerStandalone(
                sources = sourceFiles
            )
            val jarFile = compiler.compile()

            val outputFiles = jarToOutputFiles(jarFile)

            val referencesByName = getReferenceMap(outputFiles)

            debugProcess = createDebugProcess(referencesByName)

            val positionManager: KotlinPositionManager = createPositionManager(debugProcess!!)

            runBlocking {
                for (breakpoint in breakpoints) {
                    assertBreakpointIsHandledCorrectly(breakpoint, positionManager)
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }

    }

    @AfterEach
    fun stopDebugProcess() {
        runAll({
                   debugProcess?.apply {
                       stop(true)
                       waitFor()
                   }

               }, {
                   if (debugProcess != null) {
                       debugProcess!!.dispose()
                       debugProcess = null
                   }
               }
        )
    }

    private fun createDebugProcess(referencesByName: Map<String, ReferenceType>): DebugProcessEvents {
        return object : DebugProcessEvents(project) {
            private var virtualMachineProxy: VirtualMachineProxyImpl = MockVirtualMachineProxy(this, referencesByName)

            init {
                val dmt = managerThread
                dmt.invokeAndWait(object : DebuggerCommandImpl() {
                    override fun action() {
                        dmt.setVmProxy(virtualMachineProxy)
                    }
                })
            }

            override fun getVirtualMachineProxy(): VirtualMachineProxyImpl = virtualMachineProxy

            override fun getSearchScope(): GlobalSearchScope {
                return GlobalSearchScope.allScope(project)
            }
        }
    }

    private class Breakpoint(
        val file: KtFile, // 0-based
        val lineNumber: Int, val classNameRegexp: String
    )

    private class MockVirtualMachineProxy(
        debugProcess: DebugProcessEvents?,
        private val referencesByName: Map<String, ReferenceType>
    ) : VirtualMachineProxyImpl(
        debugProcess,
        MockVirtualMachine()
    ) {
        override fun allClasses(): List<ReferenceType> {
            return ArrayList(referencesByName.values)
        }

        override fun classesByName(name: String): List<ReferenceType> {
            return listOfNotNull(referencesByName[name])
        }
    }

    private suspend fun assertBreakpointIsHandledCorrectly(breakpoint: Breakpoint, positionManager: KotlinPositionManager) {
        val position = readAction { SourcePosition.createFromLine(breakpoint.file, breakpoint.lineNumber)  }
        val managerThread = debugProcess!!.managerThread
        val classes = withDebugContext(managerThread) {
            positionManager.getAllClasses(position)
        }
        assertNotNull(classes)
        assertFalse(
            classes.isEmpty(),
            "Classes not found for line " + (breakpoint.lineNumber + 1) + ", expected " + breakpoint.classNameRegexp
        )

        if (classes.none { clazz: ReferenceType -> clazz.name().matches(breakpoint.classNameRegexp.toRegex()) }) {
            throw AssertionError("Breakpoint class '" + breakpoint.classNameRegexp +
                                         "' from line " + (breakpoint.lineNumber + 1) + " was not found in the PositionManager classes names: " +
                                         classes.joinToString(",") { it.name() }
            )
        }

        val typeWithFqName = classes[0]
        val location: Location = MockLocation(typeWithFqName, breakpoint.file.name, breakpoint.lineNumber + 1)

        val actualPosition: SourcePosition? = withDebugContext(managerThread) {
            positionManager.getSourcePositionAsync(location)
        }

        assertNotNull(actualPosition)
        assertEquals(position.file, actualPosition!!.file)
        assertEquals(position.line, actualPosition!!.line)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())

        // Breakpoint is given as a line comment on a specific line, containing the regexp to match the name of the class where that line
        // can be found. This pattern matches against these line comments and saves the class name in the first group
        private val BREAKPOINT_PATTERN: Pattern = Pattern.compile("^.*//\\s*(.+)\\s*$")

        private fun jarToOutputFiles(jarFile: File): List<OutputFile> {
            val outputFiles = mutableListOf<OutputFile>()
            ZipFile(jarFile).use { zip ->
                zip.entries().asIterator().forEach { entry ->
                    if (entry.name.endsWith(".class")) {
                        val bytes = zip.getInputStream(entry).readAllBytes()
                        outputFiles.add(object : OutputFile {
                            override val relativePath: String = entry.name
                            override val sourceFiles: List<File> = emptyList()
                            override fun asByteArray(): ByteArray = bytes
                            override fun asText(): String = String(bytes)
                        })
                    }
                }
            }
            return outputFiles
        }

        private fun createPositionManager(process: DebugProcess): KotlinPositionManager {
            val positionManager = KotlinPositionManagerFactory().createPositionManager(process) as KotlinPositionManager?
            assertNotNull(positionManager)
            return positionManager!!
        }

        private fun getPath(fileName: String): String {
            val path: String
            try {
                path = File(fileName).canonicalPath
            } catch (e: IOException) {
                throw RuntimeException(e)
            }
            return path.substringAfter(DEBUGGER_TESTDATA_PATH_BASE, path)
        }

        private fun extractBreakpointsInfo(file: KtFile, fileContent: String): Collection<Breakpoint> {
            val breakpoints: MutableCollection<Breakpoint> = Lists.newArrayList()
            val lines = StringUtil.convertLineSeparators(fileContent).split("\n".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()

            for (i in lines.indices) {
                val matcher = BREAKPOINT_PATTERN.matcher(lines[i])
                if (matcher.matches()) {
                    breakpoints.add(Breakpoint(file, i, matcher.group(1)))
                }
            }

            return breakpoints
        }

        private fun getReferenceMap(outputFiles: List<OutputFile>): Map<String, ReferenceType> {
            return SmartMockReferenceTypeContext(outputFiles).referenceTypesByName
        }
    }
}
