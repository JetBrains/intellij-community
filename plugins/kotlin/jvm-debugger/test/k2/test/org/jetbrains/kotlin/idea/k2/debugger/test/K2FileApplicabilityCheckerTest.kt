// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.debugger.test

import com.intellij.debugger.impl.DebuggerUtilsEx
import com.intellij.debugger.mockJDI.MockVirtualMachine
import com.intellij.openapi.application.readAction
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.debugger.core.FileApplicabilityChecker
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class K2FileApplicabilityCheckerTest {
    companion object {
        private val projectFixture = kotlinProjectFixture(LightProjectDescriptor.EMPTY_PROJECT_DESCRIPTOR)
    }

    private val project get() = projectFixture.get().project

    @Test
    fun testGeneratedLambdaMethodDoesNotMatchTopLevelFunctionWithSamePrefix(): Unit = timeoutRunBlocking(1.minutes) {
        val actualText = """
            package sample

            fun actualOwner() {
                run {
                    val actual = 1 // LOCATION
                }
            }
        """.trimIndent()

        val (actualFile, competingFile) = readAction {
            val psiFactory = KtPsiFactory(project)
            val actualFile = psiFactory.createFile("a.kt", actualText)
            val competingFile = psiFactory.createFile(
                "a.kt",
                """
                        package sample

                        fun generateAdaptedCallableReference() {
                            val competing = 1 // LOCATION
                        }
                    """.trimIndent()
            )
            actualFile to competingFile
        }

        val locationIndex = actualText.lines().indexOfFirst { "LOCATION" in it }
        check(locationIndex >= 0) { "Marker '${"LOCATION"}' not found" }
        val lineNumber = locationIndex + 1

        val location = DebuggerUtilsEx.findOrCreateLocation(
            MockVirtualMachine(),
            "sample.AKt",
            "generateAdaptedCallableReference\$lambda\$0",
            lineNumber
        )

        assertSame(actualFile, FileApplicabilityChecker.chooseMostApplicableFile(listOf(actualFile, competingFile), location))
    }

}
