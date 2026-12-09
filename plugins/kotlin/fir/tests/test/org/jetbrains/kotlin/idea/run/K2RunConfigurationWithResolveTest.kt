// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.run

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture.Companion.heavyJavaCodeInsightFixture
import com.intellij.openapi.application.EDT
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiManager
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.asJava.classes.KtLightClass
import org.jetbrains.kotlin.asJava.toLightMethods
import org.jetbrains.kotlin.config.LanguageVersionSettings
import org.jetbrains.kotlin.config.LanguageVersionSettingsImpl
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinMainFunctionDetector
import org.jetbrains.kotlin.idea.base.codeInsight.findMainOwner
import org.jetbrains.kotlin.idea.base.projectStructure.withLanguageVersionSettings
import org.jetbrains.kotlin.idea.base.util.module
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinPluginLayout
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.idea.test.withCustomLanguageAndApiVersion
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.allChildren
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.minutes

/**
 * Checks the main function detection and the run configurations of the `// yes` and `// no` functions of the project `mainInTest`.
 * The test gets a new heavy project.
 */
@TestApplication
class K2RunConfigurationWithResolveTest {
    private val fixture by heavyJavaCodeInsightFixture(TEST_DATA_DIR.slashedPath)

    private val testProject by lazy { RunConfigurationTestProject(fixture, TEST_DATA_DIR) }

    @AfterEach
    fun tearDownProject() {
        testProject.tearDown()
    }

    @Test
    fun testMainInTest(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        testProject.configureProject()
        val configuredModule = testProject.defaultConfiguredModule
        val project = fixture.project
        val module = fixture.module

        val languageVersion = KotlinPluginLayout.standaloneCompilerVersion.languageVersion
        // The PSI walk runs on the EDT, because the main class check starts the dumb mode in the walk.
        withContext(Dispatchers.EDT) {
            withCustomLanguageAndApiVersion(project, module, languageVersion, apiVersion = null) {
                val runConfiguration = testProject.createConfigurationFromMain("some.main")
                val javaParameters = getJavaRunParameters(runConfiguration)

                assertTrue(javaParameters.classPath.rootDirs.contains(configuredModule.srcOutputDir))
                assertTrue(javaParameters.classPath.rootDirs.contains(configuredModule.testOutputDir))

                fun VirtualFile.findKtFiles(): List<VirtualFile> {
                    return children.filter { it.isDirectory }.flatMap { it.findKtFiles() } + children.filter { it.extension == "kt" }
                }

                val files = configuredModule.srcDir?.findKtFiles().orEmpty()
                val psiManager = PsiManager.getInstance(project)

                for (file in files) {
                    val ktFile = psiManager.findFile(file) as? KtFile ?: continue
                    val languageVersionSettings = defaultLanguageVersionSettings()

                    module.withLanguageVersionSettings(languageVersionSettings) {
                        var functionCandidates: List<KtNamedFunction>? = null
                        ktFile.acceptChildren(
                            object : KtTreeVisitorVoid() {
                                override fun visitNamedFunction(function: KtNamedFunction) {
                                    functionCandidates = functionVisitor(languageVersionSettings, function)
                                }
                            }
                        )
                        val foundMainCandidates = functionCandidates?.isNotEmpty() ?: false
                        assertTrue(
                            foundMainCandidates,
                            "function candidates expected to be found for $file",
                        )

                        val foundMainFileContainer = KotlinMainFunctionDetector.getInstance().findMainOwner(ktFile)

                        if (functionCandidates?.any { it.isMainFunction(languageVersionSettings) } == true) {
                            assertNotNull(
                                foundMainFileContainer,
                                "$file: Kotlin configuration producer should produce configuration for $file",
                            )
                        } else {
                            assertNull(
                                foundMainFileContainer,
                                "$file: Kotlin configuration producer shouldn't produce configuration for $file",
                            )
                        }

                    }
                }
            }
        }
    }

    private fun defaultLanguageVersionSettings(): LanguageVersionSettings {
        val bundledKotlinVersion = KotlinPluginLayout.standaloneCompilerVersion
        return LanguageVersionSettingsImpl(bundledKotlinVersion.languageVersion, bundledKotlinVersion.apiVersion)
    }

    private val detectorConfiguration = KotlinMainFunctionDetector.Configuration()

    private fun KtNamedFunction.isMainFunction(languageSettings: LanguageVersionSettings) =
        KotlinMainFunctionDetector.getInstance().isMain(this, detectorConfiguration)

