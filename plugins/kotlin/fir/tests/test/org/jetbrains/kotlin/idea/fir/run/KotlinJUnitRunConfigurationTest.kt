// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.run

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture.Companion.heavyJavaCodeInsightFixture
import com.intellij.execution.RunManager
import com.intellij.execution.impl.RunManagerImpl
import com.intellij.execution.impl.RunnerAndConfigurationSettingsImpl
import com.intellij.execution.junit.JUnitConfiguration
import com.intellij.execution.junit.TestInClassConfigurationProducer
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.refactoring.RefactoringFactory
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.util.allScope
import org.jetbrains.kotlin.idea.junit.KotlinJUnitRunConfigurationProducer
import org.jetbrains.kotlin.idea.run.RunConfigurationTestProject
import org.jetbrains.kotlin.idea.run.getConfiguration
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.runAll
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.findFunctionByName
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Checks the JUnit run configurations of Java and Kotlin test classes, and their update after a rename.
 * Each test gets a new heavy project with the mock JUnit library of `mock`.
 */
@TestApplication
class KotlinJUnitRunConfigurationTest {
    private val fixture by heavyJavaCodeInsightFixture(TEST_DATA_DIR.slashedPath)

    private val testProject by lazy { RunConfigurationTestProject(fixture, TEST_DATA_DIR) }

    private val project get() = fixture.project

    private var mockLibraryFacility: MockLibraryFacility? = null

    @BeforeEach
    fun setUpMockLibrary(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        val facility = MockLibraryFacility(TEST_DATA_DIR.resolve("mock"))
        mockLibraryFacility = facility
        withContext(Dispatchers.EDT) {
            facility.setUp(fixture.module)
        }
    }

    @AfterEach
    fun tearDownProject() {
        runAll(
            { (RunManager.getInstance(project) as RunManagerImpl).clearAll() },
            { mockLibraryFacility?.let { timeoutRunBlocking { withContext(Dispatchers.EDT) { it.tearDown(fixture.module) } } } },
            { testProject.tearDown() },
        )
    }

    @Test
    fun testSimple(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        testProject.configureProject()
        val configuredModule = testProject.configuredModules.single()

        val testDir = configuredModule.testDir!!

        val javaFile = testDir.findChild("MyJavaTest.java")!!
        val kotlinFile = testDir.findChild("MyKotlinTest.kt")!!

        readAction {
            val javaClassConfiguration = getConfiguration(javaFile, project, "MyTest")
            assert(javaClassConfiguration.isProducedBy(TestInClassConfigurationProducer::class.java))
            assert(javaClassConfiguration.configuration.name == "MyJavaTest")

            val javaMethodConfiguration = getConfiguration(javaFile, project, "testA")
            assert(javaMethodConfiguration.isProducedBy(TestInClassConfigurationProducer::class.java))
            assert(javaMethodConfiguration.configuration.name == "MyJavaTest.testA")

            val kotlinClassConfiguration = getConfiguration(kotlinFile, project, "MyKotlinTest")
            assert(kotlinClassConfiguration.isProducedBy(KotlinJUnitRunConfigurationProducer::class.java))
            assert(kotlinClassConfiguration.configuration.name == "MyKotlinTest")

            val kotlinFunctionConfiguration = getConfiguration(kotlinFile, project, "testA")
            assert(kotlinFunctionConfiguration.isProducedBy(KotlinJUnitRunConfigurationProducer::class.java))
            assert(kotlinFunctionConfiguration.configuration.name == "MyKotlinTest.testA")
        }
    }

    @Test
    fun testRenameKotlinClass(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        testProject.configureProject(testDirectory = "Simple")
        val configuredModule = testProject.configuredModules.single()

        val testDir = configuredModule.testDir!!

        val kotlinFile = testDir.findChild("MyKotlinTest.kt")!!

        val manager = RunManager.getInstance(project) as RunManagerImpl

        val kotlinClassConfiguration = readAction { getConfiguration(kotlinFile, project, "MyKotlinTest") }
        assert(kotlinClassConfiguration.configuration is JUnitConfiguration)
        manager.setTemporaryConfiguration(RunnerAndConfigurationSettingsImpl(manager, kotlinClassConfiguration.configuration))

        val kotlinFunctionConfiguration = readAction { getConfiguration(kotlinFile, project, "testA") }
        assert(kotlinFunctionConfiguration.configuration is JUnitConfiguration)
        manager.setTemporaryConfiguration(RunnerAndConfigurationSettingsImpl(manager, kotlinFunctionConfiguration.configuration))

        val obj = readAction { KotlinFullClassNameIndex.get("MyKotlinTest", project, project.allScope()).single() }
        withContext(Dispatchers.EDT) {
            val rename = RefactoringFactory.getInstance(project).createRename(obj, "MyBarKotlinTest")
            rename.run()
        }

        assertEquals("MyBarKotlinTest", (kotlinClassConfiguration.configuration as JUnitConfiguration).persistentData.MAIN_CLASS_NAME)
        assertEquals("MyBarKotlinTest", (kotlinFunctionConfiguration.configuration as JUnitConfiguration).persistentData.MAIN_CLASS_NAME)
    }

    @Test
    fun testRenameKotlinMethod(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        testProject.configureProject(testDirectory = "Simple")
        val configuredModule = testProject.configuredModules.single()

        val testDir = configuredModule.testDir!!

        val kotlinFile = testDir.findChild("MyKotlinTest.kt")!!

        val manager = RunManager.getInstance(project) as RunManagerImpl

        val kotlinFunctionConfiguration = readAction { getConfiguration(kotlinFile, project, "testA") }
        assert(kotlinFunctionConfiguration.configuration is JUnitConfiguration)
        assert((kotlinFunctionConfiguration.configuration as JUnitConfiguration).persistentData.TEST_OBJECT == JUnitConfiguration.TEST_METHOD)
        manager.setTemporaryConfiguration(RunnerAndConfigurationSettingsImpl(manager, kotlinFunctionConfiguration.configuration))

        val method = readAction {
            val obj: KtClassOrObject = KotlinFullClassNameIndex.get("MyKotlinTest", project, project.allScope()).single()
            (obj as KtClass).findFunctionByName("testA")
        }
        assert(method != null)
        withContext(Dispatchers.EDT) {
            val rename = RefactoringFactory.getInstance(project).createRename(method!!, "testA1")
            rename.run()
        }

        assert((kotlinFunctionConfiguration.configuration as JUnitConfiguration).persistentData.METHOD_NAME == "testA1")
    }

    private companion object {
        val TEST_DATA_DIR: File = IDEA_TEST_DATA_DIR.resolve("runConfigurations/junit")
    }
}
