// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.runConfigurations

import com.intellij.execution.ShortenCommandLine
import com.intellij.execution.configurations.JavaCommandLineState
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.core.script.script.KotlinStandaloneScriptRunConfiguration
import org.jetbrains.kotlin.idea.core.script.script.kotlinStandaloneScriptRunConfigurationType
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinStandaloneScriptRunConfigurationExecutionTest {
    companion object {
        private val DESCRIPTOR: LightProjectDescriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private val project get() = myFixture.project

    @Test
    fun testArgsFileMode() {
        assertScriptOutput(ShortenCommandLine.ARGS_FILE)
    }

    @Test
    fun testManifestMode() {
        assertScriptOutput(ShortenCommandLine.MANIFEST)
    }

    @Test
    fun testNoneMode() {
        assertScriptOutput(ShortenCommandLine.NONE)
    }

    @Test
    fun testUnsetMode() {
        assertScriptOutput(shortenCommandLine = null)
    }

    private fun assertScriptOutput(shortenCommandLine: ShortenCommandLine?) {
        val commandLine = timeoutRunBlocking(1.minutes) { withContext(Dispatchers.EDT) { commandLine(shortenCommandLine) } }
        val process = commandLine.createProcess()
        try {
            val stdout = process.inputStream.bufferedReader().use { it.readText() }
            val stderr = process.errorStream.bufferedReader().use { it.readText() }
            assertTrue(process.waitFor(5, TimeUnit.MINUTES), "Script did not finish in time")
            assertEquals(0, process.exitValue(), "Exit code, stdout=$stdout, stderr=$stderr")
            assertTrue(stdout.contains("sum=5"), "Expected 'sum=5' in stdout, was '$stdout', stderr='$stderr'")
        } finally {
            process.destroyForcibly()
        }
    }

    private fun commandLine(shortenCommandLine: ShortenCommandLine?) = run {
        val scriptFile = File(FileUtil.createTempDirectory(myFixture.getTestName(true), null, true), "script.kts")
        scriptFile.writeText("val sum = 2 + 3\nprintln(\"sum=\$sum\")\n")
        checkNotNull(StandardFileSystems.local().refreshAndFindFileByPath(scriptFile.absolutePath)) {
            "Failed to find the script file in VFS: $scriptFile"
        }

        val configuration = KotlinStandaloneScriptRunConfiguration(
            project, kotlinStandaloneScriptRunConfigurationType(), "script.kts"
        )
        configuration.filePath = scriptFile.path
        configuration.shortenCommandLine = shortenCommandLine

        val executor = DefaultRunExecutor.getRunExecutorInstance()
        val environment = ExecutionEnvironmentBuilder.create(project, executor, configuration).build()
        val state = configuration.getState(executor, environment) as JavaCommandLineState
        state.javaParameters.toCommandLine()
    }
}
