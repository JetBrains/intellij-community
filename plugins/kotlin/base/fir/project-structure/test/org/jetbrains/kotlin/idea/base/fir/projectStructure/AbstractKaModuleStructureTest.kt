// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.projectStructure

import com.google.gson.JsonObject
import com.intellij.openapi.application.runReadActionBlocking
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule
import org.jetbrains.kotlin.idea.base.projectStructure.openapiModule
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectLibrary
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectModule
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectStructure
import org.jetbrains.kotlin.idea.test.projectStructureTest.TestProjectStructureParser
import org.jetbrains.kotlin.idea.test.projectStructureTest.projectStructureTestFixture
import java.nio.file.Paths
import kotlin.io.path.div

abstract class AbstractKaModuleStructureTest {
    private val fixture by projectStructureTestFixture(
        projectFixture,
        (KotlinRoot.DIR.toPath() / "base" / "fir" / "project-structure" / "testData" / "kaModuleStructure").toFile(),
        ProjectStructureTestStructure.Parser,
    )

    /**
     * Runs the test of the test data directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ fixture.doTest(it, ::doTestWithProjectStructure) }, javaClass, testDataFilePath)
    }

    private fun doTestWithProjectStructure(testDirectory: String) {
        val (txt, mermaid) = runReadActionBlocking {
            val allModules = fixture.project.getAllKaModules().filterNot { module ->
                // Ignore the main module of the multi-module fixture.
                module is KaSourceModule && module.openapiModule == fixture.module
            }
            KaModuleStructureTxtRenderer.render(allModules) to KaModuleStructureMermaidRenderer.render(allModules)
        }

        KotlinTestUtils.assertEqualsToFile(Paths.get(testDirectory, "kaModules.txt"), txt)
        KotlinTestUtils.assertEqualsToFile(Paths.get(testDirectory, "kaModules.mmd"), mermaid)
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}

class ProjectStructureTestStructure(
    override val libraries: List<TestProjectLibrary>,
    override val modules: List<TestProjectModule>
) : TestProjectStructure {
    object Parser : TestProjectStructureParser<ProjectStructureTestStructure> {
        override fun parse(
            libraries: List<TestProjectLibrary>,
            modules: List<TestProjectModule>,
            json: JsonObject,
        ): ProjectStructureTestStructure {
            return ProjectStructureTestStructure(libraries, modules)
        }
    }
}
