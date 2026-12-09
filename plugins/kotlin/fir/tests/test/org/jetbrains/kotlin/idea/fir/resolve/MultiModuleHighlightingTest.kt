// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.resolve

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.impl.PsiModificationTrackerImpl
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.config.LanguageVersion
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.base.util.sdk
import org.jetbrains.kotlin.idea.caches.resolve.checkMultiModuleHighlighting
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinCompilerStandalone
import org.jetbrains.kotlin.idea.test.addModuleDependency
import org.jetbrains.kotlin.idea.test.addModuleLibrary
import org.jetbrains.kotlin.idea.test.addMultiJarModuleLibrary
import org.jetbrains.kotlin.idea.test.allKotlinFiles
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.setupKotlinFacet
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.idea.util.sourceRoots
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.jupiter.api.Test
//import org.jetbrains.kotlin.samWithReceiver.SamWithReceiverPluginNames.ANNOTATION_OPTION_NAME
//import org.jetbrains.kotlin.samWithReceiver.SamWithReceiverPluginNames.PLUGIN_ID
import java.io.File
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.absoluteValue
import kotlin.time.Duration.Companion.minutes

/**
 * Checks the highlighting of the modules of the test data directory `<test name>`, with the dependencies that each test sets.
 * The tests of the class share one project.
 */
@TestApplication
class MultiModuleHighlightingTest {
    private val fixture by kotlinMultiModuleTestFixture(projectFixture, IDEA_TEST_DATA_DIR.resolve("multiModuleHighlighting").slashedPath)

    private val project get() = fixture.project

    @Test
    fun testVisibility(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        val module1 = fixture.module("m1")
        val module2 = fixture.module("m2")

        module2.addModuleDependency(module1)

        checkMultiModuleHighlighting(fixture)
    }

    @Test
    fun testDependency(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        val module1 = fixture.module("m1")
        val module2 = fixture.module("m2")
        val module3 = fixture.module("m3")
        val module4 = fixture.module("m4")

        module2.addModuleDependency(module1)

        module1.addModuleDependency(module2)

        module3.addModuleDependency(module2)

        module4.addModuleDependency(module1)
        module4.addModuleDependency(module2)
        module4.addModuleDependency(module3)

        checkMultiModuleHighlighting(fixture)
    }

    @Test
    fun testLazyResolvers(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        val module1 = fixture.module("m1")
        val module2 = fixture.module("m2")
        val module3 = fixture.module("m3")

        module3.addModuleDependency(module2)
        module3.addModuleDependency(module1)

        checkMultiModuleHighlighting(fixture) { project.allKotlinFiles().filter { "m3" in it.name } }
    }

    @Test
    fun testRecomputeResolversOnChange(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        val module1 = fixture.module("m1")
        val module2 = fixture.module("m2")
        val module3 = fixture.module("m3")

        module2.addModuleDependency(module1)
        module3.addModuleDependency(module2)
        // Ensure modules have the same SDK instance, and not two distinct SDKs with the same path
        ModuleRootModificationUtil.setModuleSdk(module2, module1.sdk)

        checkMultiModuleHighlighting(fixture) { project.allKotlinFiles().filter { "m2" in it.name } }
        withContext(Dispatchers.EDT) {
            val m2ContentRoot = ModuleRootManager.getInstance(module1).contentRoots.single()
            val m1 = m2ContentRoot.findChild("m1.kt")!!
            val m1doc = FileDocumentManager.getInstance().getDocument(m1)!!
            project.executeWriteCommand("a") {
                m1doc.insertString(m1doc.textLength, "fun foo() = 1")
                PsiDocumentManager.getInstance(project).commitAllDocuments()
            }
            val m1ContentRoot = ModuleRootManager.getInstance(module2).contentRoots.single()
            val m2 = m1ContentRoot.findChild("m2.kt")!!
            val m2doc = FileDocumentManager.getInstance().getDocument(m2)!!
            project.executeWriteCommand("a") {
                m2doc.insertString(m2doc.textLength, "fun foo() = 1")
                PsiDocumentManager.getInstance(project).commitAllDocuments()
            }
        }

        checkMultiModuleHighlighting(fixture) { project.allKotlinFiles().filter { "m2" in it.name } }
        edtWriteAction {
            (PsiModificationTracker.getInstance(project) as PsiModificationTrackerImpl).incOutOfCodeBlockModificationCounter()
        }
        checkMultiModuleHighlighting(fixture) { project.allKotlinFiles().filter { "m2" in it.name } }
    }

