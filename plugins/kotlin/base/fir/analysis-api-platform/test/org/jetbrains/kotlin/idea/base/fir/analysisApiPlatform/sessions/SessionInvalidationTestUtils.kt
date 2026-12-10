// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(KaImplementationDetail::class, LLFirInternals::class)

package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.sessions

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.KaImplementationDetail
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.analysis.low.level.api.fir.LLFirInternals
import org.jetbrains.kotlin.analysis.low.level.api.fir.LLResolutionFacadeService
import org.jetbrains.kotlin.analysis.low.level.api.fir.sessions.LLFirSession
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModuleForProduction
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModules
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.test.projectStructureTest.ProjectStructureTestFixture
import org.junit.jupiter.api.Assertions.assertFalse
import java.io.File

internal val sessionInvalidationTestDataDirectory: File =
    KotlinRoot.DIR.resolve("base").resolve("fir").resolve("analysis-api-platform").resolve("testData").resolve("sessionInvalidation")

/**
 * Gets the sessions of all modules for the root module, runs [publishModificationEvents] in a write action on the EDT, gets the sessions
 * again, and runs [checkSessions] on both lists.
 */
internal fun ProjectStructureTestFixture<SessionInvalidationTestProjectStructure>.checkSessionInvalidation(
    publishModificationEvents: () -> Unit,
    checkSessions: (sessionsBeforeModification: List<LLFirSession>, sessionsAfterModification: List<LLFirSession>) -> Unit,
) {
    val rootIdeaModule = modulesByName.getValue(testProjectStructure.rootModule)
    val rootModule = runReadActionBlocking { rootIdeaModule.toKaSourceModuleForProduction()!! }

    val sessionsBeforeModification = getAllModuleSessions(rootModule)

    timeoutRunBlocking {
        withContext(Dispatchers.EDT) {
            runWriteAction {
                publishModificationEvents()
            }
        }
    }

    val sessionsAfterModification = getAllModuleSessions(rootModule)

    checkSessions(sessionsBeforeModification, sessionsAfterModification)
}

internal fun checkSessionsMarkedInvalid(
    sessionsBeforeModification: List<LLFirSession>,
    sessionsAfterModification: List<LLFirSession>,
) {
    val invalidSessions = buildSet {
        addAll(sessionsBeforeModification)
        removeAll(sessionsAfterModification)
    }

    invalidSessions.forEach { session ->
        assertFalse(session.isValid, "The invalidated session `${session}` should have been marked invalid.")
    }
}

private fun getAllModuleSessions(mainModule: KaModule): List<LLFirSession> = runReadActionBlocking {
    val projectModules = ModuleManager.getInstance(mainModule.project).modules.flatMap { it.toKaSourceModules() }

    val resolutionFacade = LLResolutionFacadeService.getInstance(mainModule.project).getResolutionFacade(mainModule)
    projectModules.map(resolutionFacade::getSessionFor)
}
