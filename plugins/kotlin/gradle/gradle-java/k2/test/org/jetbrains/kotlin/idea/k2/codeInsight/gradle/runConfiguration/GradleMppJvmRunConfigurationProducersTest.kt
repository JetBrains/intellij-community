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
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.plugins.gradle.execution.test.producer.GradleTestRunConfigurationProducerTestFixture
import org.jetbrains.plugins.gradle.execution.test.producer.GradleTestRunConfigurationProducerTestFixture.ModuleData
import org.jetbrains.plugins.gradle.execution.test.producer.GradleTestRunConfigurationProducerTestFixture.ProjectData
import org.jetbrains.plugins.gradle.execution.test.producer.gradleTestRunConfigurationProducerFixture
import org.jetbrains.plugins.gradle.execution.test.runner.TestClassGradleConfigurationProducer
import org.jetbrains.plugins.gradle.execution.test.runner.TestMethodGradleConfigurationProducer
import org.jetbrains.plugins.gradle.util.findChildByType
import org.jetbrains.plugins.gradle.util.runReadActionAndWait
import org.junit.jupiter.api.Test
import java.util.function.Function
import java.util.function.Predicate

/**
 * See paired [GradleMppNoJvmRunConfigurationProducersTest216]
 */
@TestApplication
class GradleMppJvmRunConfigurationProducersTest4 {

    private val producer: GradleTestRunConfigurationProducerTestFixture get() = producerFixture.get()
    private val projectData: ProjectData get() = projectDataFixture.get()

    @Test
    fun allTestsInJvmClass() {
        producer.assertConfigurationFromContext<TestClassGradleConfigurationProducer>(
            """:cleanJvmTest :jvmTest --tests "org.jetbrains.JvmTests"""",
            runReadActionAndWait {
                val psiClass = projectData["project.jvmTest"]["org.jetbrains.JvmTests"].element
                psiClass
            }
        )
    }

    @Test
    fun testForJvmMethod() {
        producer.assertConfigurationFromContext<TestMethodGradleConfigurationProducer>(
            """:cleanJvmTest :jvmTest --tests "org.jetbrains.JvmTests.jvmTest"""",
            runReadActionAndWait {
                val psiMethod = projectData["project.jvmTest"]["org.jetbrains.JvmTests"]["jvmTest"].element
                psiMethod
            }
        )
    }

    @Test
    fun allTestsInJvmPackage() {
        producer.assertConfigurationFromContext<KotlinMultiplatformAllInPackageConfigurationProducer>(
            """:cleanJvmTest :jvmTest --tests "org.jetbrains.*"""",
            runReadActionAndWait {
                val jetBrainsDir = projectData["project.jvmTest"]["org.jetbrains.JvmTests"].element.containingFile.containingDirectory
                jetBrainsDir
            }
        )
    }

    @Test
    fun allTestsInJvmDirectory() {
        producer.assertConfigurationFromContext<KotlinMultiplatformAllInDirectoryConfigurationProducer>(
            """:cleanJvmTest :jvmTest""",
            runReadActionAndWait {
                val jetBrainsDir = projectData["project.jvmTest"]["org.jetbrains.JvmTests"].element.containingFile.containingDirectory
                val kotlinDir = jetBrainsDir.parentDirectory?.parentDirectory!!
                kotlinDir
            }
        )
    }

    @Test
    fun allTestsInJvmModule() {
        producer.assertConfigurationFromContext<KotlinMultiplatformAllInDirectoryConfigurationProducer>(
            """:cleanJvmTest :jvmTest""",
            runReadActionAndWait {
                val jetBrainsDir = projectData["project.jvmTest"]["org.jetbrains.JvmTests"].element.containingFile.containingDirectory
                val kotlinDir = jetBrainsDir.parentDirectory?.parentDirectory
                val moduleDirectory = kotlinDir?.parentDirectory
                moduleDirectory!!
            }
        )
    }

    companion object {
        private val KOTLIN_TEST_CLASS_FINDER = Function<PsiFile, PsiClass> {
            it.findChildByType<KtClass>().toLightClass() ?: throw RuntimeException("Couldn't extract Kotlin class")
        }

        // No test changes the imported project, so the class imports it once.
        private val importingFixture = gradleImportingFixture(GradleImportingTestFixture.BASE_GRADLE_VERSION) {
            it.assumeGradleVersion = GradleImportingFixtureOptions.NO_VERSION_CHECK
            it.isWarningsAllowed = Predicate { true }
        }
        private val producerFixture = importingFixture.gradleTestRunConfigurationProducerFixture(KOTLIN_TEST_CLASS_FINDER)
        private val projectDataFixture = testFixture("projectDataFixture") {
            val importing = importingFixture.init()
            val producer = producerFixture.init()
            val projectData = withContext(Dispatchers.IO) {
                producer.generateAndImportMppProject(importing)
            }
            initialized(projectData) { }
        }

        private fun GradleTestRunConfigurationProducerTestFixture.generateAndImportMppProject(importing: GradleImportingTestFixture): ProjectData {
            val jvmTestSuiteFile = importing.createProjectSubFile(
                "src/jvmTest/kotlin/org/jetbrains/JsTests.kt", """ 
            package org.jetbrains
            
            import kotlin.test.Test

            class JvmTests {
                @Test
                fun jvmTest() {}
            }
                """.trimIndent()
            )

            importing.createSettingsFile {
                setProjectName("project")
            }

            importing.createBuildFile {
                withPlugin("org.jetbrains.kotlin.multiplatform", KotlinGradlePluginVersions.V_2_3_20.toString())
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
                        jvm {
                            compilations.all {
                                compileTaskProvider.configure {
                                    compilerOptions {
                                        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8)
                                    }
                                }
                            }
                            testRuns["test"].executionTask.configure {
                                useJUnitPlatform()
                            }
                        }
                        
                        sourceSets {
                            commonMain { }
                            commonTest {
                                dependencies {
                                    implementation kotlin('test')
                                }
                            }
                            jvmMain { }
                            jvmTest { }
                        }
                    }
                """.trimIndent()
                    )
                }
            }

            importing.importProject()
            importing.assertModulesContains(
                "project.jvmMain",
                "project.jvmTest",
                "project.commonMain",
                "project.commonTest"
            )
            val projectDir = findPsiDirectory(".")

            val jvmTestModuleDir = findPsiDirectory("src/jvmTest")
            val jvmTestModuleTesSuite = extractClassData(jvmTestSuiteFile)

            return ProjectData(
                ModuleData("project", projectDir),
                ModuleData("project.jvmTest", jvmTestModuleDir, jvmTestModuleTesSuite),
            )
        }
    }
}
