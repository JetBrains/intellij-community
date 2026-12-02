// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.inspections

import com.intellij.codeInspection.CleanupLocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.openapi.project.Project
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.idea.base.psi.isRedundant
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinApplicableInspectionBase
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinModCommandQuickFix
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.primaryConstructorVisitor

internal class RemoveEmptyPrimaryConstructorInspection :
    KotlinApplicableInspectionBase.Simple<KtPrimaryConstructor, Unit>(), CleanupLocalInspectionTool {

    context(session: KaSession)
    override fun prepareContext(element: KtPrimaryConstructor): Unit = Unit

    override fun buildVisitor(
        holder: ProblemsHolder,
        isOnTheFly: Boolean,
    ): KtVisitorVoid = primaryConstructorVisitor { constructor ->
        visitTargetElement(constructor, holder, isOnTheFly)
    }

    override fun isApplicableByPsi(element: KtPrimaryConstructor): Boolean = element.isRedundant()

    override fun getProblemDescription(element: KtPrimaryConstructor, context: Unit): String =
        KotlinBundle.message("remove.empty.primary.constructor")

    override fun createQuickFix(
        element: KtPrimaryConstructor,
        context: Unit,
    ): KotlinModCommandQuickFix<KtPrimaryConstructor> = object : KotlinModCommandQuickFix<KtPrimaryConstructor>() {
        override fun getFamilyName(): String = KotlinBundle.message("remove.empty.primary.constructor")

        override fun applyFix(project: Project, element: KtPrimaryConstructor, updater: ModPsiUpdater) {
            element.delete()
        }
    }
}
