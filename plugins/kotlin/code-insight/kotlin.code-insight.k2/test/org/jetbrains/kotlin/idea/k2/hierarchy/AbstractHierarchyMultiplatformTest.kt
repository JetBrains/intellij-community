// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.hierarchy

import com.intellij.ide.hierarchy.HierarchyBrowserBaseEx
import com.intellij.ide.hierarchy.HierarchyTreeStructure
import com.intellij.openapi.application.readActionBlocking
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.codeInsight.hierarchy.HierarchyViewTestFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.runInEdtAndGet
import org.jetbrains.kotlin.idea.k2.codeinsight.hierarchy.overrides.KotlinOverrideTreeStructure
import org.jetbrains.kotlin.idea.k2.codeinsight.hierarchy.types.KotlinSubtypesHierarchyTreeStructure
import org.jetbrains.kotlin.idea.k2.codeinsight.hierarchy.types.KotlinSupertypesHierarchyTreeStructure
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.configureMultiPlatformModuleStructure
import org.jetbrains.kotlin.idea.test.kotlinLightMultiplatformCodeInsightFixture
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInfo
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the type and method hierarchy tests on the light multiplatform project with the files of the test.
 * The expected structure is in `<test name>_verification.xml`, where the test name has no `test` prefix and starts with a lowercase letter.
 * The test creates the tree structure on the EDT, because the override tree structure runs a modal progress. It checks the structure in a read action.
 */
abstract class AbstractHierarchyMultiplatformTest {
    private val fixture by kotlinLightMultiplatformCodeInsightFixture()
    private lateinit var testName: String

    @BeforeEach
    fun rememberTestName(testInfo: TestInfo) {
        testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    }

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it with one of the `do*HierarchyTest` methods.
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(testPath: String, treeStructureComputable: (VirtualFile) -> HierarchyTreeStructure) {
        val (_, mainFile) = runInEdtAndGet { fixture.configureMultiPlatformModuleStructure(testPath) }

        val expectedStructure = FileUtilRt.loadFile(File(fixture.testDataPath, testName + "_verification.xml"))
        val treeStructure = runInEdtAndGet { treeStructureComputable(mainFile!!) }
        timeoutRunBlocking(5.minutes) {
            readActionBlocking {
                HierarchyViewTestFixture.doHierarchyTest(treeStructure, expectedStructure)
            }
        }
    }

    protected fun doSubClassHierarchyTest(folderName: String) = doTest(folderName) { mainFile ->
        KotlinSubtypesHierarchyTreeStructure(
            fixture.project,
            (PsiManager.getInstance(fixture.project).findFile(mainFile) as KtFile).declarations.filterIsInstance<KtClassOrObject>().first(),
            HierarchyBrowserBaseEx.SCOPE_PROJECT
        )
    }

    protected fun doSuperClassHierarchyTest(folderName: String) = doTest(folderName) { mainFile ->
        KotlinSupertypesHierarchyTreeStructure(
            fixture.project,
            (PsiManager.getInstance(fixture.project).findFile(mainFile) as KtFile).declarations.filterIsInstance<KtClassOrObject>().first()
        )
    }

    protected fun doMethodHierarchyTest(folderName: String) = doTest(folderName) { mainFile ->
        val project = fixture.project
        val ktFile = PsiManager.getInstance(project).findFile(mainFile) as KtFile
        val callableDeclaration = ktFile.declarations.filterIsInstance<KtClassOrObject>()
            .firstOrNull()?.declarations
            ?.filterIsInstance<KtCallableDeclaration>()
            ?.firstOrNull() ?: ktFile.declarations.filterIsInstance<KtCallableDeclaration>().firstOrNull()
        ?: error("No callable declaration found in file: ${ktFile.name}")
        KotlinOverrideTreeStructure(project, callableDeclaration)
    }
}
