// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pullUp

import com.intellij.model.SymbolPointer
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.impl.light.LightPsiClassBuilder
import com.intellij.refactoring.memberPullUp.ModPlanJavaPullUpOptions
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpOptions
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpRefactoring
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.util.classMembers.MemberInfo
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfoStorage
import org.jetbrains.kotlin.idea.refactoring.pullUp.canMoveMemberToJavaClass
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The Java pull up on the ModPlan engine refuses a Kotlin target for good: the legacy pull up throws for it, as it needs a JVM element
 * factory of the language of the target, and the Kotlin plugin registers none.
 */
@TestApplication
class K2JavaPullUpOnModPlanTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)
    private val project get() = myFixture.project

    @Test
    fun testKotlinTargetIsNotSupported() {
        myFixture.configureByText("Base.kt", "open class Base")
        myFixture.configureByText("Source.java", "class Source extends Base { void foo() {} }")
        val request = ReadAction.compute<ModPlanRequest, RuntimeException> {
            val sourceClass = myFixture.findClass("Source")
            val key = ModPlanJavaPullUpOptions.createMemberInfoKey(MemberInfo(sourceClass.findMethodsByName("foo", false).single()))
            val optionValues = ModPlanOptionValues.EMPTY
                .with(ModPlanPullUpOptions.TARGET_CLASS, "Base")
                .with(ModPlanPullUpOptions.MEMBERS, key!!)
            ModPlanRequest(project, listOf(SymbolPointer.of(sourceClass)), optionValues)
        }

        val plan = ApplicationManager.getApplication().executeOnPooledThread<ModPlan> {
            ReadAction.computeBlocking<ModPlan, RuntimeException> { ModPlanPullUpRefactoring.getInstance().plan(request) }
        }.get()

        val refusal = plan as ModPlan.RefusedPlan
        assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED, refusal.reason)
    }

    /** The dialog calls `canMoveMemberToJavaClass` on the EDT, so it must enable a private property with no search for its usages. */
    @Test
    fun testDialogEnablesAnUnusedPrivateProperty() {
        myFixture.configureByText("A.java", "class A {}")
        val file = myFixture.configureByText("B.kt", "class B : A() { private val x = 1 }") as KtFile

        runInEdtAndWait {
            val javaClass = myFixture.findClass("A")
            val property = file.declarations.filterIsInstance<KtClass>().single().declarations.single() as KtProperty

            assertTrue(property.canMoveMemberToJavaClass(javaClass, javaLiteralInitializerText = "1"))
        }
    }

    /** The analysis writes Java text, so it refuses a target class that is not in a Java file, for example a Groovy class. */
    @Test
    fun testAnalysisRefusesATargetThatIsNotInAJavaFile() {
        val file = myFixture.configureByText("B.kt", "open class A\nclass B : A() { fun foo() {} }") as KtFile

        runReadActionBlocking {
            val source = file.declarations.filterIsInstance<KtClass>().first { it.name == "B" }
            val infos = KotlinMemberInfoStorage(source).getClassMemberInfos(source)

            assertNull(ModPlanKotlinPullUpJavaAnalyzer(source, LightPsiClassBuilder(file, "A"), infos).createAnalysis())
        }
    }

    /**
     * A member info reads the initializer of a property only on the first use, so a member info that no pull up to a Java class needs
     * costs no evaluation. A change of the initializer after the creation shows in the value.
     */
    @Test
    fun testMemberInfoReadsTheInitializerOnTheFirstUse() {
        val file = myFixture.configureByText("B.kt", "class B { val x = 1 }") as KtFile
        val property = runReadActionBlocking { file.declarations.filterIsInstance<KtClass>().single().declarations.single() as KtProperty }
        val info = runReadActionBlocking { KotlinMemberInfo.Declaration(property) }

        runInEdtAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                property.initializer!!.replace(KtPsiFactory(project).createExpression("2"))
            }
        }

        assertEquals("2", runReadActionBlocking { info.javaLiteralInitializerText })
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
