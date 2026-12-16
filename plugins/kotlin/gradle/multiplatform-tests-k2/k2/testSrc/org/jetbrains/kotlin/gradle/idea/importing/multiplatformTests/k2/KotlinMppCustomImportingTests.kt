package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

import com.intellij.testFramework.TestDataPath
import org.jetbrains.kotlin.gradle.multiplatformTests.isAgp9OrHigher
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.K2TestApplication
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpParametrizedClass
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersions
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KotlinMppImportingTestSuite
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.kotlinMppImportingFixture
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.buildGradleModel
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.buildKotlinMPPGradleModel
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.buildRootKotlinMPPGradleModel
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.highlighting.HighlightingChecker
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.hooks.KotlinMppTestHooks
import org.jetbrains.kotlin.idea.codeInsight.gradle.KotlinGradlePluginVersions
import org.jetbrains.kotlin.idea.codeInsight.gradle.assertNoAndroidSourceSetInfo
import org.jetbrains.kotlin.idea.codeInsight.gradle.getAndroidSourceSetInfoOrFail
import org.jetbrains.kotlin.idea.codeInsight.gradle.getKotlinGradlePluginVersionOrFail
import org.jetbrains.kotlin.idea.codeInsight.gradle.getSourceSetOrFail
import org.jetbrains.kotlin.idea.gradleTooling.KotlinCompilationCoordinatesImpl
import org.jetbrains.kotlin.idea.gradleTooling.KotlinGradlePluginVersion
import org.jetbrains.kotlin.idea.gradleTooling.KotlinMPPGradleModel
import org.jetbrains.kotlin.idea.gradleTooling.PrepareKotlinIdeImportTaskModel
import org.jetbrains.kotlin.idea.gradleTooling.compareTo
import org.jetbrains.kotlin.idea.gradleTooling.findCompilation
import org.jetbrains.kotlin.idea.gradleTooling.invokeWhenAtLeast
import org.jetbrains.kotlin.idea.gradleTooling.reparse
import org.jetbrains.kotlin.idea.gradleTooling.supportsKotlinAndroidMultiplatformSourceSetLayoutVersion2
import org.jetbrains.kotlin.idea.gradleTooling.supportsKotlinAndroidSourceSetInfo
import org.jetbrains.kotlin.idea.gradleTooling.toKotlinToolingVersion
import org.jetbrains.kotlin.idea.projectModel.KotlinCompilation
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import org.opentest4j.AssertionFailedError

@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests/testData/gradle")
@TestMetadata("multiplatform/core/features/customImportTests")
@K2TestApplication
@KmpParametrizedClass
class KotlinMppCustomImportingTests(val versions: KmpVersions) : KotlinMppImportingTestSuite {
    private val mpp by kotlinMppImportingFixture(versions) {
        // Disable all default checkers
        onlyCheckers(KotlinMppTestHooks)
        disableCheckers(HighlightingChecker)
        // Those tests don't run proper import, so source files will be mistreated as not under content root
        // We can't remove those sources because they are reused in other test runners (that actually check highlighting)
        allowFilesNotUnderContentRoot = true
    }

    @Test
    fun testKotlinGradlePluginVersionImporting() {
        mpp.doTest(runImport = false) {
            runAfterImport {
                val builtGradleModel = buildKotlinMPPGradleModel()
                val model = builtGradleModel.getNotNullByProjectPathOrThrow(":")

                assertEquals(versions.kotlin.version, model.kotlinGradlePluginVersion?.toKotlinToolingVersion())
                val kotlinGradlePluginVersion = model.kotlinGradlePluginVersion!!

                /* Just check if those calls make it through classLoader boundaries */
                assertEquals(0, kotlinGradlePluginVersion.compareTo(versions.kotlin.version))
                assertEquals(0, kotlinGradlePluginVersion.compareTo(versions.kotlin.version.toString()))
                assertEquals(0, kotlinGradlePluginVersion.compareTo(KotlinGradlePluginVersion.parse(kotlinGradlePluginVersion.versionString)!!))

                assertNotNull(kotlinGradlePluginVersion.invokeWhenAtLeast(versions.kotlin.version) { })
                assertNotNull(kotlinGradlePluginVersion.invokeWhenAtLeast(versions.kotlin.version.toString()) {})
                assertNotNull(
                    kotlinGradlePluginVersion.invokeWhenAtLeast(KotlinGradlePluginVersion.parse(kotlinGradlePluginVersion.versionString)!!) {}
                )

                assertNotSame(kotlinGradlePluginVersion, kotlinGradlePluginVersion.reparse()!!)
                assertEquals(kotlinGradlePluginVersion.reparse(), kotlinGradlePluginVersion.reparse()!!)
            }
        }
    }

