// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.checkers

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture
import com.intellij.codeInsight.daemon.DaemonAnalyzerFixture
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.dataFlow.ConstantValueInspection
import com.intellij.codeInspection.dataFlow.DataFlowInspection
import com.intellij.codeInspection.nullable.NullableStuffInspection
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.pom.java.LanguageLevel
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.siyeh.ig.bugs.StaticCallOnSubclassInspection
import com.siyeh.ig.bugs.StaticFieldReferenceOnSubclassInspection
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.TestMetadataUtil
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import java.io.File
import java.nio.file.Path

/**
 * Checks the highlighting of a Java file that uses the declarations of a Kotlin file of the test data.
 *
 * The tests of a class share one project. Each test gets a new main module with the mock JDK 1.8.
 * The `<kind>/<TestName>.txt` file in `kotlinAndJavaChecker` of the test data can give the inspections (`TOOL:`), the line markers
 * (`LINE_MARKERS`), the Kotlin runtime (`WITH_STDLIB`), the Java language level (`LANGUAGE_LEVEL`) and the compiler options of the test.
 * The kind is `javaWithKotlin` for a test class with `JavaWithKotlin` in its name, and `javaAgainstKotlin` for the other test classes.
 */
abstract class AbstractJavaAgainstKotlinSourceCheckerTest {
    private val fixture by javaAgainstKotlinCheckerFixture(projectFixture)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        val fileName = File(path).name
        fun doTest() {
            IgnoreTests.runTestIfNotDisabledByFileDirective(
                Path.of(path),
                IgnoreTests.DIRECTIVES.IGNORE_K2,
                directivePosition = IgnoreTests.DirectivePosition.LAST_LINE_IN_FILE
            ) {
                fixture.doTest(true, true, fileName.replace(".kt", ".java"), fileName)
            }
        }

        val configFile = fixture.configFileText
        if (configFile != null) {
            withCustomCompilerOptions(configFile, fixture.project, fixture.module) {
                doTest()
            }
        } else {
            doTest()
        }
    }

    companion object {
        private val projectFixture = projectFixture(openAfterCreation = true)
    }
}

private class JavaAgainstKotlinCheckerFixture(
    context: Context,
    testDataPath: String,
    localInspectionTools: Array<LocalInspectionTool>,
    val configFileText: String?,
) : DaemonAnalyzerFixture(context, testDataPath, localInspectionTools) {
    init {
        if (configFileText != null) {
            isTestLineMarkers = InTextDirectivesUtils.isDirectiveDefined(configFileText, "LINE_MARKERS")
        }
    }

    override fun setUp() {
        super.setUp()
        VfsRootAccess.allowRootAccess(testRootDisposable, KotlinRoot.REPO.absolutePath)
    }

    override fun createMainModule(): Module {
        val module = super.createMainModule()

        ModuleRootModificationUtil.updateModel(module, DefaultLightProjectDescriptor::addJetBrainsAnnotationsWithTypeUse)

        if (configFileText == null) {
            return module
        }

        val withRuntime = InTextDirectivesUtils.isDirectiveDefined(configFileText, "// WITH_STDLIB")
        if (withRuntime) {
            ConfigLibraryUtil.configureKotlinRuntime(module)
        }

        val languageLevelLines = InTextDirectivesUtils.findLinesWithPrefixesRemoved(configFileText, "// LANGUAGE_LEVEL")
        if (languageLevelLines.size > 1) {
            throw AssertionError("Language level specified multiple times: $languageLevelLines")
        }
        if (languageLevelLines.size == 1) {
            val level = LanguageLevel.parse(languageLevelLines.single())
            if (level != null) {
                IdeaTestUtil.setModuleLanguageLevel(module, level)
            }
        }

        return module
    }

    override fun getTestProjectJdk(): Sdk = IdeaTestUtil.getMockJdk18()
}

private val DEFAULT_TOOLS: Array<LocalInspectionTool>
    get() = arrayOf(
        StaticCallOnSubclassInspection(),
        StaticFieldReferenceOnSubclassInspection(),
        NullableStuffInspection(),
    )

private fun mapStringToTool(toolString: String): LocalInspectionTool = when (toolString) {
    "StaticCallOnSubclassInspection" -> StaticCallOnSubclassInspection()
    "StaticFieldReferenceOnSubclassInspection" -> StaticFieldReferenceOnSubclassInspection()
    "NullableStuffInspection" -> NullableStuffInspection()
    "DataFlowInspection" -> DataFlowInspection()
    "ConstantValueInspection" -> ConstantValueInspection()
    else -> throw IllegalArgumentException("Can't find inspection tool with identifier: $toolString")
}

private fun loadConfigFileText(testClass: Class<*>, testName: String): String? {
    val testKind = if (testClass.name.contains("JavaWithKotlin")) "javaWithKotlin" else "javaAgainstKotlin"
    val configureFile = File(IDEA_TEST_DATA_DIR, "kotlinAndJavaChecker/$testKind/$testName.txt").absoluteFile
    return if (configureFile.exists()) FileUtil.loadFile(configureFile, true) else null
}

private fun javaAgainstKotlinCheckerFixture(projectFixture: TestFixture<Project>): TestFixture<JavaAgainstKotlinCheckerFixture> =
    testFixture("javaAgainstKotlinCheckerFixture") { context ->
        val testClass = context.extensionContext.requiredTestClass
        val testName = PlatformTestUtil.getTestName(context.extensionContext.requiredTestMethod.name, false)
        val configFileText = loadConfigFileText(testClass, testName)
        val localInspectionTools = configFileText
            ?.let { InTextDirectivesUtils.findListWithPrefixes(it, "TOOL:").map(::mapStringToTool).toTypedArray() }
            ?: DEFAULT_TOOLS
        val testDataPath = TestMetadataUtil.getTestDataPath(testClass)
        val fixture = HeavyJavaCodeInsightFixture.heavyJavaCodeInsightSubFixture(projectFixture, "javaAgainstKotlinCheckerFixture") {
            JavaAgainstKotlinCheckerFixture(it, testDataPath, localInspectionTools, configFileText)
        }.init()
        initialized(fixture) {}
    }