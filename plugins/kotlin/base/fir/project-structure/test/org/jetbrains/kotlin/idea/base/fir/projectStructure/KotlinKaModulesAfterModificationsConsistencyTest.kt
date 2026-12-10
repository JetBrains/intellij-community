// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.projectStructure

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.platform.projectStructure.KotlinProjectStructureProvider
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinKaModulesAfterModificationsConsistencyTest {
    companion object {
        private val projectFixture = kotlinProjectFixture()
    }

    private val fixture by kotlinLightCodeInsightFixture(projectFixture)

    private val project get() = fixture.project

    @Test
    fun testPreserveConsistentEntriesAfterDumbMode(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        withContext(Dispatchers.EDT) {
            fixture.configureByText("A.kt", "import java.io.IOExc<caret>eption \nclass A")
        }

        val libFile = readAction { fixture.findClass("java.io.IOException").containingFile }
        val projectStructureProvider = KotlinProjectStructureProvider.getInstance(project)

        val beforeDumbModeModule = readAction { projectStructureProvider.getModule(libFile, null) }
        assertNotNull(beforeDumbModeModule)

        DumbModeTestUtils.runInDumbModeSynchronously(project) {
            // do nothing, just ensure dumb mode was done
        }

        val afterDumbModeModule = readAction { projectStructureProvider.getModule(libFile, null) }
        assertNotNull(afterDumbModeModule)

        assertTrue(beforeDumbModeModule !== afterDumbModeModule, "Modules should be recreated")
        assertTrue(beforeDumbModeModule == afterDumbModeModule, "Same sdks should be still equal")
    }
}