    @Test
    fun testTestRoot(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        val module1 = fixture.module("m1", hasTestRoot = true)
        val module2 = fixture.module("m2", hasTestRoot = true)
        val module3 = fixture.module("m3", hasTestRoot = true)

        module3.addModuleDependency(module1, dependencyScope = DependencyScope.TEST)
        module3.addModuleDependency(module2, dependencyScope = DependencyScope.TEST)
        module2.addModuleDependency(module1, dependencyScope = DependencyScope.COMPILE)

        checkMultiModuleHighlighting(fixture)
    }

    @Test
    fun testLanguageVersionsViaFacets(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        val m1 = fixture.module("m1")
        val m2 = fixture.module("m2")
        withContext(Dispatchers.EDT) {
            m1.setupKotlinFacet {
                settings.languageLevel = LanguageVersion.KOTLIN_1_6
            }
            m2.setupKotlinFacet {
                settings.languageLevel = LanguageVersion.KOTLIN_1_7
            }
        }

        m1.addModuleDependency(m2)
        m2.addModuleDependency(m1)

        checkMultiModuleHighlighting(fixture)
    }

//    fun testSamWithReceiverExtension() {
//        val module1 = module("m1").setupKotlinFacet {
//            if (settings.compilerArguments == null) error("Compiler arguments should not be null")
//            settings.updateCompilerArguments {
//                pluginOptions = arrayOf("plugin:$PLUGIN_ID:${ANNOTATION_OPTION_NAME}=anno.A")
//            }
//        }
//
//        val module2 = module("m2").setupKotlinFacet {
//            if (settings.compilerArguments == null) error("Compiler arguments should not be null")
//            settings.updateCompilerArguments {
//                pluginOptions = arrayOf("plugin:$PLUGIN_ID:${ANNOTATION_OPTION_NAME}=anno.B")
//            }
//        }
//
//
//        module1.addDependency(module2)
//        module2.addDependency(module1)
//
//        checkHighlightingInProject()
//    }

    @Test
    fun testResolutionAnchorsAndBuiltins(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        val testDataPath = fixture.testDataPath + fixture.getTestName(true)
        val jarForCompositeLibrary = KotlinCompilerStandalone(
            sources = listOf(File("$testDataPath/compositeLibraryPart"))
        ).compile()
        val stdlibJarForCompositeLibrary = TestKotlinArtifacts.kotlinStdlib
        val jarForSourceDependentLibrary = KotlinCompilerStandalone(
            sources = listOf(File("$testDataPath/sourceDependentLibrary"))
        ).compile()

        val dependencyModule = fixture.module("dependencyModule")
        val anchorModule = fixture.module("anchor")
        val sourceModule = fixture.module("sourceModule")

        val sourceDependentLibraryName = "sourceDependentLibrary"
        withContext(Dispatchers.EDT) {
            sourceModule.addMultiJarModuleLibrary(listOf(stdlibJarForCompositeLibrary.toFile(), jarForCompositeLibrary), "compositeLibrary")
            sourceModule.addModuleLibrary(jarForSourceDependentLibrary, sourceDependentLibraryName)
        }
        anchorModule.addModuleDependency(dependencyModule)


        checkMultiModuleHighlighting(fixture)
        dependencyModule.modifyTheOnlySourceFile()
        checkMultiModuleHighlighting(fixture)
    }

    private suspend fun Module.modifyTheOnlySourceFile() {
        val ktFile = readAction {
            val sourceRoot = sourceRoots.singleOrNull() ?: error("Expected single source root in a test module")
            assert(sourceRoot.isDirectory) { "Source root of a test module is not a directory" }
            sourceRoot.children.singleOrNull()?.toPsiFile(project) as? KtFile
                ?: error("Expected single .kt file in a test source module")
        }

        val stubFunctionName = "fn${System.currentTimeMillis()}_${ThreadLocalRandom.current().nextInt().toLong().absoluteValue}"
        WriteCommandAction.runWriteCommandAction(project) {
            ktFile.add(
                KtPsiFactory(project).createFunction("fun $stubFunctionName() {}")
            )
        }
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}