    private fun functionVisitor(fileLanguageSettings: LanguageVersionSettings, function: KtNamedFunction): List<KtNamedFunction> {
        val project = function.project
        val file = function.containingKtFile
        val options = function.bodyExpression?.allChildren?.filterIsInstance<PsiComment>()
            ?.map { it.text.trim().replace("//", "").trim() }
            ?.filter { it.isNotBlank() }?.toList() ?: emptyList()
        val functionCandidates = file.collectDescendantsOfType<PsiComment>()
            .filter {
                val option = it.text.trim().replace("//", "").trim()
                "yes" == option || "no" == option
            }
            .mapNotNull { it.getParentOfType<KtNamedFunction>(true) }

        if (options.isNotEmpty()) {
            val assertIsMain = "yes" in options
            val assertIsNotMain = "no" in options

            val isMainFunction = function.isMainFunction(fileLanguageSettings)
            val functionCandidatesAreMain = functionCandidates.map { it.isMainFunction(fileLanguageSettings) }
            val anyFunctionCandidatesAreMain = functionCandidatesAreMain.any { it }
            val allFunctionCandidatesAreNotMain = functionCandidatesAreMain.none { it }

            val text = function.containingFile.text

            val module = file.module!!
            val containingClass = function.toLightMethods().first().containingClass
            val kotlinOrigin = (containingClass as? KtLightClass)?.kotlinOrigin
            val mainClassName = if (kotlinOrigin is KtObjectDeclaration && kotlinOrigin.isCompanion()) {
                // Run configuration for companion object is created for the owner class
                // i.e. `foo.Bar` instead of `foo.Bar.Companion`
                containingClass.parent as PsiClass
            } else {
                containingClass
            }?.qualifiedName!!
            val findMainClassFileSlowResolve = if (text.contains("NO-DUMB-MODE")) {
                findMainClassFile(module, mainClassName, true)
            } else {
                val findMainClassFileResult = AtomicReference<KtFile>()
                DumbModeTestUtils.runInDumbModeSynchronously(project) {
                    findMainClassFileResult.set(findMainClassFile(module, mainClassName, true))
                }
                findMainClassFileResult.get()
            }

            val findMainClassFile = findMainClassFile(module, mainClassName, false)
            assertEquals(
                findMainClassFileSlowResolve,
                findMainClassFile,
                "findMainClassFile $mainClassName in useSlowResolve $findMainClassFileSlowResolve mode diff from normal mode $findMainClassFile",
            )

            if (assertIsMain) {
                assertTrue(isMainFunction, "$file: The function ${function.fqName?.asString()} should be main")
                if (anyFunctionCandidatesAreMain) {
                    assertEquals(file, findMainClassFile, "$file: The function ${function.fqName?.asString()} is main")
                }
            }
            if (assertIsNotMain) {
                assertFalse(isMainFunction, "$file: The function ${function.fqName?.asString()} should NOT be main")
                if (allFunctionCandidatesAreNotMain) {
                    assertNull(findMainClassFile, "$file / $findMainClassFile: The function ${function.fqName?.asString()} is NOT main")
                }
            }

            val foundMainContainer = KotlinMainFunctionDetector.getInstance().findMainOwner(function)

            if (isMainFunction) {
                testProject.createConfigurationFromMain(function.fqName?.asString()!!).checkConfiguration()

                assertNotNull(
                    foundMainContainer,
                    "$file: Kotlin configuration producer should produce configuration for ${function.fqName?.asString()}",
                )
            } else {
                try {
                    testProject.createConfigurationFromMain(function.fqName?.asString()!!).checkConfiguration()
                    fail<Unit>(
                        "$file: configuration for function ${function.fqName?.asString()} at least shouldn't pass checkConfiguration()",
                    )
                } catch (expected: Throwable) {
                    // ignore
                }

                if (text.startsWith("// entryPointExists")) {
                    assertNotNull(
                        foundMainContainer,
                        "$file: Kotlin configuration producer should produce configuration for ${function.fqName?.asString()}",
                    )
                } else {
                    assertNull(
                        foundMainContainer,
                        "Kotlin configuration producer shouldn't produce configuration for ${function.fqName?.asString()}",
                    )
                }
            }
        }
        return functionCandidates
    }

    private companion object {
        val TEST_DATA_DIR: File = IDEA_TEST_DATA_DIR.resolve("run")
    }
}
