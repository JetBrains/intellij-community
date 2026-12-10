// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.inspections

import com.intellij.codeInspection.CleanupLocalInspectionTool
import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.codeInspection.options.OptPane
import com.intellij.codeInspection.options.OptPane.checkbox
import com.intellij.codeInspection.options.OptPane.pane
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.annotations.ApiStatus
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
import org.jetbrains.kotlin.idea.migration.MigrationInfo
import org.jetbrains.kotlin.idea.quickfix.migration.MigrationFix
import org.jetbrains.kotlin.idea.search.ExpectActualUtils.withExpectedActuals
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtVisitor
import org.jetbrains.kotlin.psi.classVisitor

/**
 * Reports a single-field `value class` that is inline only because full value classes are off, and adds the `inline` modifier.
 * The Kotlin migration after an update to Kotlin 2.5 runs it on a module or on the project, and Code Cleanup runs it too.
 *
 * The fix also changes the linked `expect` and `actual` classes that are inline in the same way.
 * With [replaceJvmInline], the inspection also reports a `@JvmInline value class`, and the fix replaces `@JvmInline` with `inline`.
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
        createQuickFix(),
    )

    private fun createQuickFix(): KotlinModCommandQuickFix<KtClass> {
        val replaceJvmInline = replaceJvmInline
        return object : KotlinModCommandQuickFix<KtClass>() {
            override fun getFamilyName(): String = KotlinBundle.message("inspection.implicit.inline.value.class.migration.fix.text")

            override fun applyFix(project: Project, element: KtClass, updater: ModPsiUpdater) {
                val original = PsiTreeUtil.findSameElementInCopy(element, element.containingFile.originalFile)
                val classes = withExpectedActuals(original)
                    .filterIsInstance<KtClass>()
                    .filter { it == original || it.canBecomeInlineValueClass(replaceJvmInline) }
                    .map(updater::getWritable)
                for (klass in classes) {
                    klass.findJvmInlineAnnotation()?.deleteJvmInlineAnnotation()
                    klass.addModifierKeyword(KtTokens.INLINE_KEYWORD)
                }
            }
        }
    }
}

/**
 * Whether this class is a single-field `value class` without `inline`.
 * A class with `@JvmInline` counts only with [withJvmInline].
 */
private fun KtClass.canBecomeInlineValueClass(withJvmInline: Boolean): Boolean {
    if (!isValue() || isInline() || isInterface()) return false
    if (primaryConstructorParameters.size != 1) return false
    return withJvmInline || findJvmInlineAnnotation() == null
}

private fun KtClass.findJvmInlineAnnotation(): KtAnnotationEntry? =
    KotlinPsiHeuristics.findAnnotation(this, StandardKotlinNames.Jvm.JvmInline)
