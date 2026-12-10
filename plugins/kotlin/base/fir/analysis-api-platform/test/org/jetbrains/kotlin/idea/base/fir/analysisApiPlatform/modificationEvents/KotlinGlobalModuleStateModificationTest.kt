// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.modificationEvents

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.Library
import com.intellij.pom.java.LanguageLevel
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModificationEventKind
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.FirIdeModuleStateModificationService
import org.jetbrains.kotlin.idea.facet.getOrCreateFacet
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.addDependency
import org.jetbrains.kotlin.idea.test.addEmptyClassesRoot
import org.jetbrains.kotlin.idea.test.addModuleDependency
import org.jetbrains.kotlin.idea.test.addModuleLibrary
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * Tests that [FirIdeModuleStateModificationService] publishes global modification events for project structure changes.
 *
 * The global modification event tracker will ensure that no [KotlinModificationEventKind.MODULE_STATE_MODIFICATION] is published, since
 * it's not an allowed event.
 */
@TestApplication
class KotlinGlobalModuleStateModificationTest {
    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }

    private val fixture by kotlinMultiModuleTestFixture(projectFixture, "")

    private val tester: KotlinModificationEventTester
        get() = KotlinModificationEventTester(fixture)

    private val project get() = fixture.project

    @Test
    fun `test source module state modification after adding module dependency`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleA = fixture.createModuleInTmpDir("a")
        val moduleB = fixture.createModuleInTmpDir("b")
        fixture.createModuleInTmpDir("c")

        val globalTracker = createGlobalSourceModuleStateTracker()

        moduleA.addModuleDependency(moduleB)

        globalTracker.assertModifiedOnce()
    }

    @Test
    fun `test source module state modification after adding module dependency with existing dependent`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a")
            val moduleB = fixture.createModuleInTmpDir("b")
            val moduleC = fixture.createModuleInTmpDir("c")

            moduleC.addModuleDependency(moduleA)

            val globalTracker = createGlobalSourceModuleStateTracker()

            moduleA.addModuleDependency(moduleB)

            globalTracker.assertModifiedOnce()
        }

    @Test
    fun `test source module state modification after removing module dependency`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleA = fixture.createModuleInTmpDir("a")
        val moduleB = fixture.createModuleInTmpDir("b")
        fixture.createModuleInTmpDir("c")

        moduleA.addModuleDependency(moduleB)

        val globalTracker = createGlobalSourceModuleStateTracker()

        moduleA.removeDependency(moduleB)

        globalTracker.assertModifiedOnce()
    }

    @Test
    fun `test source module state modification after adding module roots`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleA = fixture.createModuleInTmpDir("a")
        fixture.createModuleInTmpDir("b")
        fixture.createModuleInTmpDir("c")

        val globalTracker = createGlobalSourceModuleStateTracker(
            additionalAllowedEventKinds = setOf(KotlinModificationEventKind.GLOBAL_MODULE_STATE_MODIFICATION),
        )

        PsiTestUtil.addSourceContentToRoots(moduleA, fixture.createTempVirtualDir())

        globalTracker.assertModifiedOnce()
    }

    @Test
    fun `test source module state modification after removing module roots`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleA = fixture.createModuleInTmpDir("a")
        fixture.createModuleInTmpDir("b")
        fixture.createModuleInTmpDir("c")

        val root = PsiTestUtil.addSourceContentToRoots(moduleA, fixture.createTempVirtualDir())

        val globalTracker = createGlobalSourceModuleStateTracker()

        PsiTestUtil.removeContentEntry(moduleA, root.file!!)

        globalTracker.assertModifiedOnce()
    }

    @Test
    fun `test source module state modification after adding library dependency`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleA = fixture.createModuleInTmpDir("a")
        fixture.createModuleInTmpDir("b")
        fixture.createModuleInTmpDir("c")

        val globalTracker = createGlobalSourceModuleStateTracker(
            // `addLibrary` may trigger indexing, which can in turn trigger `FirIdeDumbModeInvalidationListener` to publish a
            // `GLOBAL_MODULE_STATE_MODIFICATION`.
            additionalAllowedEventKinds = setOf(KotlinModificationEventKind.GLOBAL_MODULE_STATE_MODIFICATION),
        )

        withContext(Dispatchers.EDT) {
            moduleA.addModuleLibrary(TestKotlinArtifacts.kotlinTestJunit.toFile())
        }

        globalTracker.assertModifiedOnce()
    }

    @Test
    fun `test source module state modification after removing library dependency`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleA = fixture.createModuleInTmpDir("a")
        fixture.createModuleInTmpDir("b")
        fixture.createModuleInTmpDir("c")

        withContext(Dispatchers.EDT) {
            moduleA.addModuleLibrary(TestKotlinArtifacts.kotlinTestJunit.toFile(), name = "junit")
        }

        val globalTracker = createGlobalModuleStateTracker()

        withContext(Dispatchers.EDT) {
            ConfigLibraryUtil.removeLibrary(moduleA, "junit")
        }

        globalTracker.assertModifiedOnce()
    }

    @Test
    fun `test source module state modification after removal`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleA = fixture.createModuleInTmpDir("a")
        fixture.createModuleInTmpDir("b")
        fixture.createModuleInTmpDir("c")

        val globalTracker = createGlobalSourceModuleStateTracker()

        withContext(Dispatchers.EDT) {
            ModuleManager.getInstance(project).disposeModule(moduleA)
        }

        globalTracker.assertModifiedOnce()
    }

    @Test
    fun `test library module state modification after root replacement`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val libraryA = tester.createProjectLibrary("a")
        val libraryB = tester.createProjectLibrary("b")
        val moduleC = fixture.createModuleInTmpDir("c")
        fixture.createModuleInTmpDir("d")

        moduleC.addDependency(libraryA)
        moduleC.addDependency(libraryB)

        val globalTracker = createGlobalModuleStateTracker()

        libraryA.swapRoot()

        globalTracker.assertModifiedOnce()
    }

    private suspend fun Library.swapRoot() {
        withContext(Dispatchers.EDT) {
            runWriteAction {
                val existingRootUrl = rootProvider.getUrls(OrderRootType.CLASSES)[0]!!
                modifiableModel.apply {
                    removeRoot(existingRootUrl, OrderRootType.CLASSES)
                    addEmptyClassesRoot()
                    commit()
                }
            }
        }
    }

    @Test
    fun `test library module state modification after removal`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val libraryA = tester.createProjectLibrary("a")
        val libraryB = tester.createProjectLibrary("b")
        val moduleC = fixture.createModuleInTmpDir("c")
        fixture.createModuleInTmpDir("d")

        moduleC.addDependency(libraryA)
        moduleC.addDependency(libraryB)

        val globalTracker = createGlobalModuleStateTracker()

        withContext(Dispatchers.EDT) {
            ConfigLibraryUtil.removeProjectLibrary(project, libraryA)
        }

        globalTracker.assertModifiedOnce()
    }

    @Test
    fun `test module facet`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleA = fixture.createModuleInTmpDir("a")
        fixture.createModuleInTmpDir("b")

        val globalTracker = createGlobalSourceModuleStateTracker()

        withContext(Dispatchers.EDT) {
            val modelsProvider = ProjectDataManager.getInstance().createModifiableModelsProvider(project)
            moduleA.getOrCreateFacet(modelsProvider, useProjectSettings = false)
            runWriteAction { modelsProvider.commit() }
        }

        globalTracker.assertModifiedOnce()
    }

    @Test
    fun `test module jvm settings`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleA = fixture.createModuleInTmpDir("a")
        fixture.createModuleInTmpDir("b")

        val globalTracker = createGlobalSourceModuleStateTracker()

        IdeaTestUtil.setModuleLanguageLevel(moduleA, LanguageLevel.JDK_1_8)

        globalTracker.assertModifiedOnce()
    }

    private fun Module.removeDependency(other: Module) {
        ModuleRootModificationUtil.updateModel(this) { model ->
            val entry = model.orderEntries
                .filterIsInstance<ModuleOrderEntry>().single { it.moduleName == other.name }
            model.removeOrderEntry(entry)
        }
    }

    private fun createGlobalSourceModuleStateTracker(
        additionalAllowedEventKinds: Set<KotlinModificationEventKind> = emptySet(),
    ): ModificationEventTracker =
        tester.createGlobalTracker(
            "global source module state tracker",
            expectedEventKind = KotlinModificationEventKind.GLOBAL_SOURCE_MODULE_STATE_MODIFICATION,
            additionalAllowedEventKinds = additionalAllowedEventKinds,
        )

    private fun createGlobalModuleStateTracker(): ModificationEventTracker =
        tester.createGlobalTracker(
            "global module state tracker",
            expectedEventKind = KotlinModificationEventKind.GLOBAL_MODULE_STATE_MODIFICATION,
        )
}
