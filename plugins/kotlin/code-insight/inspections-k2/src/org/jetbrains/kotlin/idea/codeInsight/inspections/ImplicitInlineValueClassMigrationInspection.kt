// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.inspections

import com.intellij.codeInspection.CleanupLocalInspectionTool
import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.codeInspection.options.OptPane
import com.intellij.codeInspection.options.OptPane.checkbox
import com.intellij.codeInspection.options.OptPane.pane
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinApplicableInspectionBase
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.ApplicabilityRange
import org.jetbrains.kotlin.idea.codeinsight.utils.canBecomeInlineValueClass
import org.jetbrains.kotlin.idea.codeinsight.utils.findJvmInlineAnnotation
import org.jetbrains.kotlin.idea.migration.MigrationInfo
import org.jetbrains.kotlin.idea.quickfix.AddInlineModifierToValueClassFix
import org.jetbrains.kotlin.idea.quickfix.migration.MigrationFix
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtVisitor
import org.jetbrains.kotlin.psi.classVisitor

/**
 * Reports a single-field `value class` that is inline only because full value classes are off, and adds the `inline` modifier.
 * The Kotlin migration after an update to Kotlin 2.5 runs it on a module or on the project, and Code Cleanup runs it too.
 *
 * With [replaceJvmInline], the inspection also reports a `@JvmInline value class` in a batch run, and the fix replaces `@JvmInline` with `inline`.
 * The editor skips such a class, because [JvmInlineValueClassToInlineValueClassInspection] offers the same change there.
 */
@ApiStatus.Internal
class ImplicitInlineValueClassMigrationInspection :
    KotlinApplicableInspectionBase<KtClass, Unit>(), MigrationFix, CleanupLocalInspectionTool {

    @JvmField
    var replaceJvmInline: Boolean = false

    override fun getOptionsPane(): OptPane = pane(
        checkbox("replaceJvmInline", KotlinBundle.message("inspection.implicit.inline.value.class.migration.option.replace.jvm.inline"))
    )

    override fun isApplicable(migrationInfo: MigrationInfo): Boolean {
        val sinceVersion = LanguageFeature.ExplicitInlineValueClassesSyntax.sinceVersion ?: return false
        return migrationInfo.oldLanguageVersion < sinceVersion && migrationInfo.newLanguageVersion >= sinceVersion
    }

    override fun isAvailableForFile(file: PsiFile): Boolean {
        if (!super.isAvailableForFile(file)) return false
        val settings = file.languageVersionSettings
        return settings.supportsFeature(LanguageFeature.ExplicitInlineValueClassesSyntax) &&
                !settings.supportsFeature(LanguageFeature.FullValueClasses)
    }

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): KtVisitor<*, *> = classVisitor { klass ->
        if (isOnTheFly && klass.findJvmInlineAnnotation() != null) return@classVisitor
        visitTargetElement(klass, holder, isOnTheFly)
    }

    override fun isApplicableByPsi(element: KtClass): Boolean = element.canBecomeInlineValueClass(replaceJvmInline)

    override fun getApplicableRanges(element: KtClass): List<TextRange> =
        ApplicabilityRange.union(element) { klass ->
            listOfNotNull(klass.findJvmInlineAnnotation() ?: klass.modifierList?.getModifier(KtTokens.VALUE_KEYWORD), klass.nameIdentifier)
        }

    context(session: KaSession)
    override fun prepareContext(element: KtClass): Unit? {
        val annotation = element.findJvmInlineAnnotation() ?: return Unit
        return Unit.takeIf { annotation.typeReference?.type?.classId == StandardClassIds.Annotations.JvmInline }
    }

    /**
     * The editor shows no highlight, because the compiler already reports the class there.
     * In a batch run, such as the Kotlin migration or Code Cleanup, the problem has the level of the profile.
     * The fix is [AddInlineModifierToValueClassFix], as in the compiler quick fix, so the editor shows one item for both.
     */
    override fun InspectionManager.createProblemDescriptor(
        element: KtClass,
        context: Unit,
        rangeInElement: TextRange?,
        onTheFly: Boolean,
    ): ProblemDescriptor = createProblemDescriptor(
        element,
        rangeInElement,
        KotlinBundle.message("inspection.implicit.inline.value.class.migration.problem.description"),
        if (onTheFly) ProblemHighlightType.INFORMATION else ProblemHighlightType.GENERIC_ERROR_OR_WARNING,
        onTheFly,
        LocalQuickFix.from(AddInlineModifierToValueClassFix.create(element, replaceJvmInline))!!,
    )
}
