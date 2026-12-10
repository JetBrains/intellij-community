// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.trackers

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ModificationTracker
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.platform.modification.createProjectWideSourceModificationTracker
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture.FileWithText
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class ProjectWideSourceModificationTrackerTest {
    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }

    private val fixture by kotlinMultiModuleTestFixture(projectFixture, "")

    @Test
    fun `test that the project-wide source modification tracker remains unchanged after changing a non-physical file`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val moduleA = fixture.createModuleInTmpDir("a") {
                listOf(FileWithText("main.kt", "fun main() {}"))
            }

            val projectModificationCountChecker = createModificationCountChecker(fixture.project)

            withContext(Dispatchers.EDT) {
                runWriteAction {
                    val nonPhysicalPsi = KtPsiFactory(moduleA.project).createFile("nonPhysical", "val a = c")
                    nonPhysicalPsi.add(KtPsiFactory(moduleA.project).createFunction("fun x(){}"))
                }
            }

            assertFalse(
                projectModificationCountChecker.hasChanged(),
                "The source modification count for the project should not change after a non-physical file change, modification count is ${projectModificationCountChecker.modificationCount}",
            )
        }
    
    /**
     * An exit from the dumb mode of the setup publishes a global modification event in a write action, and the event changes the tracker.
     * The test runs off the EDT, so the checker waits for the smart mode, and the read action waits for the end of that write action.
     */
    private fun createModificationCountChecker(project: Project): ProjectSourceModificationCountChecker {
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        runReadAction { }
        return ProjectSourceModificationCountChecker(project.createProjectWideSourceModificationTracker())
    }

    class ProjectSourceModificationCountChecker(private val modificationTracker: ModificationTracker) {
        private val initialModificationCount = modificationTracker.modificationCount

        val modificationCount: Long get() = modificationTracker.modificationCount

        fun hasChanged(): Boolean = modificationTracker.modificationCount != initialModificationCount
    }
}
