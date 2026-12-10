// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.sessions

import com.intellij.openapi.application.runReadActionBlocking
import org.jetbrains.kotlin.analysis.api.KaImplementationDetail
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule
import org.jetbrains.kotlin.analysis.low.level.api.fir.sessions.LLFirModuleSession
import org.jetbrains.kotlin.analysis.low.level.api.fir.sessions.LLFirSession
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.projectStructureTest.projectStructureTestFixture
import org.jetbrains.kotlin.idea.util.publishModuleOutOfBlockModificationEvent
import org.junit.jupiter.api.Assertions.assertEquals

/**
 * Checks that the correct sessions are invalidated after publishing modification events for select modules, determined by the test project
 * structure.
 */
@OptIn(KaImplementationDetail::class)
abstract class AbstractLocalSessionInvalidationTest {
    private val fixture by projectStructureTestFixture(
        projectFixture,
        sessionInvalidationTestDataDirectory,
        SessionInvalidationTestProjectStructureParser,
    )

    /**
     * Runs the test of the test data directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            fixture.doTest(path) {
                val modulesToMakeOOBM = fixture.testProjectStructure.modulesToMakeOOBM.map(fixture.modulesByName::getValue)
                fixture.checkSessionInvalidation(
                    publishModificationEvents = {
                        modulesToMakeOOBM.forEach { module ->
                            module.publishModuleOutOfBlockModificationEvent()
                        }
                    },
                    checkSessions = ::checkSessions,
                )
            }
        }, javaClass, testDataFilePath)
    }

    private fun checkSessions(
        sessionsBeforeModification: List<LLFirSession>,
        sessionsAfterModification: List<LLFirSession>,
    ) {
        checkInvalidatedModules(sessionsBeforeModification, sessionsAfterModification)
        checkSessionsMarkedInvalid(sessionsBeforeModification, sessionsAfterModification)
    }

    private fun checkInvalidatedModules(
        sessionsBeforeModification: List<LLFirSession>,
        sessionsAfterModification: List<LLFirSession>,
    ) {
        val changedSessions = buildSet {
            addAll(sessionsBeforeModification)
            addAll(sessionsAfterModification)
            removeAll(sessionsBeforeModification.intersect(sessionsAfterModification.toSet()))
        }

        val changedSessionsModuleNames = runReadActionBlocking {
            changedSessions.map { session ->
                val moduleSession = session as LLFirModuleSession
                val module = moduleSession.ktModule as KaSourceModule
                module.name
            }
        }
            .distinct()
            .sorted()

        assertEquals(fixture.testProjectStructure.expectedInvalidatedModules, changedSessionsModuleNames)
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}
