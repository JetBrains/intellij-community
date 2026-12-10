// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.sessions

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.workspaceModel.ide.legacyBridge.findSnapshotModuleEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.KaImplementationDetail
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModuleStateModificationEvent
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModuleStateModificationKind
import org.jetbrains.kotlin.analysis.low.level.api.fir.LLFirInternals
import org.jetbrains.kotlin.analysis.low.level.api.fir.sessions.cache.LLFirSessionCache
import org.jetbrains.kotlin.analysis.low.level.api.fir.sessions.cache.LLFirSessionInvalidationService
import org.jetbrains.kotlin.idea.base.fir.projectStructure.createKaSourceModuleWithCustomBaseContentScope
import org.jetbrains.kotlin.idea.base.fir.projectStructure.isCustomSourceModule
import org.jetbrains.kotlin.idea.base.fir.projectStructure.registerAsMock
import org.jetbrains.kotlin.idea.base.projectStructure.KaSourceModuleKind
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModules
import org.jetbrains.kotlin.idea.test.addModuleDependency
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * [SessionInvalidationAvoidsAccessingSourceRootsTest] ensures that session invalidation does not request the source roots of *dependent*
 * [KaSourceModule][org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule]s. We want to avoid source root calculation of module
 * dependents for performance reasons in IntelliJ (see KTIJ-34177).
 */
@TestApplication
class SessionInvalidationAvoidsAccessingSourceRootsTest {
    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }

    private val fixture by kotlinMultiModuleTestFixture(projectFixture, "")

    private val project get() = fixture.project

    @OptIn(KaImplementationDetail::class, LLFirInternals::class)
    @Test
    fun `test that session invalidation does not request the source roots of dependent modules`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleA = fixture.createModuleInTmpDir("a")
        val moduleB = fixture.createModuleInTmpDir("b")

        moduleB.addModuleDependency(moduleA)

        // We want to check that `moduleB`'s source roots aren't accessed via any of its `KaSourceModule`s. Since source roots in
        // IJ `KaSourceModule`s are only used to build the base content scope, we register a mock source module that prohibits access to its
        // base content scope.
        val moduleIdB = moduleB.findSnapshotModuleEntity()?.symbolicId ?: error("Cannot find module entity for module B")
        mockDependentSourceModule(moduleIdB, KaSourceModuleKind.PRODUCTION)
        mockDependentSourceModule(moduleIdB, KaSourceModuleKind.TEST)

        readAction {
            moduleB.toKaSourceModules().forEach { kaModule ->
                assertTrue(kaModule.isCustomSourceModule(), "Expected '$kaModule' to be a custom (mocked) source module.")
            }
        }

        // We have to create sessions for `moduleA`. Otherwise, session invalidation will short-circuit and not invalidate any dependents.
        val sessionCache = LLFirSessionCache.getInstance(project)
        readAction {
            moduleA.toKaSourceModules().forEach { sessionCache.getSession(it, preferBinary = false) }
        }

        // We have to invoke session invalidation directly. Otherwise, session invalidation will be executed in a message bus chain, where
        // module caching will be disabled, which will mean that regular source modules are returned instead of the mocked modules.
        val sessionInvalidationService = LLFirSessionInvalidationService.getInstance(project)
        val kaModulesA = readAction { moduleA.toKaSourceModules() }
        withContext(Dispatchers.EDT) {
            kaModulesA.forEach { kaModule ->
                runWriteAction {
                    sessionInvalidationService.invalidate(
                        KotlinModuleStateModificationEvent(kaModule, KotlinModuleStateModificationKind.UPDATE),
                    )
                }
            }
        }

        // The test passes automatically if no failures are encountered during session invalidation.
    }

    private fun mockDependentSourceModule(moduleId: ModuleId, kind: KaSourceModuleKind) {
        val kaModule = createKaSourceModuleWithCustomBaseContentScope(moduleId, kind, project) {
            fail("Session invalidation should not access the base content scope of a dependent `KaSourceModule`.")
        }
        kaModule.registerAsMock(moduleId)
    }
}
