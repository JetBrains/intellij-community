// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.quickfix

import com.intellij.codeInsight.intention.PriorityAction
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.Presentation
import org.jetbrains.kotlin.idea.base.codeInsight.ShortenReferencesFacility
import org.jetbrains.kotlin.idea.base.psi.appendValueArgument
import org.jetbrains.kotlin.idea.base.psi.getOrCreatePrimaryConstructor
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.intentions.KotlinPsiUpdateModCommandAction
import org.jetbrains.kotlin.idea.quickfix.AddAnnotationFix.Kind
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtCollectionLiteralExpression
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.getNextSiblingIgnoringWhitespaceAndComments
import org.jetbrains.kotlin.renderer.render


class OptInFixes {
    /**
     * A specialized subclass of [AddAnnotationFix] that adds @OptIn(...) annotations to declarations,
     * containing classes, or constructors.
     *
     * This class overrides [getActionPresentation] to provide more descriptive opt-in-specific messages.
     * For a class with the [Kind.Constructor] kind, it annotates the primary constructor and creates it when the class has none.
     *
     * @param element a declaration to annotate
     * @param optInClassId fully qualified opt-in class id
     * @param kind the annotation kind (desired scope)
     * @param argumentClassFqName the fully qualified name of the annotation to opt-in
     * @param priority wanted priority of the action
     *
     */
    class UseOptInAnnotationFix(
        element: KtElement,
        private val optInClassId: ClassId,
        private val kind: Kind,
        private val argumentClassFqName: FqName,
        private val priority: PriorityAction.Priority,
    ) : AddAnnotationFix(element, optInClassId, Kind.Self, argumentClassFqName.asClassLiteral()) {

        public override fun getActionPresentation(context: ActionContext, element: KtElement): Presentation =
            getOptInAnnotationFixPresentation(element, kind, argumentClassFqName).withPriority(priority)

        override fun getFamilyName(): String = KotlinBundle.message("fix.opt_in.annotation.family")

        override fun invoke(context: ActionContext, element: KtElement, updater: ModPsiUpdater) {
            super.invoke(context, element.annotationTarget(kind), updater)
        }
    }

    class ModifyOptInAnnotationFix(
        element: KtAnnotationEntry,
        private val kind: Kind,
        private val argumentClassFqName: FqName,
        private val priority: PriorityAction.Priority
    ) : KotlinPsiUpdateModCommandAction.ElementContextless<KtAnnotationEntry>(element) {

        public override fun getActionPresentation(context: ActionContext, element: KtAnnotationEntry): Presentation =
            getOptInAnnotationFixPresentation(element, kind, argumentClassFqName).withPriority(priority)

        override fun getFamilyName(): String = KotlinBundle.message("fix.opt_in.annotation.family")

        override fun invoke(context: ActionContext, element: KtAnnotationEntry, updater: ModPsiUpdater) {
            element.addOptInMarker(argumentClassFqName)
        }
    }

    /**
     * A specialized subclass of [AddAnnotationFix] that adds propagating opted-in annotations
     * to declarations, containing classes, or constructors.
     *
     * This class overrides [getActionPresentation] to provide more descriptive opt-in-specific messages.
     * For a class with the [Kind.Constructor] kind, it annotates the primary constructor and creates it when the class has none.
     *
     * @param element a declaration to annotate
     * @param annotationClassId fully qualified annotation class id
     * @param kind the annotation kind (desired scope)
     * @param argumentClassFqName the qualified class name to be added to the annotation entry in the format '::class'
     * @param priority wanted priority of the action
     *
     */
    class PropagateOptInAnnotationFix(
        element: KtDeclaration,
        private val annotationClassId: ClassId,
        private val kind: Kind,
        private val argumentClassFqName: FqName? = null,
        private val priority: PriorityAction.Priority = PriorityAction.Priority.NORMAL,
    ) : AddAnnotationFix(element, annotationClassId, Kind.Self, argumentClassFqName?.asClassLiteral()) {

        override fun getActionPresentation(context: ActionContext, element: KtElement): Presentation {
            val annotationName = annotationClassId.shortClassName.asString()
            val annotationEntry = if (argumentClassFqName != null) "(${argumentClassFqName.shortName().asString()}::class)" else ""
            val argumentText = annotationName + annotationEntry
            val actionName = when (kind) {
                is Kind.Self -> KotlinBundle.message("fix.opt_in.text.use.statement", argumentText)
                is Kind.Constructor -> KotlinBundle.message("fix.opt_in.text.propagate.constructor", argumentText)
                is Kind.Declaration -> KotlinBundle.message("fix.opt_in.text.propagate.declaration", argumentText, kind.name ?: "?")
                is Kind.ContainingClass if element is KtObjectDeclaration -> KotlinBundle.message(
                    "fix.opt_in.text.propagate.containing.object", argumentText, kind.name ?: "?"
                )

                is Kind.ContainingClass -> KotlinBundle.message(
                    "fix.opt_in.text.propagate.containing.class", argumentText, kind.name ?: "?"
                )

                else -> error("Unexpected kind type")
            }
            return Presentation.of(actionName).withPriority(priority)
        }

        override fun getFamilyName(): String = KotlinBundle.message("fix.opt_in.propagate.family")

        override fun invoke(context: ActionContext, element: KtElement, updater: ModPsiUpdater) {
            super.invoke(context, element.annotationTarget(kind), updater)
        }
    }
}

