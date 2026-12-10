// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.projectStructure.scopes

import com.google.gson.JsonObject
import com.intellij.openapi.application.runReadActionBlocking
import org.jetbrains.kotlin.analysis.api.KaImplementationDetail
import org.jetbrains.kotlin.analysis.api.platform.projectStructure.KaResolutionScopeProvider
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.idea.base.projectStructure.toKaLibraryModules
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModuleForProduction
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectLibrary
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectModule
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectStructure
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectStructureParser
import org.jetbrains.kotlin.idea.test.projectStructureTest.projectStructureTestFixture
import kotlin.io.path.Path

/**
 * Tests that resolution scopes provided by [KaResolutionScopeProvider] are correct, especially with respect to scope merging.
 *
 * This is mostly a duplicate of Analysis API `AbstractContentAndResolutionScopesProvidersTest` test from the compiler.
 * However, the compiler test isn't able to cover various IDE-specific merging strategies, e.g., `IdeKotlinCombinableSourceAndClassRootsScopeMergeStrategy`.
 */
abstract class AbstractResolutionScopeStructureTest {
    private val fixture by projectStructureTestFixture(
        projectFixture,
        KotlinRoot.DIR.resolve("base").resolve("fir").resolve("analysis-api-platform").resolve("testData").resolve("resolutionScopes"),
        ResolutionScopeTestProjectStructureParser,
    )

    /**
     * Runs the test of the test data directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ fixture.doTest(it, ::doTestWithProjectStructure) }, javaClass, testDataFilePath)
    }

    private fun doTestWithProjectStructure(testDirectory: String) {
        val project = fixture.project
        fixture.testProjectStructure.libraries.forEach { library ->
            val intellijLibrary = fixture.projectLibrariesByName[library.name] ?: error("Library '${library.name}' not found.")
            val kaModule = runReadActionBlocking { intellijLibrary.toKaLibraryModules(project).singleOrNull() }
                ?: error("Expected a single `KaLibraryModule` for '${library.name}'.")

            checkResolutionScope(kaModule, testDirectory, library.name)
        }

        fixture.testProjectStructure.modules.forEach { module ->
            val intellijModule = fixture.modulesByName[module.name] ?: error("Module '${module.name}' not found.")
            val kaModule = runReadActionBlocking { intellijModule.toKaSourceModuleForProduction() }
                ?: error("Could not get `KaModule` for '${module.name}'.")

            checkResolutionScope(kaModule, testDirectory, module.name)
        }
    }

    @OptIn(KaImplementationDetail::class)
    private fun checkResolutionScope(
        kaModule: KaModule,
        testDirectory: String,
        testModuleName: String,
    ) {
        val scopeOutput = runReadActionBlocking {
            val resolutionScope = KaResolutionScopeProvider.getInstance(fixture.project).getResolutionScope(kaModule)
            resolutionScope.underlyingSearchScope.renderAsTestOutput()
        }

        val expectedFile = Path(testDirectory, testModuleName, "resolutionScope.txt")
        KotlinTestUtils.assertEqualsToFile(expectedFile, scopeOutput)
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}

data class ResolutionScopeTestProjectStructure(
    override val libraries: List<TestProjectLibrary>,
    override val modules: List<TestProjectModule>,
) : TestProjectStructure

private object ResolutionScopeTestProjectStructureParser : TestProjectStructureParser<ResolutionScopeTestProjectStructure> {
    override fun parse(
        libraries: List<TestProjectLibrary>,
        modules: List<TestProjectModule>,
        json: JsonObject,
    ): ResolutionScopeTestProjectStructure = ResolutionScopeTestProjectStructure(libraries, modules)
}
