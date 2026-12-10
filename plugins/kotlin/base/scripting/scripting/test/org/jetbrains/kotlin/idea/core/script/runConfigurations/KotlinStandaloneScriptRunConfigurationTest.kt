// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.runConfigurations

import com.intellij.execution.ShortenCommandLine
import com.intellij.execution.configurations.JavaCommandLineState
import com.intellij.execution.configurations.JavaParameters
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.idea.core.script.script.KotlinStandaloneScriptRunConfiguration
import org.jetbrains.kotlin.idea.core.script.script.kotlinStandaloneScriptRunConfigurationType
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinStandaloneScriptRunConfigurationTest {
    companion object {
        private val DESCRIPTOR: LightProjectDescriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private val project get() = myFixture.project
    private val module get() = myFixture.module

    private var registeredJre: Sdk? = null

    @AfterEach
    fun removeRegisteredJre() {
        registeredJre?.let { jre -> timeoutRunBlocking { edtWriteAction { ProjectJdkTable.getInstance().removeJdk(jre) } } }
        registeredJre = null
    }

    @Test
    fun testArgsFileMode(): Unit = onEdt {
        val parameters = javaParameters(ShortenCommandLine.ARGS_FILE)
        assertTrue(parameters.isArgFile, "arg file")
        assertFalse(parameters.isUseClasspathJar, "classpath jar")
        assertFalse(parameters.isClasspathFile, "classpath file")
        assertShortensEverything(parameters)
    }

    @Test
    fun testManifestMode(): Unit = onEdt {
        val parameters = javaParameters(ShortenCommandLine.MANIFEST)
        assertTrue(parameters.isUseClasspathJar, "classpath jar")
        assertFalse(parameters.isArgFile, "arg file")
        assertOnlyClasspathIsShortened(parameters)
    }

    @Test
    fun testClasspathFileMode(): Unit = onEdt {
        val parameters = javaParameters(ShortenCommandLine.CLASSPATH_FILE)
        assertTrue(parameters.isClasspathFile, "classpath file")
        assertFalse(parameters.isArgFile, "arg file")
        assertOnlyClasspathIsShortened(parameters)
    }

    @Test
    fun testNoneMode(): Unit = onEdt {
        val parameters = javaParameters(ShortenCommandLine.NONE)
        assertFalse(parameters.isDynamicClasspath, "classpath must not be shortened")
        assertFalse(parameters.isArgFile, "arg file")
        assertFalse(parameters.isUseClasspathJar, "classpath jar")
        assertFalse(parameters.isClasspathFile, "classpath file")
    }

    @Test
    fun testUnsetModeStillShortens(): Unit = onEdt {
        val parameters = javaParameters(shortenCommandLine = null)
        assertTrue(parameters.isDynamicClasspath, "classpath must be shortened by default")
        assertEquals(parameters.isArgFile, parameters.isDynamicParameters, "program parameters")
        assertEquals(parameters.isArgFile, parameters.isDynamicVMOptions, "vm options")
    }

    @Test
    fun testModuleJdkIsUsedByDefault(): Unit = onEdt {
        val parameters = javaParameters(configuration())
        assertEquals(moduleSdkHome(), parameters.jdk?.homePath)
    }

    @Test
    fun testAlternativeJreOverridesModuleJdk(): Unit = onEdt {
        val alternativeJre = registerAlternativeJre()
        val parameters = javaParameters(configuration().apply {
            isAlternativeJrePathEnabled = true
            alternativeJrePath = alternativeJre.name
        })
        assertEquals(alternativeJre.homePath, parameters.jdk?.homePath)
    }

    @Test
    fun testAlternativeJreIgnoredWhenDisabled(): Unit = onEdt {
        val parameters = javaParameters(configuration().apply {
            isAlternativeJrePathEnabled = false
            alternativeJrePath = "/definitely/not/a/real/jdk/home"
        })
        assertEquals(moduleSdkHome(), parameters.jdk?.homePath)
    }

    @Test
    fun testScriptOutsideProjectHasNoModule(): Unit = onEdt {
        val configuration = configuration()
        assertThat(configuration.modules).isEmpty()
        assertFalse(
            compilerClasspath(configuration).any { it.contains("kotlin-stdlib") },
            "a script outside project sources must not pull in module dependencies",
        )
    }

    @Test
    fun testScriptInsideModuleUsesItsClasspath(): Unit = onEdt {
        val sourceRoot = FileUtil.createTempDirectory(myFixture.getTestName(true), "src", true)
        val virtualSourceRoot = checkNotNull(StandardFileSystems.local().refreshAndFindFileByPath(sourceRoot.absolutePath))
        PsiTestUtil.addSourceContentToRoots(module, virtualSourceRoot)
        try {
            val configuration = configuration(File(sourceRoot, "script.kts"))
            assertEquals(listOf(module), configuration.modules.toList())
            assertTrue(
                compilerClasspath(configuration).any { it.contains("kotlin-stdlib") },
                "a script inside a module must pull in that module's dependencies",
            )
        } finally {
            PsiTestUtil.removeContentEntry(module, virtualSourceRoot)
        }
    }

    private fun registerAlternativeJre(): Sdk {
        val jdk = IdeaTestUtil.getMockJdk17()
        runWriteAction { ProjectJdkTable.getInstance().addJdk(jdk) }
        registeredJre = jdk
        return jdk
    }

    private fun moduleSdkHome(): String? =
        checkNotNull(ModuleRootManager.getInstance(module).sdk) { "fixture must expose a module SDK" }.homePath

    private fun compilerClasspath(configuration: KotlinStandaloneScriptRunConfiguration): List<String> {
        val programParameters = javaParameters(configuration).programParametersList.parameters
        val classpathIndex = programParameters.indexOf("-cp")
        if (classpathIndex < 0) return emptyList()
        return programParameters[classpathIndex + 1].split(File.pathSeparator)
    }

    private fun assertShortensEverything(parameters: JavaParameters) {
        assertTrue(parameters.isDynamicClasspath, "classpath")
        assertTrue(parameters.isDynamicParameters, "program parameters")
        assertTrue(parameters.isDynamicVMOptions, "vm options")
    }

    private fun assertOnlyClasspathIsShortened(parameters: JavaParameters) {
        assertTrue(parameters.isDynamicClasspath, "classpath")
        assertFalse(parameters.isDynamicParameters, "program parameters")
        assertFalse(parameters.isDynamicVMOptions, "vm options")
    }

    private fun configuration(
        scriptFile: File = File(FileUtil.createTempDirectory(myFixture.getTestName(true), null, true), "script.kts"),
    ): KotlinStandaloneScriptRunConfiguration {
        scriptFile.writeText("println(\"hello\")")
        checkNotNull(StandardFileSystems.local().refreshAndFindFileByPath(scriptFile.absolutePath)) {
            "Failed to find the script file in VFS: $scriptFile"
        }

        return KotlinStandaloneScriptRunConfiguration(
            project, kotlinStandaloneScriptRunConfigurationType(), "script.kts"
        ).apply { filePath = scriptFile.path }
    }

    private fun javaParameters(shortenCommandLine: ShortenCommandLine?): JavaParameters =
        javaParameters(configuration().apply { setShortenCommandLine(shortenCommandLine) })

    private fun javaParameters(configuration: KotlinStandaloneScriptRunConfiguration): JavaParameters {
        val executor = DefaultRunExecutor.getRunExecutorInstance()
        val environment = ExecutionEnvironmentBuilder.create(project, executor, configuration).build()
        val state = configuration.getState(executor, environment) as JavaCommandLineState
        return state.javaParameters
    }

    private fun onEdt(action: () -> Unit) {
        timeoutRunBlocking(1.minutes) { withContext(Dispatchers.EDT) { action() } }
    }
}
