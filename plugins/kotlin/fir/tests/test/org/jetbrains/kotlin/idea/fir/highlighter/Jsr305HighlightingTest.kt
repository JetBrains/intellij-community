// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.highlighter

import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinCompilerSettings
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinCompilerStandalone
import org.jetbrains.kotlin.idea.test.KotlinJdkAndLibraryProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.load.java.ReportLevel
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import kotlin.io.path.exists

@TestApplication
@TestRoot("idea/tests")
@TestMetadata("testData/highlighterJsr305/project")
class Jsr305HighlightingTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private lateinit var testName: String
    private var additionalArgumentsBefore: String? = null

    @BeforeEach
    fun setUp(testInfo: TestInfo) {
        testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false)
        val jsrStateByTestName = ReportLevel.findByDescription(PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)) ?: return
        val settings = KotlinCompilerSettings.getInstance(myFixture.project)
        additionalArgumentsBefore = settings.settings.additionalArguments
        settings.update {
            additionalArguments += " -Xjsr305=${jsrStateByTestName.description}"
        }
    }

    @AfterEach
    fun tearDown() {
        val argumentsBefore = additionalArgumentsBefore ?: return
        KotlinCompilerSettings.getInstance(myFixture.project).update {
            additionalArguments = argumentsBefore
        }
    }

    @Test
    fun testIgnore() {
        doTest()
    }

    @Test
    fun testWarn() {
        doTest()
    }

    @Test
    fun testStrict() {
        doTest()
    }

    @Test
    fun testDefault() {
        doTest()
    }

    private fun doTest() {
        myFixture.configureByFile("$testName.kt")
        myFixture.checkHighlighting()
    }

    companion object {
        private val DESCRIPTOR: LightProjectDescriptor = createDescriptor()

        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)

        private fun createDescriptor(): LightProjectDescriptor {
            val foreignAnnotationsJar = TestKotlinArtifacts.jsr305
            check(foreignAnnotationsJar.exists()) { "$foreignAnnotationsJar does not exist" }
            val libraryJar = KotlinCompilerStandalone(
                listOf(IDEA_TEST_DATA_DIR.resolve("highlighterJsr305/library")),
                classpath = listOf(foreignAnnotationsJar.toFile())
            ).compile().toPath()

            return KotlinJdkAndLibraryProjectDescriptor(listOf(TestKotlinArtifacts.kotlinStdlib, foreignAnnotationsJar, libraryJar))
        }
    }
}
