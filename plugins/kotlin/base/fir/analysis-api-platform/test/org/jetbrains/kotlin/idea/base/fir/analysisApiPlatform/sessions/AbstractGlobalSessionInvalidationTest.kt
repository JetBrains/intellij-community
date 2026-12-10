// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.sessions

import org.jetbrains.kotlin.analysis.api.KaImplementationDetail
import org.jetbrains.kotlin.analysis.api.platform.modification.publishGlobalModuleStateModificationEvent
import org.jetbrains.kotlin.analysis.low.level.api.fir.sessions.LLFirSession
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.projectStructureTest.projectStructureTestFixture
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Checks that *all* sessions for all modules in the test project structure are invalidated after publishing a global module state
 * modification event.
 */
@OptIn(KaImplementationDetail::class)
abstract class AbstractGlobalSessionInvalidationTest {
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
                fixture.checkSessionInvalidation(
                    publishModificationEvents = { fixture.project.publishGlobalModuleStateModificationEvent() },
                    checkSessions = ::checkSessions,
                )
            }
        }, javaClass, testDataFilePath)
    }

    private fun checkSessions(
        sessionsBeforeModification: List<LLFirSession>,
        sessionsAfterModification: List<LLFirSession>,
    ) {
        val sessionsAfterModificationSet = sessionsAfterModification.toSet()
        val keptSessions = sessionsBeforeModification.filter { it in sessionsAfterModificationSet }
        assertTrue(keptSessions.isEmpty(), "Expected no session of $sessionsBeforeModification in $sessionsAfterModification")
        checkSessionsMarkedInvalid(sessionsBeforeModification, sessionsAfterModification)
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}
