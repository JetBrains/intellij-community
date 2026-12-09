// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.refactoring

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.refactoring.rename.RenameProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import kotlin.time.Duration.Companion.minutes

@TestApplication
@TestRoot("refactorings/rename.k2")
@TestMetadata("testData/rename/simpleNameReference")
open class SimpleNameReferenceRenameTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testRenameLabel(testInfo: TestInfo): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest("foo", testInfo)
    }

    @Test
    fun testRenameLabel2(testInfo: TestInfo): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest("anotherFoo", testInfo)
    }

    @Test
    fun testRenameField(testInfo: TestInfo): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest("renamed", testInfo)
    }

    @Test
    fun testRenameFieldIdentifier(testInfo: TestInfo): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest("anotherRenamed", testInfo)
    }

    @Test
    fun testMemberOfLocalObject(testInfo: TestInfo): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest("bar", testInfo)
    }

    @Test
    fun testLocalFunction(testInfo: TestInfo): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest("xyzzy", testInfo)
    }

    @Test
    fun testParameterOfCopyMethod(testInfo: TestInfo): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest("y", testInfo)
    }

    private suspend fun doTest(newName: String, testInfo: TestInfo) {
        val testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
        myFixture.configureByFile("$testName.kt")
        withContext(Dispatchers.EDT) {
            val element = TargetElementUtil
                .findTargetElement(
                    myFixture.editor,
                    TargetElementUtil.ELEMENT_NAME_ACCEPTED or TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED
                )
            assertNotNull(element)
            rename(myFixture.project, element!!, newName)
        }
        myFixture.checkResultByFile("$testName.kt.after")
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }

    /** Renames [element] to [newName], with the search in comments and in text occurrences; a subclass renames with another engine. */
    protected open fun rename(project: Project, element: PsiElement, newName: String) {
        RenameProcessor(project, element, newName, true, true).run()
    }
}
