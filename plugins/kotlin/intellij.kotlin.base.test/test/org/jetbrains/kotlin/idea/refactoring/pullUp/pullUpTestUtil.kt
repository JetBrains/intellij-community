// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.pullUp

import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiNamedElement
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.refactoring.chooseMembers
import org.jetbrains.kotlin.idea.refactoring.doMemberPullPushTest
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.idea.refactoring.memberInfo.qualifiedClassNameForRendering
import kotlin.io.path.Path

/**
 * Pulls up the marked members of the class at the caret in the Kotlin file [path], and compares the result with the `.after` files.
 * The `// TARGET_CLASS:` directive names the target class. Without it, the first super class is the target.
 * See [doMemberPullPushTest] for the files of the test and for [suffix].
 */
@ApiStatus.Internal
fun doKotlinPullUpTest(fixture: JavaCodeInsightTestFixture, path: String, suffix: String) {
    IgnoreTests.runTestIfNotDisabledByFileDirective(Path(path), IgnoreTests.DIRECTIVES.IGNORE_K2) {
        doMemberPullPushTest(fixture, path, suffix) { file ->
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
                KotlinPullUpHandler().invoke(fixture.project, fixture.editor, file, dataContext)
            }
        }
    }
}
