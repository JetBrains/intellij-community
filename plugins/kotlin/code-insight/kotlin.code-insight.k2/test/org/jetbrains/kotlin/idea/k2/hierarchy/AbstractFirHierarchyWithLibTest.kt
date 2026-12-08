// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.hierarchy

import com.intellij.ide.hierarchy.HierarchyBrowserBaseEx
import com.intellij.ide.hierarchy.type.TypeHierarchyTreeStructure
import com.intellij.psi.PsiClass
import com.intellij.testFramework.PlatformTestUtil
import org.jetbrains.kotlin.idea.KotlinHierarchyViewTester
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.k2.codeinsight.hierarchy.types.KotlinTypeHierarchyTreeStructure
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInfo
import java.io.File

/**
 * Runs the type hierarchy tests of [KotlinHierarchyViewTester] for a library class with sources.
 * The first file of the test data directory names the class in the `// BASE_CLASS: ` directive.
 */
abstract class AbstractFirHierarchyWithLibTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private lateinit var testName: String

    @BeforeEach
    fun rememberTestName(testInfo: TestInfo) {
        testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false)
    }

    /**
     * Runs the test of the test data directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(folderName: String) {
        val tester = KotlinHierarchyViewTester(fixture)
        val testDataDirectory = File(folderName)
        val filesToConfigure = tester.filesToConfigure(testDataDirectory)
        val file = filesToConfigure.first()
        val directive = InTextDirectivesUtils.findLinesWithPrefixesRemoved(
            File(testDataDirectory, file).readText(),
            "// BASE_CLASS: "
        ).singleOrNull() ?: error("File should contain BASE_CLASS directive")

        tester.doHierarchyTest(testDataDirectory, testName, {
            val project = fixture.project
            val targetClass = KotlinHierarchyViewTester.findTargetLibraryClass(project, directive.trim())

            when (targetClass) {
                is PsiClass ->
                    TypeHierarchyTreeStructure(
                        project,
                        targetClass,
                        HierarchyBrowserBaseEx.SCOPE_PROJECT
                    )
                is KtClassOrObject ->
                    KotlinTypeHierarchyTreeStructure(
                        project,
                        targetClass,
                        HierarchyBrowserBaseEx.SCOPE_PROJECT
                    )
                else -> error("Could not find java class or kotlin class: $directive")
            }
        }, *filesToConfigure)
    }

    companion object {
        private val DESCRIPTOR = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
