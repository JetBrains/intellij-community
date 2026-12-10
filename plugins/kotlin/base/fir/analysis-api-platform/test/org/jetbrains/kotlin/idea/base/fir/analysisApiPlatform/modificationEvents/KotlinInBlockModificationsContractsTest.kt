// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.modificationEvents

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runUndoTransparentWriteAction
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.diagnostics.diagnostics
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@OptIn(KaAllowAnalysisOnEdt::class, KaAllowAnalysisFromWriteAction::class)
@TestApplication
class KotlinInBlockModificationsContractsTest {
    companion object {
        private val projectFixture = kotlinProjectFixture()
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun `test isolated`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
            insideWriteActionBefore = { file ->
                val diagnosticsCount = file.diagnostics().count()

                // unresolved reference diagnostic
                assertEquals(1, diagnosticsCount)
            },
            insideWriteActionAfter = { file ->
                val diagnosticsCount = file.diagnostics().count()

                // without unresolved reference diagnostic
                assertEquals(0, diagnosticsCount)
            },
            isolatedAnalyzeInsideWrite = true,
        )
    }

    @Test
    fun `test non-isolated`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
            insideWriteActionBefore = { file ->
                val diagnosticsCount = file.diagnostics().count()

                // unresolved reference diagnostic
                assertEquals(1, diagnosticsCount)
            },
            insideWriteActionAfter = { file ->
                val diagnosticsCount = file.diagnostics().count()

                // still unresolved reference diagnostic due to unpublished modification
                assertEquals(1, diagnosticsCount)
            },
            isolatedAnalyzeInsideWrite = false,
        )
    }

    private suspend fun doTest(
        insideWriteActionBefore: context(KaSession) (KtFile) -> Unit = {},
        insideWriteActionAfter: context(KaSession) (KtFile) -> Unit = {},
        isolatedAnalyzeInsideWrite: Boolean,
    ) {
        val ktFile = myFixture.configureByText(
            "file.kt",
            """
                fun foo() {
                    abc
                }
            """.trimIndent()
        ) as KtFile

        fun modify() {
            val statement = (ktFile.declarations.first() as KtNamedFunction).bodyBlockExpression?.statements?.singleOrNull()
            if (statement == null) error("Statement is not found")
            statement.delete()
        }

        readAction {
            analyze(ktFile) {
                val diagnosticsCount = ktFile.diagnostics().count()

                // unresolved reference diagnostic
                assertEquals(1, diagnosticsCount)
            }
        }

        withContext(Dispatchers.EDT) {
            allowAnalysisFromWriteAction {
                allowAnalysisOnEdt {
                    runUndoTransparentWriteAction {
                        if (isolatedAnalyzeInsideWrite) {
                            analyze(ktFile) {
                                insideWriteActionBefore(ktFile)
                            }

                            modify()
                            analyze(ktFile) {
                                insideWriteActionAfter(ktFile)
                            }
                        } else {
                            analyze(ktFile) {
                                insideWriteActionBefore(ktFile)
                                modify()
                                insideWriteActionAfter(ktFile)
                            }
                        }
                    }
                }
            }
        }

        readAction {
            analyze(ktFile) {
                val diagnosticsCount = ktFile.diagnostics().count()

                // without unresolved reference diagnostic
                assertEquals(0, diagnosticsCount)
            }
        }
    }
}
