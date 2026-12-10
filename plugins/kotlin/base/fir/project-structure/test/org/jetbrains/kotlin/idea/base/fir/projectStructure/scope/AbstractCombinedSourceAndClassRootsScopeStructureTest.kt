// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.projectStructure.scope

import com.intellij.openapi.module.Module
import org.jetbrains.kotlin.idea.base.projectStructure.scope.CombinedSourceAndClassRootsScope
import org.jetbrains.kotlin.idea.base.projectStructure.scope.getOrderedRoots
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestContentRootKind
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectModule
import org.jetbrains.kotlin.idea.test.projectStructureTest.projectStructureTestFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue

abstract class AbstractCombinedSourceAndClassRootsScopeStructureTest {
    private val fixture by projectStructureTestFixture(
        projectFixture,
        combinedSourceAndClassRootsScopeTestDataDirectory,
        ScopesTestProjectStructureParser,
    )

    /**
     * Runs the test of the test data directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            fixture.doTest(path) {
                val tester = CombinedSourceAndClassRootsScopeTester(fixture)
                tester.doTest { production, test, library, librarySources, combined ->
                    tester.doTestWithScopes(production, test, library, librarySources, combined)
                }
            }
        }, javaClass, testDataFilePath)
    }

    private fun CombinedSourceAndClassRootsScopeTester.doTestWithScopes(
      combinedProductionScope: CombinedSourceAndClassRootsScope?,
      combinedTestScope: CombinedSourceAndClassRootsScope?,
      combinedLibraryScope: CombinedSourceAndClassRootsScope?,
      combinedLibrarySourcesScope: CombinedSourceAndClassRootsScope?,
      combinedScope: CombinedSourceAndClassRootsScope?,
    ) {
        val modulesWithProductionRoots = includedTestModules.toModuleSet()
        val modulesWithTestRoots = includedTestModules.toModuleSet()

        val productionRoots = includedTestModules.flatMap { with(fixture) { it.contentRootVirtualFilesByKind(TestContentRootKind.PRODUCTION) } }
        if (combinedProductionScope != null) {
            assertEquals(productionRoots.toList(), combinedProductionScope.getOrderedRoots().toList(), "Invalid combined production scope roots")
            assertEquals(modulesWithProductionRoots, combinedProductionScope.modules, "Invalid combined production scope modules")
            assertFalse(combinedProductionScope.includesLibraryClassRoots, "The production sources scope should not be marked as including library class roots")
            assertFalse(combinedProductionScope.includesLibrarySourceRoots, "The production sources scope should not be marked as including library source roots")
        }

        val testRoots = includedTestModules.flatMap { with(fixture) { it.contentRootVirtualFilesByKind(TestContentRootKind.TESTS) } }
        if (combinedTestScope != null) {
            assertEquals(testRoots.toList(), combinedTestScope.getOrderedRoots().toList(), "Invalid combined tests scope roots")
            assertEquals(modulesWithTestRoots, combinedTestScope.modules, "Invalid combined tests scope modules")
            assertFalse(combinedTestScope.includesLibraryClassRoots, "The test sources scope should not be marked as including library class roots")
            assertFalse(combinedTestScope.includesLibrarySourceRoots, "The test sources scope should not be marked as including library source roots")
        }

        val libraryRoots = includedTestLibraries.flatMap { with(fixture) { it.toLibrary() }.classRoots }
        if (combinedLibraryScope != null) {
            assertEquals(libraryRoots.toList(), combinedLibraryScope.getOrderedRoots().toList(), "Invalid combined library scope roots")
            assertEquals(emptySet<Module>(), combinedLibraryScope.modules, "The library roots scope should not include any modules")
            assertTrue(combinedLibraryScope.includesLibraryClassRoots, "The library roots scope should be marked as including library class roots")
            assertFalse(combinedLibraryScope.includesLibrarySourceRoots, "The library roots scope should be marked as including library source roots")
        }

        val librarySourcesRoots = includedTestLibraries.flatMap { with(fixture) { it.toLibrary() }.sourceRoots }
        if (combinedLibrarySourcesScope != null) {
            assertEquals(librarySourcesRoots.toList(), combinedLibrarySourcesScope.getOrderedRoots().toList(), "Invalid combined library sources roots")
            assertEquals(emptySet<Module>(), combinedLibrarySourcesScope.modules, "The library sources roots scope should not include any modules")
            assertFalse(combinedLibrarySourcesScope.includesLibraryClassRoots, "The library sources roots scope should not be marked as including library class roots")
            assertTrue(combinedLibrarySourcesScope.includesLibrarySourceRoots, "The library sources roots scope should be marked as including library source roots")
        }


        if (combinedScope != null) {
            val includesLibraryRoots = includedTestLibraries.isNotEmpty()
            val allRoots = productionRoots + testRoots + libraryRoots + librarySourcesRoots
            assertEquals(allRoots.toList(), combinedScope.getOrderedRoots().toList(), "Invalid combined scope roots")
            assertEquals(modulesWithProductionRoots + modulesWithTestRoots, combinedScope.modules, "Invalid combined scope modules")
            assertEquals(
                includesLibraryRoots,
                combinedScope.includesLibraryClassRoots,
                "The combined scope should be marked as including library class roots if it combines at least one library",
            )
            assertEquals(
                includedTestLibraries.any { with(fixture) { it.toLibrary() }.sourceRoots.isNotEmpty() },
                combinedScope.includesLibrarySourceRoots,
                "The combined scope should be marked as including library source roots if at least one included library has sources",
            )
        }
    }

    private fun List<TestProjectModule>.toModuleSet(): Set<Module> =
        map { with(fixture) { it.toModule() } }.toSet()

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}
