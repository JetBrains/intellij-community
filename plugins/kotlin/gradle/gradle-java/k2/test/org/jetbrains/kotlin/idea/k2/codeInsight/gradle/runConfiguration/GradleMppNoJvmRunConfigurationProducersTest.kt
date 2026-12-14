// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.gradle.runConfiguration

import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.testFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.idea.codeInsight.gradle.GradleKotlinTestUtils.listRepositories
import org.jetbrains.kotlin.idea.codeInsight.gradle.KotlinGradlePluginVersions
import org.jetbrains.kotlin.idea.gradleJava.testing.KotlinMultiplatformAllInDirectoryConfigurationProducer
import org.jetbrains.kotlin.idea.gradleJava.testing.KotlinMultiplatformAllInPackageConfigurationProducer
import org.jetbrains.kotlin.idea.gradleJava.testing.js.KotlinMultiplatformJsTestClassGradleConfigurationProducer
import org.jetbrains.kotlin.idea.gradleJava.testing.js.KotlinMultiplatformJsTestMethodGradleConfigurationProducer
import org.jetbrains.kotlin.idea.gradleJava.testing.native.KotlinMultiplatformNativeTestClassGradleConfigurationProducer
import org.jetbrains.kotlin.idea.gradleJava.testing.native.KotlinMultiplatformNativeTestMethodGradleConfigurationProducer
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.plugins.gradle.execution.test.producer.GradleTestRunConfigurationProducerTestFixture
import org.jetbrains.plugins.gradle.execution.test.producer.GradleTestRunConfigurationProducerTestFixture.ModuleData
import org.jetbrains.plugins.gradle.execution.test.producer.GradleTestRunConfigurationProducerTestFixture.ProjectData
import org.jetbrains.plugins.gradle.execution.test.producer.gradleTestRunConfigurationProducerFixture
import org.jetbrains.plugins.gradle.util.findChildByType
import org.jetbrains.plugins.gradle.util.runReadActionAndWait
import org.junit.jupiter.api.Test
import java.util.function.Function

/**
 * See paired [org.jetbrains.kotlin.idea.k2.codeInsight.gradle.runConfiguration.GradleMppJvmRunConfigurationProducersTest4].
 * The idea behind the "NoJvm" subset of tests is that jvm target test tasks are discovered by Gradle plugin, not kotlin.
 * If a project has no jvm target (as here) and other ones producers mistakenly delegate to Gradle plugin tests are not available.
 */
@TestApplication
class GradleMppNoJvmRunConfigurationProducersTest216 {

    private val producer: GradleTestRunConfigurationProducerTestFixture get() = producerFixture.get()
    private val projectData: ProjectData get() = projectDataFixture.get()

    //// ALL IN CLASS /////

    @Test
    fun allTestsInJsClass() {
        producer.assertConfigurationFromContext<KotlinMultiplatformJsTestClassGradleConfigurationProducer>(
            """:cleanJsLegacyBrowserTest :jsLegacyBrowserTest --tests "org.jetbrains.JsTests"""",
            runReadActionAndWait {
                val psiClass = projectData["project.jsTest"]["org.jetbrains.JsTests"].element
                psiClass
            }
        )
    }

    @Test
    fun allTestsInNativeClass() {
        producer.assertConfigurationFromContext<KotlinMultiplatformNativeTestClassGradleConfigurationProducer>(
            """:cleanNativeTest :nativeTest --tests "org.jetbrains.NativeTests"""",
            runReadActionAndWait {
                val psiClass = projectData["project.nativeTest"]["org.jetbrains.NativeTests"].element
                psiClass
            }
        )
    }

    //// METHOD /////

    @Test
    fun testForJsMethod() {
        producer.assertConfigurationFromContext<KotlinMultiplatformJsTestMethodGradleConfigurationProducer>(
            """:cleanJsLegacyBrowserTest :jsLegacyBrowserTest --tests "org.jetbrains.JsTests.jsTest"""",
            runReadActionAndWait {
                val psiMethod = projectData["project.jsTest"]["org.jetbrains.JsTests"]["jsTest"].element
                psiMethod
            }
        )
    }

