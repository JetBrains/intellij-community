// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.dependents

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.platform.projectStructure.KotlinModuleDependentsProvider
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.idea.base.projectStructure.toKaLibraryModules
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModuleForProduction
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.addDependency
import org.jetbrains.kotlin.idea.test.addModuleDependency
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * This test ensures that cached transitive dependents of the IDE's [KotlinModuleDependentsProvider] are properly invalidated.
 */
@TestApplication
class TransitiveModuleDependentsCacheInvalidationTest {
    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }

    private val fixture by kotlinMultiModuleTestFixture(projectFixture, "")

    private val project get() = fixture.project

    private val moduleDependentsProvider get() = KotlinModuleDependentsProvider.getInstance(project)

    @Test
    fun `test that cached transitive dependents of a module are invalidated after adding a new dependent`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a")
            val moduleB = fixture.createModuleInTmpDir("b")
            val moduleC = fixture.createModuleInTmpDir("c")
            val moduleD = fixture.createModuleInTmpDir("d")

            moduleB.addModuleDependency(moduleA)
            moduleC.addModuleDependency(moduleB)

            val ktModuleA = readAction { moduleA.toKaSourceModuleForProduction()!! }

            assertEquals(
                setOf("a (test)", "b (production)", "b (test)", "c (production)", "c (test)"),
                ktModuleA.getTransitiveDependentNames(),
            )

            moduleD.addModuleDependency(moduleA)

            assertEquals(
                setOf("a (test)", "b (production)", "b (test)", "c (production)", "c (test)", "d (production)", "d (test)"),
                ktModuleA.getTransitiveDependentNames(),
            )
        }

    @Test
    fun `test that cached transitive dependents of a library are invalidated after adding a new dependent`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val libraryA = withContext(Dispatchers.EDT) { ConfigLibraryUtil.addProjectLibraryWithClassesRoot(project, "a") }
            val moduleB = fixture.createModuleInTmpDir("b")
            val moduleC = fixture.createModuleInTmpDir("c")
            val moduleD = fixture.createModuleInTmpDir("d")

            moduleB.addDependency(libraryA)
            moduleC.addModuleDependency(moduleB)

            val ktModuleA = readAction { libraryA.toKaLibraryModules(project).first() }

            assertEquals(
                setOf("b (production)", "b (test)", "c (production)", "c (test)"),
                ktModuleA.getTransitiveDependentNames(),
            )

            moduleD.addDependency(libraryA)

            assertEquals(
                setOf("b (production)", "b (test)", "c (production)", "c (test)", "d (production)", "d (test)"),
                ktModuleA.getTransitiveDependentNames(),
            )
        }

    private suspend fun KaModule.getTransitiveDependentNames(): Set<String> = readAction {
        moduleDependentsProvider.getTransitiveDependents(this).mapTo(mutableSetOf()) { renderModuleName(it) }
    }
}