/**
 * Adds the class literal of [markerFqName] to this `@OptIn` entry, and shortens the references of the added class literal.
 * When the entry has a named argument, the class literal goes to its array, because a positional argument cannot follow it:
 * to the end of an array literal, such as `markerClass = [A::class]`, or of a spread call, such as `markerClass = *arrayOf(A::class)`.
 * A single value, such as `markerClass = A::class`, becomes an array literal.
 * Otherwise, the class literal becomes the last argument.
 */
fun KtAnnotationEntry.addOptInMarker(markerFqName: FqName) {
    val annotationInnerText = markerFqName.asClassLiteral()
    val psiFactory = KtPsiFactory(project)
    val namedArgument = valueArguments.filterIsInstance<KtValueArgument>().firstOrNull { it.isNamed() }
    val added = namedArgument?.addToArray(annotationInnerText)
        ?: valueArgumentList?.appendValueArgument(psiFactory.createArgument(annotationInnerText))
        ?: addAfter(psiFactory.createCallArguments("($annotationInnerText)"), lastChild) as KtElement
    ShortenReferencesFacility.getInstance().shorten(added)
}

/**
 * Adds [elementText] to the array of this named argument, and gives the added element.
 * Gives `null` when the argument has another form, such as a spread of a variable.
 */
private fun KtValueArgument.addToArray(elementText: String): KtElement? {
    val psiFactory = KtPsiFactory(project)
    val expression = getArgumentExpression() ?: return null
    return when {
        expression is KtCollectionLiteralExpression -> expression.appendElement(psiFactory.createExpression(elementText))
        getSpreadElement() != null ->
            (expression as? KtCallExpression)?.valueArgumentList?.appendValueArgument(psiFactory.createArgument(elementText))
        else -> {
            val arrayLiteral = expression.replace(psiFactory.createExpression("[${expression.text}]")) as KtCollectionLiteralExpression
            arrayLiteral.appendElement(psiFactory.createExpression(elementText))
        }
    }
}

/**
 * Adds [element] after the last element of this array literal, after a trailing comma if the array has one.
 */
private fun KtCollectionLiteralExpression.appendElement(element: KtExpression): KtElement? {
    val lastElement = innerExpressions.lastOrNull() ?: return rightBracket?.let { addBefore(element, it) as KtElement }
    val psiFactory = KtPsiFactory(project)
    val comma = lastElement.getNextSiblingIgnoringWhitespaceAndComments()?.takeIf { it.node.elementType == KtTokens.COMMA }
        ?: addAfter(psiFactory.createComma(), lastElement)
    val added = addAfter(element, comma) as KtElement
    addAfter(psiFactory.createWhiteSpace(" "), comma)
    return added
}

private fun FqName.asClassLiteral(): String = "${render()}::class"

/**
 * Returns the primary constructor of a class with the [Kind.Constructor] kind, and creates it when the class has none.
 * Returns the element itself for all other cases.
 */
private fun KtElement.annotationTarget(kind: Kind): KtElement =
    if (this is KtClass && kind is Kind.Constructor) getOrCreatePrimaryConstructor() else this

private fun getOptInAnnotationFixPresentation(
    element: KtElement,
    kind: Kind,
    argumentClassFqName: FqName
): Presentation {
    val argumentText = argumentClassFqName.shortName().asString()
    val actionName = when (kind) {
        is Kind.Self -> KotlinBundle.message("fix.opt_in.text.use.statement", argumentText)
        is Kind.Constructor -> KotlinBundle.message("fix.opt_in.text.use.constructor", argumentText)
        is Kind.Declaration -> KotlinBundle.message("fix.opt_in.text.use.declaration", argumentText, kind.name ?: "?")
        is Kind.ContainingClass if element is KtObjectDeclaration && kind.name != null -> KotlinBundle.message(
            "fix.opt_in.text.use.containing.object",
            argumentText,
            kind.name
        )

        is Kind.ContainingClass if element is KtObjectDeclaration && kind.name == null -> KotlinBundle.message(
            "fix.opt_in.text.use.containing.anonymous.object",
            argumentText
        )

        is Kind.ContainingClass -> KotlinBundle.message(
            "fix.opt_in.text.use.containing.class",
            argumentText,
            kind.name ?: "?"
        )

        else -> error("Unexpected kind type")
    }
    return Presentation.of(actionName)
}
