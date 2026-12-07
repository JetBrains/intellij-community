// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.rename

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.SmartPsiFileRange
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanChain
import com.intellij.refactoring.modplan.ModPlanExecutionResult
import com.intellij.refactoring.modplan.ModPlanExecutor
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanRefactoring
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.modplan.rename.ModPlanRenameRefactoring
import com.intellij.refactoring.rename.naming.AutomaticRenamerFactory
import com.intellij.testFramework.ModPlanRenameTestSupport
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.runInEdtAndGet
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import java.util.concurrent.Callable

/**
 * The base of the tests of the rename on the ModPlan engine in a Kotlin project. The plan is made on a background thread, as the MCP tool
 * makes it, and the write runs on the EDT. The test runs off the EDT, and the PSI reads run in a read action.
 */
abstract class AbstractModPlanKotlinRenameTest {
    protected val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    protected val project get() = myFixture.project
    protected val testRootDisposable get() = myFixture.testRootDisposable

    @AfterEach
    fun invalidateProjectCaches() {
        project.invalidateCaches()
    }

    /** Runs [action] on the EDT with the analysis allowed there, as the JUnit 3 test ran each test. */
    @OptIn(KaAllowAnalysisOnEdt::class)
    protected fun <T> runInEdtWithAnalysis(action: () -> T): T = runInEdtAndGet { allowAnalysisOnEdt(action) }

    protected fun plan(element: PsiElement, newName: String, options: ModPlanOptionValues = ModPlanOptionValues.EMPTY): ModPlan.AcceptedPlan {
        lastRequest = runReadActionBlocking { ModPlanRenameRefactoring.request(project, element, newName, substitute = true, options) }
        return assertInstanceOf(ModPlan.AcceptedPlan::class.java, ModPlanRenameTestSupport.planOnModPlan(project, element, newName, options))
    }

    /** The request of the last [plan]. */
    private var lastRequest: ModPlanRequest? = null

    /**
     * @return the plan of the request of the last [plan] without [excludedUsages], as the flow plans after a preview; call it in
     * [execute] or [runInBackground]
     */
    protected fun planWithout(excludedUsages: List<SmartPsiFileRange>): ModPlan {
        val request = lastRequest!!
        val excluded = runReadActionBlocking { ModPlanRefactoring.excludedUsagesOf(excludedUsages) }
        return ModPlanRenameRefactoring.getInstance()
            .plan(ModPlanChain.withOptionValues(request, request.optionValues().with(ModPlanRefactoring.EXCLUDED_USAGES, excluded)))
    }

    /** Writes the plan that [plan] makes on a background thread. */
    protected fun execute(plan: () -> ModPlan) {
        val accepted = assertInstanceOf(ModPlan.AcceptedPlan::class.java, runInBackground(plan))
        assertFalse(accepted.conflicts.needsConfirmation(), "unexpected conflicts: ${accepted.conflicts.conflicts.map { it.messages }}")
        assertInstanceOf(
            ModPlanExecutionResult.Applied::class.java,
            runInEdtWithAnalysis { ModPlanExecutor.execute(accepted.execution, true) },
        )
    }

    /** @return the places of [plan] in [file] that hold [offset] */
    protected fun findPlacesAt(plan: ModPlan.AcceptedPlan, file: PsiFile, offset: Int): List<SmartPsiFileRange> {
        val places = runReadActionBlocking {
            plan.usages.filter { place ->
                val range = place.range
                place.virtualFile == file.virtualFile && range != null && range.startOffset <= offset && offset < range.endOffset
            }
        }
        assertTrue(places.isNotEmpty())
        return places
    }

    protected fun <T> runInBackground(action: () -> T): T =
        PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(Callable { runReadActionBlocking(action) }))

    protected fun enableRenamers(factoryClass: Class<out AutomaticRenamerFactory>): ModPlanOptionValues =
        ModPlanRenameTestSupport.withRenamersOf(factoryClass)

    protected inline fun <reified T : PsiNamedElement> findDeclaration(file: PsiFile, name: String): T =
        runReadActionBlocking { PsiTreeUtil.findChildrenOfType(file, T::class.java).single { it.name == name } }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
