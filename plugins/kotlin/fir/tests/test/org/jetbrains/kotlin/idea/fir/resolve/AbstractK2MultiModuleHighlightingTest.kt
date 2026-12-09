// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.resolve

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiClassOwner
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNamedElement
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.platform.projectStructure.KotlinAnchorModuleProvider
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.K2IdeKotlinAnchorModuleProvider
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils.findStringWithPrefixes
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.TestMetadataUtil
import org.jetbrains.kotlin.idea.test.addModuleDependency
import org.jetbrains.kotlin.idea.test.addModuleLibrary
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.idea.util.sourceRoots
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import kotlin.time.Duration.Companion.minutes

/**
 * Creates the modules `dependencyModule`, `anchor` and `sourceModule` of the test, and makes `anchor` the anchor module
 * of the library `aLibrary` of `sourceModule`.
 * Then it resolves the reference at the caret of the library file, renames the target, and checks that the reference no longer resolves.
 */
abstract class AbstractK2MultiModuleHighlightingTest {
    private val fixture by kotlinMultiModuleTestFixture(projectFixture, TestMetadataUtil.getTestData(javaClass)!!.slashedPath)

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ timeoutRunBlocking(timeout = 1.minutes) { doTest() } }, javaClass, testDataFilePath)
    }

    private fun setUpModules() {
        val stdLibrary = TestKotlinArtifacts.kotlinStdlib
        val dependencyModule = fixture.module("dependencyModule")
        dependencyModule.addModuleLibrary(stdLibrary.toFile())

        val anchorModule = fixture.module("anchor")
        anchorModule.addModuleLibrary(stdLibrary.toFile())

        val sourceModule = fixture.module("sourceModule")
        sourceModule.addModuleLibrary(stdLibrary.toFile())

        val libraryName = "aLibrary"
        PsiTestUtil.addLibrary(sourceModule, libraryName, "${fixture.testDataPath}/", arrayOf(), arrayOf("_library"))
        anchorModule.addModuleDependency(dependencyModule)

        val anchorMapping = mapOf(libraryName to anchorModule.name)

        val anchorModuleProvider = KotlinAnchorModuleProvider.getInstance(fixture.project) as K2IdeKotlinAnchorModuleProvider
        anchorModuleProvider.setAnchors(anchorMapping)
    }

    private suspend fun doTest() {
        setUpModules()
        val testDataPath = fixture.testDataPath
        val libraryFile = StandardFileSystems.local().refreshAndFindFileByPath("$testDataPath/_library/lib/Elem.kt")!!
        try {
            doTest(libraryFile)
        }
        finally {
            // The next test needs the caret marker in the document of the library file.
            withContext(Dispatchers.EDT) {
                val fileDocumentManager = FileDocumentManager.getInstance()
                fileDocumentManager.getCachedDocument(libraryFile)?.let { fileDocumentManager.reloadFromDisk(it) }
            }
        }
    }

    private fun doTest(libraryFile: VirtualFile) {
        val project = fixture.project
        fixture.configureByExistingFile(libraryFile)
        val psiReference = runReadAction { fixture.file!!.findReferenceAt(fixture.editor!!.caretModel.offset)!! }
        val targetName = runReadAction {
            val target = psiReference.resolve()
            assertNotNull(target)
            (target as PsiNamedElement).name
        }

        val sourceModule = ModuleManager.getInstance(project).findModuleByName("sourceModule")!!
        val testFile = sourceModule.sourceRoots[0].findChild("test.txt")!!
        val text = VfsUtilCore.loadText(testFile)

        assertEquals(findStringWithPrefixes(text, "// expected class:"), targetName)

        val moduleName = findStringWithPrefixes(text, "// module:")!!
        val relativePath = findStringWithPrefixes(text, "// file:")!!
        val dep = ModuleManager.getInstance(project).findModuleByName(moduleName)!!
        val targetFileInTemp = dep.sourceRoots[0].findFileByRelativePath(relativePath)!!
        WriteCommandAction.writeCommandAction(project).run<RuntimeException> {
            // This should trigger cache invalidation.
            val psiFile = (PsiManager.getInstance(project).findFile(targetFileInTemp) as PsiClassOwner)
            val psiClassOrKtClass = psiFile.classes[0].unwrapped!! as PsiNamedElement
            psiClassOrKtClass.setName("Element2")
        }
        assertNull(runReadAction { psiReference.resolve() })
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}
