// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.findUsages

import com.intellij.psi.PsiElement
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.LightJavaProject
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity
import org.jetbrains.kotlin.analysis.api.diagnostics.diagnostics
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.diagnostics.Severity
import org.jetbrains.kotlin.findUsages.FindUsageTestType
import org.jetbrains.kotlin.findUsages.KotlinFindUsageConfigurator
import org.jetbrains.kotlin.findUsages.doFindUsageTest
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.searching.usages.handlers.KotlinFindMemberUsagesHandler
import org.jetbrains.kotlin.idea.test.Diagnostic
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kmp.KMPProjectDescriptorTestUtilities
import org.jetbrains.kotlin.idea.test.kmp.KMPTest
import org.jetbrains.kotlin.idea.test.kmp.KMPTestPlatform
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import java.nio.file.Paths
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the K2 find usages tests of [doFirFindUsagesTest] on the module of [testPlatform], see [KMPProjectDescriptorTestUtilities].
 * Without a platform, the module has the JDK and the Kotlin runtime without sources.
 *
 * The generator writes one class for each platform, with the name of the platform as the prefix of the outer class name.
 * The project of a class gets the descriptor of the platform from this prefix, because the project exists before the test instance.
 */
abstract class AbstractFindUsagesFirTest : KMPTest {
    override val testPlatform: KMPTestPlatform
        get() = KMPTestPlatform.Unspecified

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = { findUsagesProjectDescriptor(testPlatform) })

    @BeforeEach
    fun checkClassPlatform() {
        assertEquals(testPlatform, platformOfGeneratedClass(javaClass), "The platform of the class name")
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        runFindUsagesTest(javaClass, testDataFilePath, testPlatform) { path -> doFirFindUsagesTest(myFixture, path, testPlatform) }
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    companion object {
        private val projectFixture: TestFixture<LightJavaProject> = testFixture("findUsagesFirProject") { context ->
            val platform = platformOfGeneratedClass(context.extensionContext.requiredTestClass)
            val project = kotlinProjectFixture(findUsagesProjectDescriptor(platform)).init()
            initialized(project) {}
        }

        private fun findUsagesProjectDescriptor(platform: KMPTestPlatform): LightProjectDescriptor =
            KMPProjectDescriptorTestUtilities.createKMPProjectDescriptor(platform)
                ?: KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceNoSources()

        private fun platformOfGeneratedClass(testClass: Class<*>): KMPTestPlatform {
            val outerClassName = generateSequence(testClass) { it.enclosingClass }.last().simpleName
            return KMPTestPlatform.entries.singleOrNull { it.isSpecified && outerClassName.startsWith(it.name) } ?: KMPTestPlatform.Unspecified
        }
    }
}

/**
 * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of [testClass], as [KotlinTestUtils.runTest] does.
 * A test data file with the `IGNORE_PLATFORM_<platform>` directive of [testPlatform] must fail, as for a JUnit 3 [KMPTest].
 * [test] runs off the EDT, in a coroutine with a timeout of 2 minutes.
 */
@TestOnly
fun runFindUsagesTest(
    testClass: Class<*>,
    testDataFilePath: String,
    testPlatform: KMPTestPlatform = KMPTestPlatform.Unspecified,
    test: suspend (path: String) -> Unit,
) {
    KotlinTestUtils.runTest({ path ->
        IgnoreTests.runTestIfNotDisabledByFileDirective(Paths.get(path), "// IGNORE_PLATFORM_${testPlatform.directiveName}") {
            timeoutRunBlocking(timeout = 2.minutes) { test(path) }
        }
    }, testClass, testDataFilePath)
}

/**
 * Runs the K2 find usages test of the main file [path] on [fixture] with [doFindUsageTest].
 * The test uses the K2 diagnostics, selects the `fir.results.txt` file when it exists, and does not compare the search log.
 * [prefixForResults] goes after the file prefix in the name of the results file. [extraConfig] runs before the configuration of the files.
 */
@TestOnly
suspend fun doFirFindUsagesTest(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    testPlatform: KMPTestPlatform = KMPTestPlatform.Unspecified,
    prefixForResults: String = "",
    extraConfig: suspend (path: String) -> Unit = { },
) {
    doFindUsageTest<PsiElement>(
        path,
        extraConfig = extraConfig,
        configurator = KotlinFindUsageConfigurator.fromFixture(fixture),
        testType = FindUsageTestType.FIR,
        prefixForResults = prefixForResults,
        ignoreLog = true,
        testPlatform = testPlatform,
        diagnosticProvider = k2DiagnosticProviderForFindUsages(),
    )
}

/**
 * Runs [block] with the search of the component and destructuring usages off, as
 * [KotlinFindMemberUsagesHandler.forceDisableComponentAndDestructionSearch] says, and restores the old value after it.
 */
@TestOnly
suspend fun <T> withComponentAndDestructionSearchDisabled(block: suspend () -> T): T {
    val oldValue = KotlinFindMemberUsagesHandler.forceDisableComponentAndDestructionSearch
    try {
        KotlinFindMemberUsagesHandler.forceDisableComponentAndDestructionSearch = true
        return block()
    } finally {
        KotlinFindMemberUsagesHandler.forceDisableComponentAndDestructionSearch = oldValue
    }
}

@OptIn(KaAllowAnalysisOnEdt::class)
fun k2DiagnosticProviderForFindUsages(): (KtFile) -> List<Diagnostic> {
    return { file ->
        allowAnalysisOnEdt {
            analyze(file) {
                val diagnostics =
                // filter level has to be consistent with
                    // [org.jetbrains.kotlin.idea.highlighting.visitor.KotlinDiagnosticHighlightVisitor#analyzeFile]
                    file.diagnostics()
                diagnostics
                    .map {
                        Diagnostic(
                            it.defaultMessage.replace("\n", "<br>"),
                            when (it.severity) {
                                KaSeverity.ERROR -> Severity.ERROR
                                KaSeverity.WARNING -> Severity.WARNING
                                KaSeverity.INFO -> Severity.INFO
                            }
                        )
                    }
                    .toList()
            }
        }
    }
}
