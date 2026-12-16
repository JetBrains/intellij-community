// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.multiplatformTests.junit5

import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.gradle.multiplatformTests.KotlinMppTestProperties
import org.jetbrains.kotlin.gradle.multiplatformTests.KotlinMppTestsContext
import org.jetbrains.kotlin.gradle.multiplatformTests.TestFeature
import org.jetbrains.kotlin.gradle.multiplatformTests.TestFeatureWithSetUpTearDown
import org.jetbrains.kotlin.gradle.multiplatformTests.configureByFiles
import org.jetbrains.kotlin.gradle.multiplatformTests.createLocalPropertiesFiles
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.DevModeTestFeature
import org.jetbrains.kotlin.idea.base.test.AndroidStudioTestUtils
import org.jetbrains.kotlin.idea.codeInsight.gradle.combineMultipleFailures
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.gradleImportingCodeInsightFixture
import org.jetbrains.kotlin.idea.test.runAll
import org.jetbrains.kotlin.konan.target.HostManager
import org.junit.jupiter.api.Assumptions
import org.junit.runner.Description
import java.io.File
import java.nio.file.Path
import java.util.function.Consumer
import java.util.function.Function
import java.util.function.Predicate
import java.util.function.UnaryOperator

/**
 * Creates the fixture of a Kotlin MPP importing test.
 *
 * Each test gets a new [gradleImportingFixture] project with the Gradle version of [versions], and a [CodeInsightTestFixture] on it.
 * The fixture installs [kotlinDefaultTestFeatures]. Call [KotlinMppImportingTestFixture.doTest] in each test.
 * [defaultTestConfiguration] is the configuration of all the tests of the class. Each [KotlinMppImportingTestFixture.doTest] applies it first.
 * A test with [allowOnNonMac] = `false` runs only on a Mac host, see KT-55554.
 *
 * Declare it as an instance property of a [K2TestApplication] [KmpParametrizedClass]:
 * ```
 * @TestMetadata("multiplatform/core/tier0")
 * @K2TestApplication
 * @KmpParametrizedClass
 * class MyTest(val versions: KmpVersions) : KotlinMppImportingTestSuite {
 *     private val mpp by kotlinMppImportingFixture(versions) {
 *         onlyCheckers(OrderEntriesChecker)
 *     }
 *
 *     @Test
 *     fun testSomething() {
 *         mpp.doTest()
 *     }
 * }
 * ```
 */
@TestOnly
fun kotlinMppImportingFixture(
    versions: KmpVersions,
    allowOnNonMac: Boolean = false,
    defaultTestConfiguration: KotlinTestFeaturesScope.() -> Unit = {},
): TestFixture<KotlinMppImportingTestFixture> = testFixture("kotlinMppImportingFixture($versions)") { context ->
    val importingFixture = gradleImportingFixture(versions.gradle.version.version) { options ->
        options.beforeSetUp = Runnable {
            if (!allowOnNonMac) {
                Assumptions.assumeTrue(HostManager.hostIsMac, "Test is ignored because it requires Mac-host")
            }
        }
        options.isWarningsAllowed = Predicate { true }
        options.requireJdkHome = Function { mppRequireJdkHome(it) }
        options.gradleVmOptions = Consumer {
            it.add("-XX:MaxMetaspaceSize=1024m")
            it.add("-XX:+HeapDumpOnOutOfMemoryError")
            it.add("-XX:HeapDumpPath=${System.getProperty("user.dir")}")
        }
        // To make source root checks more convenient: otherwise, each test has to create some folders
        // for the content roots to be imported (and Git can't add an empty folder)
        options.importSpec = UnaryOperator { ImportSpecBuilder(it).createDirectoriesForEmptyContentRoots().build() }
    }
    val importing = importingFixture.init()
    val codeInsightTestFixture = importingFixture.gradleImportingCodeInsightFixture().init()

    // KTIJ-39192: This window can block execution so the test will fail with timeout. Can be removed after fixing on the AS side
    val previousSkipAgpUpgrade = System.setProperty("studio.skip.agp.upgrade", "true")
    Disposer.register(importing.testRootDisposable) {
        if (previousSkipAgpUpgrade == null) System.clearProperty("studio.skip.agp.upgrade")
        else System.setProperty("studio.skip.agp.upgrade", previousSkipAgpUpgrade)
    }

    val extensionContext = context.extensionContext
    val testMethod = extensionContext.requiredTestMethod
    val scope = KotlinTestFeaturesScope()
    val testsContext = KotlinMppTestsContext(kotlinDefaultTestFeatures, scope) { configuration ->
        KotlinMppTestProperties(versions.kotlin, versions.gradle, versions.agp, configuration.getConfiguration(DevModeTestFeature))
    }
    testsContext.description = Description.createTestDescription(extensionContext.requiredTestClass, testMethod.name, *testMethod.annotations)
    testsContext.testProject = importing.project
    testsContext.testProjectRoot = importing.projectNioPath.toFile()
    testsContext.gradleJdkPath = File(importing.gradleJdkHome!!)
    testsContext.mutableCodeInsightTestFixture = codeInsightTestFixture

    val fixture = KotlinMppImportingTestFixture(importing, testsContext, scope, defaultTestConfiguration)
    fixture.setUpFeatures()
    initialized(fixture) {
        runAll(
            { fixture.tearDownFeatures() },
            { testsContext.mutableCodeInsightTestFixture = null },
        )
    }
}

