// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.psi.PsiElement
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.k2.refactoring.introduceTypeAlias.IntroduceTypeAliasDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.introduceTypeAlias.KotlinIntroduceTypeAliasHandler
import org.jetbrains.kotlin.idea.refactoring.introduce.doIntroduceTypeAliasTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach

abstract class AbstractK2IntroduceTypeAliasTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs [doK2IntroduceTypeAliasTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doK2IntroduceTypeAliasTest(fixture, it, DESCRIPTOR.sdk) }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        fixture.project.invalidateCaches()
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

/**
 * Introduces a type alias with [KotlinIntroduceTypeAliasHandler] for the selection in the main file [path],
 * and compares the result with the expected files. See [doIntroduceTypeAliasTest] for the directives.
 */
private fun doK2IntroduceTypeAliasTest(fixture: JavaCodeInsightTestFixture, path: String, sdk: Sdk?) {
    doIntroduceTypeAliasTest(fixture, path, sdk) { explicitPreviousSibling, aliasName, aliasVisibility ->
        object : KotlinIntroduceTypeAliasHandler() {
            override fun doInvoke(
                project: Project,
                editor: Editor,
                elements: List<PsiElement>,
                targetSibling: KtElement,
                descriptorSubstitutor: ((IntroduceTypeAliasDescriptor) -> IntroduceTypeAliasDescriptor)?
            ) {
                super.doInvoke(project, editor, elements, (explicitPreviousSibling ?: targetSibling) as KtElement) {
                    it.copy(name = aliasName ?: it.name, visibility = aliasVisibility ?: it.visibility)
                }
            }
        }
    }
}
