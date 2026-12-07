// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pushDown

import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.refactoring.chooseMembers
import org.jetbrains.kotlin.idea.refactoring.doMemberPullPushTest
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.idea.refactoring.pushDown.KotlinPushDownHandler
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

abstract class AbstractK2PushDownTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture)

    /**
     * Runs [doKotlinPushDownTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doKotlinPushDownTest(fixture, it) }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}

/**
 * Pushes down the marked members of the class at the caret in the Kotlin file [path], and compares the result with the `.after` files.
 * See [doMemberPullPushTest] for the files of the test. The `.messages` and `.dialog` files have no suffix.
 */
private fun doKotlinPushDownTest(fixture: JavaCodeInsightTestFixture, path: String) {
    doMemberPullPushTest(fixture, path, suffix = null) { file ->
        val helper = object : KotlinPushDownHandler.TestHelper {
            override fun adjustMembers(members: List<KotlinMemberInfo>) = chooseMembers(members)
        }
        runInEdtAndWait {
            KotlinPushDownHandler().invoke(fixture.project, fixture.editor, file) {
                if (it == KotlinPushDownHandler.PUSH_DOWN_TEST_HELPER_KEY) helper else null
            }
        }
    }
}
