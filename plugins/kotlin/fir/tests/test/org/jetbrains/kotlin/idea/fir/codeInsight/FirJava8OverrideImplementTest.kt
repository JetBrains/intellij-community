// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.codeInsight

import com.intellij.codeInsight.generation.OverrideImplementExploreUtil
import com.intellij.codeInsight.generation.OverrideImplementUtil
import com.intellij.codeInsight.generation.PsiMethodMember
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiSubstitutor
import com.intellij.psi.util.TypeConversionUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.codeInsight.KotlinOverrideImplementTester
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the override and implement members tests with the full JDK and the K2 handlers.
 */
@TestApplication
internal class FirJava8OverrideImplementTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private val tester by lazy { KotlinOverrideImplementTester(myFixture, FirOverrideImplementTestMixIn) }

    @BeforeEach
    fun setUpTestDataPath() {
        myFixture.testDataPath = IDEA_TEST_DATA_DIR.resolve("codeInsight/overrideImplement/jdk8").slashedPath
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    @Test
    fun testOverrideCollectionStream() {
        tester.doOverrideFileTest("stream")
    }

    @Test
    fun testImplementKotlinInterface(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = myFixture.addFileToProject(
            "A.kt", """interface A<T> {
    fun <L : T> foo(l : L)
}"""
        )
        val javaFile = myFixture.configureByFile(myFixture.getTestName(true) + ".java")

        val (psiClass, candidates) = readAction {
            val superClass = (file as KtFile).classes[0]
            val psiClass = (javaFile as PsiJavaFile).classes[0]
            val method = superClass.methods[0]
            val substitutor = TypeConversionUtil.getSuperClassSubstitutor(superClass, psiClass, PsiSubstitutor.EMPTY)
            psiClass to listOf(PsiMethodMember(method, OverrideImplementExploreUtil.correctSubstitutor(method, substitutor)))
        }
        withContext(Dispatchers.EDT) {
            myFixture.project.executeWriteCommand("") {
                OverrideImplementUtil.overrideOrImplementMethodsInRightPlace(myFixture.editor, psiClass, candidates, false, true)
            }
        }

        myFixture.checkResultByFile(myFixture.getTestName(true) + ".after.java")
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
