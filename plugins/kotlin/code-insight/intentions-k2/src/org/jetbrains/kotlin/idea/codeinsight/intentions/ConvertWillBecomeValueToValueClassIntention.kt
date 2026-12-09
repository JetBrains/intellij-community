// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeinsight.intentions

import com.intellij.codeInsight.intention.PriorityAction
import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.Presentation
import com.intellij.openapi.util.TextRange
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.intentions.KotlinApplicableModCommandAction
import org.jetbrains.kotlin.idea.k2.codeinsight.valueClasses.WillBecomeValueConversion
import org.jetbrains.kotlin.idea.k2.codeinsight.valueClasses.WillBecomeValueConversion.Companion.findWillBecomeValueAnnotation
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.psiUtil.endOffset
import org.jetbrains.kotlin.psi.psiUtil.startOffset

/**
 * Converts a `@WillBecomeValue` class to a `value class`, together with its `@WillBecomeValue` superclasses and subclasses.
 * [WillBecomeValueConversion] describes the conversion.
 */
internal class ConvertWillBecomeValueToValueClassIntention :
    KotlinApplicableModCommandAction<KtClass, WillBecomeValueConversion>(KtClass::class) {

    override fun getFamilyName(): @IntentionFamilyName String =
        KotlinBundle.message("intention.convert.will.become.value.to.value.class")

    override fun getActionPresentation(context: ActionContext, element: KtClass): Presentation? {
        val elementContext = getElementContext(context, element) ?: return null
        val text = if (elementContext.classes.size == 1) {
            familyName
        } else {
            KotlinBundle.message("intention.convert.will.become.value.to.value.class.hierarchy")
        }
        return Presentation.of(text).withPriority(PriorityAction.Priority.HIGH)
    }

    override fun isApplicableByPsi(element: KtClass): Boolean {
        if (element.nameIdentifier == null || element.isInterface() || element.isEnum() || element.isAnnotation()) return false
        if (element.isValue() || element.isInline()) return false
        if (element.findWillBecomeValueAnnotation() == null) return false
        return element.languageVersionSettings.supportsFeature(LanguageFeature.FullValueClasses)
    }

    /**
     * The range starts at the modifiers and the annotations of the class, and ends at its name.
     */
    override fun getApplicableRanges(element: KtClass): List<TextRange> {
        val nameIdentifier = element.nameIdentifier ?: return emptyList()
        val start = element.modifierList ?: element.getClassOrInterfaceKeyword() ?: nameIdentifier
        return listOf(TextRange(start.startOffset, nameIdentifier.endOffset).shiftLeft(element.startOffset))
    }

    /**
     * [invoke] calls this function again for the copy of the file.
     * The inheritor search does not find the subclasses of a class in the copy, so the function works with the original class.
     */
    context(session: KaSession)
    override fun prepareContext(element: KtClass): WillBecomeValueConversion? {
        val file = element.containingFile
        if (file.originalFile == file) return WillBecomeValueConversion.collect(element)
        val original = PsiTreeUtil.findSameElementInCopy(element, file.originalFile)
        return analyze(original) { WillBecomeValueConversion.collect(original) }
    }

    override fun invoke(
        actionContext: ActionContext,
        element: KtClass,
        elementContext: WillBecomeValueConversion,
        updater: ModPsiUpdater,
    ) {
        // The updater gives a writable copy only before the first change
        val classes = elementContext.classes.map(updater::getWritable)
        val optInArguments = elementContext.redundantOptInArguments.map(updater::getWritable)
        WillBecomeValueConversion.apply(classes, optInArguments)
    }
}
