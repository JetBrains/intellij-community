// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.dependents

import com.google.gson.JsonObject
import com.intellij.openapi.application.runReadActionBlocking
import org.jetbrains.kotlin.analysis.api.platform.projectStructure.KotlinModuleDependentsProvider
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.idea.base.projectStructure.toKaLibraryModules
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModuleForProduction
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.base.util.getAsJsonObjectList
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectEntityReference
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectEntityReferenceParser
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectLibrary
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectLibraryReference
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectModule
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectModuleReference
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectStructure
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectStructureParser
import org.jetbrains.kotlin.idea.test.projectStructureTest.projectStructureTestFixture
import org.junit.jupiter.api.Assertions.assertTrue
import kotlin.io.path.Path

abstract class AbstractModuleDependentsTest {
    private val fixture by projectStructureTestFixture(
        projectFixture,
        KotlinRoot.DIR.resolve("base").resolve("fir").resolve("analysis-api-platform").resolve("testData").resolve("moduleDependents"),
        ModuleDependentsTestProjectStructureParser,
    )

    private val project get() = fixture.project

    private val moduleDependentsProvider get() = KotlinModuleDependentsProvider.getInstance(project)

    /**
     * Runs the test of the test data directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ fixture.doTest(it, ::doTestWithProjectStructure) }, javaClass, testDataFilePath)
    }

    private fun doTestWithProjectStructure(testDirectory: String) {
        val targets = fixture.testProjectStructure.targets
        assertTrue(targets.isNotEmpty(), "Expected at least one target")
        targets.forEach { checkTarget(it, testDirectory) }
    }

    private fun checkTarget(target: TestProjectEntityReference, testDirectory: String) {
        val (directDependents, transitiveDependents) = runReadActionBlocking {
            val targetModule = when (target) {
                is TestProjectLibraryReference ->
                    fixture.projectLibrariesByName.getValue(target.name).toKaLibraryModules(project).first()

                is TestProjectModuleReference ->
                    fixture.modulesByName.getValue(target.name).toKaSourceModuleForProduction()!!
            }
            moduleDependentsProvider.getDirectDependents(targetModule) to moduleDependentsProvider.getTransitiveDependents(targetModule)
        }

        checkDependentsAgainstFile(directDependents, testDirectory, target.name, "direct.txt")
        checkDependentsAgainstFile(transitiveDependents, testDirectory, target.name, "transitive.txt")
    }

    private fun checkDependentsAgainstFile(
        dependents: Collection<KaModule>,
        testDirectory: String,
        targetName: String,
        fileSuffix: String
    ) {
        val expectedFile = Path(testDirectory, targetName, fileSuffix)
        val renderedDependents = if (dependents.isNotEmpty()) {
            runReadActionBlocking { dependents.map { renderModuleName(it) } }.sorted().joinToString("\n")
        } else {
            "<EMPTY>"
        }
        KotlinTestUtils.assertEqualsToFile(expectedFile, renderedDependents)
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}

/**
 * The module dependents test supports multiple module/library targets, which allows checking module dependents of all `KaModule`s defined
 * in the project structure, without duplicating the same project structure in multiple tests.
 */
data class ModuleDependentsTestProjectStructure(
    override val libraries: List<TestProjectLibrary>,
    override val modules: List<TestProjectModule>,
    val targets: List<TestProjectEntityReference>,
) : TestProjectStructure

private object ModuleDependentsTestProjectStructureParser : TestProjectStructureParser<ModuleDependentsTestProjectStructure> {
    private const val TARGETS_FIELD = "targets"

    override fun parse(
        libraries: List<TestProjectLibrary>,
        modules: List<TestProjectModule>,
        json: JsonObject,
    ): ModuleDependentsTestProjectStructure = ModuleDependentsTestProjectStructure(
        libraries,
        modules,
        json.getAsJsonObjectList(TARGETS_FIELD)!!.map(TestProjectEntityReferenceParser::parse),
    )
}