    @Test
    fun testForNativeMethod() {
        producer.assertConfigurationFromContext<KotlinMultiplatformNativeTestMethodGradleConfigurationProducer>(
            """:cleanNativeTest :nativeTest --tests "org.jetbrains.NativeTests.nativeTest"""",
            runReadActionAndWait {
                val psiMethod = projectData["project.nativeTest"]["org.jetbrains.NativeTests"]["nativeTest"].element
                psiMethod
            }
        )
    }

    //// ALL IN PACKAGE /////

    @Test
    fun allTestsInJsPackage() {
        producer.assertConfigurationFromContext<KotlinMultiplatformAllInPackageConfigurationProducer>(
            """:cleanJsLegacyBrowserTest :jsLegacyBrowserTest --tests "org.jetbrains.*"""",
            runReadActionAndWait {
                val jetBrainsDir = projectData["project.jsTest"]["org.jetbrains.JsTests"].element.containingFile.containingDirectory
                jetBrainsDir
            }
        )
    }

    @Test
    fun allTestsInNativePackage() {
        producer.assertConfigurationFromContext<KotlinMultiplatformAllInPackageConfigurationProducer>(
            """:cleanNativeTest :nativeTest --tests "org.jetbrains.*"""",
            runReadActionAndWait {
                val jetBrainsDir =
                    projectData["project.nativeTest"]["org.jetbrains.NativeTests"].element.containingFile.containingDirectory
                jetBrainsDir
            }
        )
    }

    //// ALL IN DIRECTORY /////

    @Test
    fun allTestsInJsDirectory() {
        producer.assertConfigurationFromContext<KotlinMultiplatformAllInDirectoryConfigurationProducer>(
            """:cleanJsLegacyBrowserTest :jsLegacyBrowserTest""",
            runReadActionAndWait {
                val jetBrainsDir = projectData["project.jsTest"]["org.jetbrains.JsTests"].element.containingFile.containingDirectory
                val kotlinDir = jetBrainsDir.parentDirectory?.parentDirectory!!
                kotlinDir
            }
        )
    }

    @Test
    fun allTestsInNativeDirectory() {
        producer.assertConfigurationFromContext<KotlinMultiplatformAllInDirectoryConfigurationProducer>(
            """:cleanNativeTest :nativeTest""",
            runReadActionAndWait {
                val jetBrainsDir =
                    projectData["project.nativeTest"]["org.jetbrains.NativeTests"].element.containingFile.containingDirectory
                val kotlinDir = jetBrainsDir.parentDirectory?.parentDirectory!!
                kotlinDir
            }
        )
    }

    //// ALL IN MODULE /////

    @Test
    fun allTestsInJsModule() {
        producer.assertConfigurationFromContext<KotlinMultiplatformAllInDirectoryConfigurationProducer>(
            """:cleanJsLegacyBrowserTest :jsLegacyBrowserTest""",
            runReadActionAndWait {
                val jetBrainsDir = projectData["project.jsTest"]["org.jetbrains.JsTests"].element.containingFile.containingDirectory
                val kotlinDir = jetBrainsDir.parentDirectory?.parentDirectory
                val moduleDirectory = kotlinDir?.parentDirectory
                moduleDirectory!!
            }
        )
    }

    @Test
    fun allTestsInNativeModule() {
        producer.assertConfigurationFromContext<KotlinMultiplatformAllInDirectoryConfigurationProducer>(
            """:cleanNativeTest :nativeTest""",
            runReadActionAndWait {
                val jetBrainsDir =
                    projectData["project.nativeTest"]["org.jetbrains.NativeTests"].element.containingFile.containingDirectory
                val kotlinDir = jetBrainsDir.parentDirectory?.parentDirectory
                val moduleDirectory = kotlinDir?.parentDirectory
                moduleDirectory!!
            }
        )
    }

