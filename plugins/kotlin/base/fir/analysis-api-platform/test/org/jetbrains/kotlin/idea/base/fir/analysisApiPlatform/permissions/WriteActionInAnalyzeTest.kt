// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.permissions

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModuleForProduction
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.time.Duration.Companion.minutes

/**
 * This test ensures that the Analysis API behaves correctly when write actions are started inside [analyze] call.
 *
 * We test this on the IntelliJ side since the write/read action mechanisms in Analysis API tests are lacking proper implementation. We need
 * to test write action permissions against the real framework.
 */
@OptIn(KaAllowAnalysisOnEdt::class)
@TestApplication
class WriteActionInAnalyzeTest {
    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }

    private val fixture by kotlinMultiModuleTestFixture(projectFixture, "")

    // NOTE: Suspend calls are currently not supported in the Analysis API, so we're not testing the suspend endpoints for write actions.

    @Test
    fun `test that write action inside 'analyze' is not allowed`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val module = setupModule()

        assertWriteActionDenied {
            analyze(module) {
                runWriteAction { }
            }
        }
    }

    @OptIn(KaAllowAnalysisFromWriteAction::class)
    @Test
    fun `test that write action inside 'analyze' is not allowed despite 'allowAnalysisFromWriteAction'`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val module = setupModule()

        assertWriteActionDenied {
            allowAnalysisFromWriteAction {
                analyze(module) {
                    runWriteAction { }
                }
            }
        }
    }

    @OptIn(KaAllowAnalysisFromWriteAction::class)
    @Test
    fun `test that write action inside 'analyze' is allowed with outer write action`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val module = setupModule()

        assertWriteActionAllowed {
            runWriteAction {
                allowAnalysisFromWriteAction {
                    analyze(module) {
                        runWriteAction { }
                    }
                }
            }
        }
    }

    @Test
    fun `test that write action inside nested 'analyze' is not allowed`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val module1 = setupModule("module1")
        val module2 = setupModule("module2")

        assertWriteActionDenied {
            analyze(module1) {
                analyze(module2) {
                    runWriteAction { }
                }
            }
        }
    }

    @OptIn(KaAllowAnalysisFromWriteAction::class)
    @Test
    fun `test that write action inside nested 'analyze' is not allowed despite 'allowAnalysisFromWriteAction'`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val module1 = setupModule("module1")
        val module2 = setupModule("module2")

        assertWriteActionDenied {
            allowAnalysisFromWriteAction {
                analyze(module1) {
                    analyze(module2) {
                        runWriteAction { }
                    }
                }
            }
        }
    }

    @OptIn(KaAllowAnalysisFromWriteAction::class)
    @Test
    fun `test that write action inside nested 'analyze' is allowed with outer write action`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val module1 = setupModule("module1")
        val module2 = setupModule("module2")

        assertWriteActionAllowed {
            runWriteAction {
                allowAnalysisFromWriteAction {
                    analyze(module1) {
                        analyze(module2) {
                            runWriteAction { }
                        }
                    }
                }
            }
        }
    }

    private suspend inline fun assertWriteActionDenied(crossinline action: () -> Unit) {
        withContext(Dispatchers.EDT) {
            allowAnalysisOnEdt {
                val exception = assertThrows<IllegalStateException> {
                    action()
                }
                assertEquals(
                    "A write action should never be executed inside an analysis context (i.e. an `analyze` call).",
                    exception.message,
                    "Unexpected exception '${exception::class.simpleName}'.",
                )
            }
        }
    }

    private suspend inline fun assertWriteActionAllowed(crossinline action: () -> Unit) {
        withContext(Dispatchers.EDT) {
            allowAnalysisOnEdt {
                action()
            }
        }
    }

    private suspend fun setupModule(name: String = "module"): KaModule {
        val module = fixture.createModuleInTmpDir(name)
        return readAction { module.toKaSourceModuleForProduction()!! }
    }
}
