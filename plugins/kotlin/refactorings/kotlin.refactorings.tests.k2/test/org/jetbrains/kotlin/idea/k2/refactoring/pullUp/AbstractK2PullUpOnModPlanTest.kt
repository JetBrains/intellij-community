// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pullUp

import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiNamedElement
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpFlow
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.idea.refactoring.pullUp.KotlinPullUpHandler
import org.jetbrains.kotlin.idea.refactoring.pullUp.KotlinPullUpQuestion
import org.jetbrains.kotlin.psi.KtClassOrObject

/**
 * The data of [AbstractK2PullUpTest], run on the ModPlan engine through the handler: the registry key `refactoring.pullUp.modPlan` is on,
 * so [KotlinPullUpHandler] runs [ModPlanPullUpFlow] with the answers of the test helper, and the flow fails the test if the legacy pull up
 * would run instead.
 */
abstract class AbstractK2PullUpOnModPlanTest : AbstractK2PullUpTest() {
    override fun invokePullUp(file: PsiFile, dataContext: DataContext, helper: KotlinPullUpHandler.TestHelper) {
        val disposable = Disposer.newDisposable()
        try {
            Registry.get(REGISTRY_KEY).setValue(true, disposable)
            ModPlanPullUpFlow.failOnLegacyInTests(disposable)
            val flowHelper = object : KotlinPullUpHandler.TestHelper by helper {
                override fun runModPlanFlow(
                    project: Project,
                    classOrObject: KtClassOrObject,
                    targetClass: PsiNamedElement,
                    selectedMembers: List<KotlinMemberInfo>,
                ): Boolean {
                    val flowDisposable = Disposer.newDisposable()
                    try {
                        ModPlanPullUpFlow.answerInTests(
                            { KotlinPullUpQuestion.createAnswers(it, targetClass, selectedMembers) ?: it },
                            flowDisposable,
                        )
                        return ModPlanPullUpFlow.run(project, classOrObject, emptyList())
                    } finally {
                        Disposer.dispose(flowDisposable)
                    }
                }
            }
            val flowContext = SimpleDataContext.getSimpleContext(KotlinPullUpHandler.PULL_UP_TEST_HELPER_KEY, flowHelper)
            super.invokePullUp(file, flowContext, flowHelper)
        } finally {
            Disposer.dispose(disposable)
        }
    }

    companion object {
        private const val REGISTRY_KEY = "refactoring.pullUp.modPlan"
    }
}