    companion object {
        // The tests are incompatible with Gradle 9.0 - KTIJ-34799
        private const val LATEST_GRADLE_VERSION_BEFORE_9 = "8.14.5"

        private val KOTLIN_TEST_CLASS_FINDER = Function<PsiFile, PsiClass> {
            it.findChildByType<KtClass>().toLightClass() ?: throw RuntimeException("Couldn't extract Kotlin class")
        }

        // The class runs on its own Gradle version, not on BASE_GRADLE_VERSION of the producer fixture.
        // No test changes the imported project, so the class imports it once.
        private val importingFixture = gradleImportingFixture(LATEST_GRADLE_VERSION_BEFORE_9) {
            it.assumeGradleVersion = GradleImportingFixtureOptions.NO_VERSION_CHECK
        }
        private val producerFixture = importingFixture.gradleTestRunConfigurationProducerFixture(KOTLIN_TEST_CLASS_FINDER)
        private val projectDataFixture = testFixture("projectDataFixture") {
            val importing = importingFixture.init()
            val producer = producerFixture.init()
            val projectData = withContext(Dispatchers.IO) {
                producer.generateAndImportMppNoJvmProject(importing)
            }
            initialized(projectData) { }
        }

        private fun GradleTestRunConfigurationProducerTestFixture.generateAndImportMppNoJvmProject(importing: GradleImportingTestFixture): ProjectData {
            val jsTestsFile = importing.createProjectSubFile(
                "src/jsTest/kotlin/org/jetbrains/JsTests.kt", """ 
            package org.jetbrains
            
            import kotlin.test.Test

            class JsTests {
                @Test
                fun jsTest() {}
            }
                """.trimIndent()
            )

            val nativeTestSuiteFile = importing.createProjectSubFile(
                "src/nativeTest/kotlin/org/jetbrains/NativeTests.kt", """ 
            package org.jetbrains
            
            import kotlin.test.Test

            class NativeTests {
                @Test
                fun nativeTest() {}

            }
                """.trimIndent()
            )

            importing.createSettingsFile {
                setProjectName("project")
            }

            importing.createBuildFile {
                withPlugin("org.jetbrains.kotlin.multiplatform", KotlinGradlePluginVersions.latestStable.toString())
                withPrefix {
                    code(
                        """
                    repositories {
                        ${listRepositories(false, importing.currentGradleVersion.version)}                    
                    }
                    """.trimIndent()
                    )
                }

                withPostfix {
                    code(
                        """
                    kotlin {
                        js(BOTH) {
                            browser {
                            }
                        }
                        
                        def hostOs = System.getProperty("os.name")
                        def isMingwX64 = hostOs.startsWith("Windows")
                        def nativeTarget
                        if (hostOs == "Mac OS X") nativeTarget = macosX64('native')
                        else if (hostOs == "Linux") nativeTarget = linuxX64("native")
                        else if (isMingwX64) nativeTarget = mingwX64("native")
                        else throw new GradleException("Host OS is not supported in Kotlin/Native.")
                        
                        sourceSets {
                            commonMain { }
                            commonTest {
                                dependencies {
                                    implementation kotlin('test')
                                }
                            }
                            jsMain { }
                            jsTest { }
                            nativeMain { }
                            nativeTest { }
                        }
                    }
                """.trimIndent()
                    )
                }
            }

            importing.importProject()
            importing.assertModulesContains(
                "project.jsMain",
                "project.jsTest",
                "project.nativeMain",
                "project.nativeTest",
                "project.commonMain",
                "project.commonTest"
            )
            val projectDir = findPsiDirectory(".")

            val jsTestModuleDir = findPsiDirectory("src/jsTest")
            val jsTestModuleTesSuite = extractClassData(jsTestsFile)

            val nativeTestModuleDir = findPsiDirectory("src/nativeTest")
            val nativeTestModuleTesSuite = extractClassData(nativeTestSuiteFile)

            return ProjectData(
                ModuleData("project", projectDir),
                ModuleData("project.jsTest", jsTestModuleDir, jsTestModuleTesSuite),
                ModuleData("project.nativeTest", nativeTestModuleDir, nativeTestModuleTesSuite)
            )
        }
    }
}