    @Test
    @TestMetadata("taskRealization")
    fun testDoesNotRealizeUnrelatedTaskWhileBuildingKotlinMppModel() = mpp.doTest(runImport = false) {
        runBeforeImport {
            val model = buildRootKotlinMPPGradleModel()

            assertTrue(model.targets.single().testRunTasks.isNotEmpty(), "Expected the Android unit-test task to be exported")
        }
    }

    @Test
    fun testPrepareKotlinIdeaImport() = mpp.doTest(runImport = false) {
        runBeforeImport {
            val builtGradleModel = buildGradleModel(PrepareKotlinIdeImportTaskModel::class)

            assertNull(builtGradleModel.getByProjectPathOrThrow(":p3"))

            /* Check p1 */
            run {
                val p1Model = builtGradleModel.getNotNullByProjectPathOrThrow(":p1")

                kotlin.test.assertEquals(
                    setOf("prepareKotlinIdeaImport"), p1Model.prepareKotlinIdeaImportTaskNames,
                    "Expected 'p1' supporting the 'prepareKotlinIdeaImport' task"
                )

                kotlin.test.assertEquals(
                    emptySet(), p1Model.legacyTaskNames,
                    "Expected no 'legacyTaskNames' on p1"
                )
            }

            /* Check p2 */
            run {
                val p2Model = builtGradleModel.getNotNullByProjectPathOrThrow(":p2")

                kotlin.test.assertEquals(
                    emptySet(), p2Model.prepareKotlinIdeaImportTaskNames,
                    "Expected 'p2' not supporting the 'prepareKotlinIdeaImport' task"
                )

                kotlin.test.assertEquals(
                    setOf("podImport"), p2Model.legacyTaskNames,
                    "Expected 'p2' to find the 'podImport' task name"
                )
            }
        }
    }

    @Test
    fun `testPrepareKotlinIdeaImport-compositeBuild`() = mpp.doTest(runImport = true) {
        runAfterImport {
            /* Only run against a single configuration */
            Assumptions.assumeTrue(versions.kotlin == KotlinGradlePluginVersions.latestBootstrap)

            val consumerStateFile = mpp.projectRoot.resolve("consumerA/prepareKotlinIdeaImport.executed").toFile()
            if (!consumerStateFile.exists()) fail("consumerA: prepareKotlinIdeaImport not executed")
            if (consumerStateFile.readText() != "OK") fail("Unexpected content in consumerStateFile: ${consumerStateFile.readText()}")

            val producerStateFile = mpp.projectRoot.resolve("producerBuild/producerA/prepareKotlinIdeaImport.executed").toFile()
            if (!producerStateFile.exists()) fail("producerA: prepareKotlinIdeaImport not executed")
            if (producerStateFile.readText() != "OK") fail("Unexpected content in producerStateFile: ${consumerStateFile.readText()}")
        }
    }

    @Test
    fun testImportKotlinAndroidSourceSetInfo() = mpp.doTest(runImport = false) {
        runBeforeImport {
            val model = buildKotlinMPPGradleModel().getNotNullByProjectPathOrThrow(":")

            val commonMain = model.getSourceSetOrFail("commonMain")
            val commonTest = model.getSourceSetOrFail("commonTest")
            val jvmMain = model.getSourceSetOrFail("jvmMain")
            val jvmTest = model.getSourceSetOrFail("jvmTest")

            commonMain.assertNoAndroidSourceSetInfo()
            commonTest.assertNoAndroidSourceSetInfo()
            jvmMain.assertNoAndroidSourceSetInfo()
            jvmTest.assertNoAndroidSourceSetInfo()

            val isAgp9OrHigher = versions.agp.isAgp9OrHigher()
            if (model.getKotlinGradlePluginVersionOrFail().supportsKotlinAndroidMultiplatformSourceSetLayoutVersion2()) {
                if (isAgp9OrHigher) {
                    // AGP 9 + kotlin.androidLibrary currently does not expose androidSourceSetInfo for KMP Android source sets
                    val androidSourceSets = model.sourceSetsByName.values.filter { it.name.startsWith("android") }
                    assertTrue(androidSourceSets.isNotEmpty(), "Expected at least one Android source set for AGP 9 path")
                    androidSourceSets.forEach { it.assertNoAndroidSourceSetInfo() }
                } else {
                    val androidMainInfo = model.getSourceSetOrFail("androidMain").getAndroidSourceSetInfoOrFail()
                    assertEquals("androidMain", androidMainInfo.kotlinSourceSetName)
                    assertEquals("main", androidMainInfo.androidSourceSetName)
                    assertEquals(setOf("debug", "release"), androidMainInfo.androidVariantNames)

                    val androidDebugInfo = model.getSourceSetOrFail("androidDebug").getAndroidSourceSetInfoOrFail()
                    assertEquals("androidDebug", androidDebugInfo.kotlinSourceSetName)
                    assertEquals("debug", androidDebugInfo.androidSourceSetName)
                    assertEquals(setOf("debug"), androidDebugInfo.androidVariantNames)

                    val androidUnitTestInfo = model.getSourceSetOrFail("androidUnitTest").getAndroidSourceSetInfoOrFail()
                    assertEquals("androidUnitTest", androidUnitTestInfo.kotlinSourceSetName)
                    assertEquals("test", androidUnitTestInfo.androidSourceSetName)
                    assertEquals(setOf("debugUnitTest", "releaseUnitTest"), androidUnitTestInfo.androidVariantNames)

                    val androidInstrumentedTestInfo = model.getSourceSetOrFail("androidInstrumentedTest").getAndroidSourceSetInfoOrFail()
                    assertEquals("androidInstrumentedTest", androidInstrumentedTestInfo.kotlinSourceSetName)
                    assertEquals("androidTest", androidInstrumentedTestInfo.androidSourceSetName)
                    assertEquals(setOf("debugAndroidTest"), androidInstrumentedTestInfo.androidVariantNames)
                }
            } else {
                assertFalse(model.getKotlinGradlePluginVersionOrFail().supportsKotlinAndroidSourceSetInfo())
                model.getSourceSetOrFail("androidMain").assertNoAndroidSourceSetInfo()
                model.getSourceSetOrFail("androidTest").assertNoAndroidSourceSetInfo()
                model.getSourceSetOrFail("androidAndroidTest").assertNoAndroidSourceSetInfo()
            }
        }
    }