private val LOG = logger<KotlinMppImportingTestFixture>()

/** The Gradle JDK of an MPP importing test is JDK 17. */
private fun mppRequireJdkHome(importing: GradleImportingTestFixture): String {
    return System.getenv("JDK_17") ?: System.getenv("JDK_17_0") ?: System.getenv("JAVA17_HOME") ?: run {
        val message = "Missing JDK_17 or JDK_17_0 or JAVA17_HOME  environment variable"
        if (GradleImportingTestFixture.IS_UNDER_TEAMCITY) LOG.error(message) else LOG.warn(message)
        importing.requireDefaultJdkHome()
    }
}

/**
 * The state and the helpers of one MPP importing test. [kotlinMppImportingFixture] creates it.
 * The members are blocking. Call them off the EDT.
 */
class KotlinMppImportingTestFixture internal constructor(
    /** The Gradle importing fixture of the test. */
    val importing: GradleImportingTestFixture,
    /** The context that the [TestFeature]s get. */
    val context: KotlinMppTestsContext,
    private val scope: KotlinTestFeaturesScope,
    private val defaultTestConfiguration: KotlinTestFeaturesScope.() -> Unit,
) {
    private val featuresCompletedSetUp: MutableList<TestFeatureWithSetUpTearDown<*>> = mutableListOf()

    val project: Project get() = importing.project

    /** The root of the test project, a copy of the test data in a temporary directory. */
    val projectRoot: Path get() = importing.projectNioPath

    val codeInsightTestFixture: CodeInsightTestFixture get() = context.codeInsightTestFixture

    val testRootDisposable: Disposable get() = importing.testRootDisposable

    internal fun setUpFeatures() {
        context.testFeatures.filterIsInstance<TestFeatureWithSetUpTearDown<*>>().forEach {
            it.additionalSetUp()
            featuresCompletedSetUp += it
        }
    }

    /** Calls `additionalTearDown` on those and only those features that executed `additionalSetUp`. */
    internal fun tearDownFeatures() {
        featuresCompletedSetUp.forEach { it.additionalTearDown() }
        featuresCompletedSetUp.clear()
    }

    /**
     * Copies the test data to [projectRoot], imports the project, and runs each enabled [TestFeature].
     * [testSpecificConfiguration] changes the configuration after the `defaultTestConfiguration` of [kotlinMppImportingFixture].
     */
    fun doTest(
        runImport: Boolean = true,
        afterImport: (KotlinMppTestsContext) -> Unit = { },
        testSpecificConfiguration: KotlinTestFeaturesScope.() -> Unit = { },
    ) {
        scope.defaultTestConfiguration()
        scope.testSpecificConfiguration()
        runAll(
            {
                runForEnabledFeatures { context.beforeTestExecution() }
                WriteAction.runAndWait<Throwable> {
                    createLocalPropertiesFiles(
                        testProjectRoot = projectRoot,
                        testDataDirectory = context.testDataDirectory.toPath(),
                        gradleJdkHome = context.gradleJdkPath.path,
                        testProperties = context.testProperties,
                        testDisposable = testRootDisposable,
                    )
                }
                WriteAction.runAndWait<Throwable> {
                    configureByFiles(projectRoot, context.testDataDirectory.toPath(), scope, context.testProperties, context.testFeatures)
                }
                runForEnabledFeatures { context.beforeImport() }
                if (runImport) {
                    importProject()
                }
                afterImport.invoke(context)

                runForEnabledFeatures { context.afterImport() }
            },
            {
                runForEnabledFeatures { context.afterTestExecution() }
            }
        )
    }

    /** Imports the Gradle project in [projectRoot] with the Android SDK of the tests. */
    fun importProject() {
        AndroidStudioTestUtils.specifyAndroidSdk(projectRoot)
        importing.importProject()
    }

    private fun runForEnabledFeatures(action: TestFeature<*>.() -> Unit) {
        context.enabledFeatures.combineMultipleFailures { feature ->
            with(feature) { action() }
        }
    }
}
