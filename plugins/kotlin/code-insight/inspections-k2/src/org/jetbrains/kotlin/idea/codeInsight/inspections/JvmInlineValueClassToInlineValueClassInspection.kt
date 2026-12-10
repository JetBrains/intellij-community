// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.inspections

import com.intellij.codeInspection.ProblemsHolder
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.psi.KotlinPsiHeuristics
import org.jetbrains.kotlin.idea.base.psi.addModifierKeyword
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinApplicableInspectionBase
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinModCommandQuickFix
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.ApplicabilityRange
import org.jetbrains.kotlin.idea.codeinsight.utils.StandardKotlinNames
import org.jetbrains.kotlin.idea.codeinsight.utils.deleteJvmInlineAnnotation
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtVisitor
import org.jetbrains.kotlin.psi.classVisitor

/**
 * Reports a `@JvmInline value class` that can use the `inline value class` syntax of Kotlin 2.5.
 * The quick fix removes `@JvmInline` and adds the `inline` modifier.
 * The range runs from `@JvmInline` to the name of the class.
 */
internal class JvmInlineValueClassToInlineValueClassInspection : KotlinApplicableInspectionBase.Simple<KtClass, Unit>() {

    override fun isAvailableForFile(file: PsiFile): Boolean =
        super.isAvailableForFile(file) &&
                file.languageVersionSettings.supportsFeature(LanguageFeature.ExplicitInlineValueClassesSyntax)

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): KtVisitor<*, *> = classVisitor { klass ->
        visitTargetElement(klass, holder, isOnTheFly)
    }

    override fun isApplicableByPsi(element: KtClass): Boolean =
        element.isValue() && !element.isInline() && !element.isInterface() && element.findJvmInlineAnnotation() != null

    override fun getApplicableRanges(element: KtClass): List<TextRange> =
        ApplicabilityRange.union(element) { klass ->
            listOfNotNull(klass.findJvmInlineAnnotation(), klass.nameIdentifier)
        }

    context(session: KaSession)
    override fun prepareContext(element: KtClass): Unit? {
        val annotation = element.findJvmInlineAnnotation() ?: return null
        return Unit.takeIf { annotation.typeReference?.type?.classId == StandardClassIds.Annotations.JvmInline }
    }

    override fun getProblemDescription(element: KtClass, context: Unit): String =
        KotlinBundle.message("inspection.jvm.inline.value.class.to.inline.value.class.problem.description")

    override fun createQuickFix(element: KtClass, context: Unit): KotlinModCommandQuickFix<KtClass> =
        object : KotlinModCommandQuickFix<KtClass>() {
            override fun getFamilyName(): String =
                KotlinBundle.message("inspection.jvm.inline.value.class.to.inline.value.class.fix.text")

            override fun applyFix(project: Project, element: KtClass, updater: ModPsiUpdater) {
                element.findJvmInlineAnnotation()?.deleteJvmInlineAnnotation()
                element.addModifierKeyword(KtTokens.INLINE_KEYWORD)
            }
        }
}

private fun KtClass.findJvmInlineAnnotation(): KtAnnotationEntry? =
    KotlinPsiHeuristics.findAnnotation(this, StandardKotlinNames.Jvm.JvmInline)
