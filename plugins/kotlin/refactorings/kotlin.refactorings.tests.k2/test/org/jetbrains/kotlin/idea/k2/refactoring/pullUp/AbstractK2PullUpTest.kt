// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pullUp

import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiNamedElement
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.refactoring.chooseMembers
import org.jetbrains.kotlin.idea.refactoring.doMemberPullPushTest
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.idea.refactoring.memberInfo.qualifiedClassNameForRendering
import org.jetbrains.kotlin.idea.refactoring.pullUp.KotlinPullUpHandler
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import kotlin.io.path.Path

abstract class AbstractK2PullUpTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture)

    /**
     * Runs [doKotlinPullUpTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doKotlinPullUpTest(fixture, it, ::invokePullUp) }, javaClass, testDataFilePath)
    }

    /** Runs the pull up on the file of the test, on the EDT. A twin test overrides it to run another implementation. */
    protected open fun invokePullUp(file: PsiFile, dataContext: DataContext, helper: KotlinPullUpHandler.TestHelper) {
        KotlinPullUpHandler().invoke(fixture.project, fixture.editor, file, dataContext)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}

/**
 * Pulls up the marked members of the class at the caret in the Kotlin file [path], and compares the result with the `.after` files.
 * The `// TARGET_CLASS:` directive names the target class. Without it, the first super class is the target.
 * [invokePullUp] runs the pull up. See [doMemberPullPushTest] for the files of the test. A `.messages.k2` or a `.dialog.k2` file
 * replaces the file without the suffix.
 */
private fun doKotlinPullUpTest(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    invokePullUp: (PsiFile, DataContext, KotlinPullUpHandler.TestHelper) -> Unit,
) {
    IgnoreTests.runTestIfNotDisabledByFileDirective(Path(path), IgnoreTests.DIRECTIVES.IGNORE_K2) {
        doMemberPullPushTest(fixture, path, suffix = "k2") { file ->
            val targetClassName = InTextDirectivesUtils.findStringWithPrefixes(runReadAction { file.text }, "// TARGET_CLASS: ")
            val helper = object : KotlinPullUpHandler.TestHelper {
                override fun adjustMembers(members: List<KotlinMemberInfo>) = chooseMembers(members)

                override fun chooseSuperClass(superClasses: List<PsiNamedElement>): PsiNamedElement {
                    if (targetClassName != null) {
                        return superClasses.single { it.qualifiedClassNameForRendering() == targetClassName }
                    }
                    return superClasses.first()
                }
            }
            val dataContext = SimpleDataContext.getSimpleContext(KotlinPullUpHandler.PULL_UP_TEST_HELPER_KEY, helper)
            runInEdtAndWait {
                invokePullUp(file, dataContext, helper)
            }
        }
    }
}
