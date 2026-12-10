// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.modificationEvents

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture.Companion.move
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModificationEventKind
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinSingleFileModuleStateModificationTest {
    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }

    private val fixture by kotlinMultiModuleTestFixture(projectFixture, "")

    private val tester: KotlinModificationEventTester
        get() = KotlinModificationEventTester(
            fixture,
            KotlinModificationEventKind.MODULE_STATE_MODIFICATION,
            defaultAllowedEventKinds = setOf(
                // Module state modification can easily trigger global source out-of-block modification through module roots changes.
                KotlinModificationEventKind.GLOBAL_SOURCE_OUT_OF_BLOCK_MODIFICATION
            ),
        )

    @Test
    fun `test script module state modification after moving the script file to another module`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val scriptA = tester.createScript("a")
            val scriptB = tester.createScript("b")
            val libraryC = tester.createProjectLibrary("c")
            val moduleD = fixture.createModuleInTmpDir("d")
            val moduleE = fixture.createModuleInTmpDir("e")

            val destination = fixture.createTempVirtualDir()
            PsiTestUtil.addContentRoot(moduleE, destination)

            val trackerA = tester.createTracker(scriptA, "moved script A")
            val trackerB = tester.createTracker(scriptB, "script B")
            val trackerC = tester.createTracker(libraryC, "library C")
            val trackerD = tester.createTracker(moduleD, "module D")
            val trackerE = tester.createTracker(moduleE, "destination module E")

            move(scriptA.virtualFile, destination)

            trackerA.assertModifiedOnce()
            trackerB.assertNotModified()
            trackerC.assertNotModified()
            trackerD.assertNotModified()

            // The file move will cause a global PSI tree change event, and thereby a global out-of-block modification event, but the module
            // state of the destination module E is not affected by a file move, so the tracker should not register any module state
            // modification events.
            trackerE.assertNotModified()
        }

    @Test
    fun `test script module state modification after moving the script file outside the content root`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val scriptA = tester.createScript("a")
            val scriptB = tester.createScript("b")
            val libraryC = tester.createProjectLibrary("c")
            val moduleD = fixture.createModuleInTmpDir("d")

            val destination = fixture.createTempVirtualDir()

            val trackerA = tester.createTracker(scriptA, "moved script A")
            val trackerB = tester.createTracker(scriptB, "script B")
            val trackerC = tester.createTracker(libraryC, "library C")
            val trackerD = tester.createTracker(moduleD, "module D")

            move(scriptA.virtualFile, destination)

            trackerA.assertModifiedOnce()
            trackerB.assertNotModified()
            trackerC.assertNotModified()
            trackerD.assertNotModified()
        }

    @Test
    fun `test script module state modification after deleting the script file`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val scriptA = tester.createScript("a")
        val scriptB = tester.createScript("b")
        val libraryC = tester.createProjectLibrary("c")
        val moduleD = fixture.createModuleInTmpDir("d")

        val trackerA = tester.createTracker(scriptA, "deleted script A")
        val trackerB = tester.createTracker(scriptB, "script B")
        val trackerC = tester.createTracker(libraryC, "library C")
        val trackerD = tester.createTracker(moduleD, "module D")

        tester.delete(scriptA.virtualFile)

        trackerA.assertModifiedOnce(shouldBeRemoval = true)
        trackerB.assertNotModified()
        trackerC.assertNotModified()
        trackerD.assertNotModified()
    }

    @Test
    fun `test not-under-content-root module state modification after moving the file to another module`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val fileA = tester.createNotUnderContentRootFile("a")
            val fileB = tester.createNotUnderContentRootFile("b")
            val libraryC = tester.createProjectLibrary("c")
            val moduleD = fixture.createModuleInTmpDir("d")
            val moduleE = fixture.createModuleInTmpDir("e")

            val destination = fixture.createTempVirtualDir()
            PsiTestUtil.addContentRoot(moduleE, destination)

            val trackerA = tester.createTracker(fileA, "moved not-under-content-root file A")
            val trackerB = tester.createTracker(fileB, "not-under-content-root file B")
            val trackerC = tester.createTracker(libraryC, "library C")
            val trackerD = tester.createTracker(moduleD, "module D")
            val trackerE = tester.createTracker(moduleE, "destination module E")

            move(fileA.virtualFile, destination)

            trackerA.assertModifiedOnce()
            trackerB.assertNotModified()
            trackerC.assertNotModified()
            trackerD.assertNotModified()

            // The file move will cause a global PSI tree change event, and thereby a global out-of-block modification event, but the module
            // state of the destination module E is not affected by a file move, so the tracker should not register any module state
            // modification events.
            trackerE.assertNotModified()
        }

    @Test
    fun `test not-under-content-root module state modification after moving the file outside the content root`(): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val fileA = tester.createNotUnderContentRootFile("a")
            val fileB = tester.createNotUnderContentRootFile("b")
            val libraryC = tester.createProjectLibrary("c")
            val moduleD = fixture.createModuleInTmpDir("d")

            val destination = fixture.createTempVirtualDir()

            val trackerA = tester.createTracker(fileA, "moved not-under-content-root file A")
            val trackerB = tester.createTracker(fileB, "not-under-content-root file B")
            val trackerC = tester.createTracker(libraryC, "library C")
            val trackerD = tester.createTracker(moduleD, "module D")

            move(fileA.virtualFile, destination)

            trackerA.assertModifiedOnce()
            trackerB.assertNotModified()
            trackerC.assertNotModified()
            trackerD.assertNotModified()
        }

    @Test
    fun `test not-under-content-root module state modification after deleting the file`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val fileA = tester.createNotUnderContentRootFile("a")
        val fileB = tester.createNotUnderContentRootFile("b")
        val libraryC = tester.createProjectLibrary("c")
        val moduleD = fixture.createModuleInTmpDir("d")

        val trackerA = tester.createTracker(fileA, "deleted not-under-content-root file A")
        val trackerB = tester.createTracker(fileB, "not-under-content-root file B")
        val trackerC = tester.createTracker(libraryC, "library C")
        val trackerD = tester.createTracker(moduleD, "module D")

        tester.delete(fileA.virtualFile)

        trackerA.assertModifiedOnce(shouldBeRemoval = true)
        trackerB.assertNotModified()
        trackerC.assertNotModified()
        trackerD.assertNotModified()
    }
}