    @Test
    @TestMetadata("../misc/associateCompilationIntegrationTest")
    fun testAssociateCompilationIntegrationTest() = mpp.doTest(runImport = false) {
        runBeforeImport {
            val model = buildKotlinMPPGradleModel().getNotNullByProjectPathOrThrow(":kmm")

            /* Test all associate coordinates can be resolved */
            model.targets.flatMap { it.compilations }.flatMap { it.associateCompilations }.forEach { coordinates ->
                assertNotNull(
                    model.findCompilation(coordinates),
                    "Missing compilation for coordinates: $coordinates",
                )
            }


            /* Test 'main' compilations do not have any associate compilations */
            model.targets.map { it.compilations.single { it.name == "main" } }.forEach { compilation ->
                assertTrue(
                    compilation.associateCompilations.isEmpty(),
                    "Expected no associateCompilations for ${compilation.platform}/${compilation.name}",
                )
            }

            /* Check jvm/test */
            run {
                val jvmTest = model.getCompilation("jvm", "test")
                assertEquals(setOf(KotlinCompilationCoordinatesImpl("jvm", "main")), jvmTest.associateCompilations)
            }

            /* Check linuxX64/test */
            run {
                val linuxX64Test = model.getCompilation("linuxX64", "test")
                assertEquals(setOf(KotlinCompilationCoordinatesImpl("linuxX64", "main")), linuxX64Test.associateCompilations)
            }

            /* Check linuxArm64/test */
            run {
                val linuxX64Test = model.getCompilation("linuxArm64", "test")
                assertEquals(setOf(KotlinCompilationCoordinatesImpl("linuxArm64", "main")), linuxX64Test.associateCompilations)
            }
        }
    }

    @PluginTargetVersions(pluginVersion = "2.4.0-dev-8449+")
    @Test
    fun testSwiftPMImportIdeModel() = mpp.doTest(runImport = false) {
        runAfterImport {
            val builtGradleModel = buildKotlinMPPGradleModel()
            val model = builtGradleModel.getNotNullByProjectPathOrThrow(":")
            assertEquals(false, model.swiftPMImportModel?.hasSwiftPMDependencies)
            assertEquals(":integrateLinkagePackage", model.swiftPMImportModel?.integrateLinkagePackageTaskPath)
            assertEquals("KotlinMultiplatformLinkedPackage", model.swiftPMImportModel?.magicPackageName)
        }
    }

    @PluginTargetVersions(pluginVersion = "2.4.0-dev-8449+")
    @Test
    fun testDisabledSwiftPMImportIdeModel() = mpp.doTest(runImport = false) {
        runAfterImport {
            val builtGradleModel = buildKotlinMPPGradleModel()
            val model = builtGradleModel.getNotNullByProjectPathOrThrow(":")
            assertEquals(null, model.swiftPMImportModel)
        }
    }
}

private fun KotlinMPPGradleModel.getCompilation(targetName: String, compilationName: String): KotlinCompilation {
    return findCompilation(KotlinCompilationCoordinatesImpl(targetName, compilationName))
        ?: throw AssertionFailedError("Missing compilation: $targetName/$compilationName")
}
