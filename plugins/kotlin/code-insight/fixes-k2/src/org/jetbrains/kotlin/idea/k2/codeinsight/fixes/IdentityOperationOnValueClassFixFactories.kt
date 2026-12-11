// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.fixes

import com.intellij.codeInsight.intention.PriorityAction
import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.Presentation
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaIntersectionType
import org.jetbrains.kotlin.analysis.api.types.KaStandardTypeClassIds
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.withNullability
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.analysis.api.utils.isPossiblySubTypeOf
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.psi.KotlinPsiHeuristics
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.intentions.KotlinPsiUpdateModCommandAction
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixFactory
import org.jetbrains.kotlin.idea.codeinsight.utils.StandardKotlinNames
import org.jetbrains.kotlin.idea.codeinsight.utils.deleteJvmInlineAnnotation
import org.jetbrains.kotlin.idea.quickfix.RemoveModifierFixBase
import org.jetbrains.kotlin.idea.refactoring.canRefactorElement
import org.jetbrains.kotlin.lexer.KtModifierKeywordToken
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtModifierListOwner
import org.jetbrains.kotlin.psi.KtPsiFactory

/**
 * Quick fixes for an identity operation on a type without identity: a value class, an unsigned type or a primitive.
 * The operations are `===`, `!==`, `synchronized`, and identity-sensitive JVM calls such as `System.identityHashCode`.
 */
internal object IdentityOperationOnValueClassFixFactories {

    val forbiddenIdentityEqualsFactory = KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.ForbiddenIdentityEquals ->
        createIdentityEqualsFixes(diagnostic.psi, diagnostic.leftType, diagnostic.rightType)
    }

    val forbiddenIdentityEqualsWarningFactory =
        KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.ForbiddenIdentityEqualsWarning ->
            createIdentityEqualsFixes(diagnostic.psi, diagnostic.leftType, diagnostic.rightType)
        }

    val deprecatedIdentityEqualsFactory = KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.DeprecatedIdentityEquals ->
        createIdentityEqualsFixes(diagnostic.psi, diagnostic.leftType, diagnostic.rightType)
    }

    val implicitBoxingInIdentityEqualsFactory =
        KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.ImplicitBoxingInIdentityEquals ->
            createIdentityEqualsFixes(diagnostic.psi, diagnostic.leftType, diagnostic.rightType)
        }

    val synchronizedBlockOnValueClassOrPrimitiveErrorFactory =
        KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.SynchronizedBlockOnValueClassOrPrimitiveError ->
            listOfNotNull(createRemoveValueModifierFix(diagnostic.valueClassOrPrimitive))
        }

    val synchronizedBlockOnValueClassOrPrimitiveWarningFactory =
        KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.SynchronizedBlockOnValueClassOrPrimitiveWarning ->
            listOfNotNull(createRemoveValueModifierFix(diagnostic.valueClassOrPrimitive))
        }

    val identitySensitiveOperationsWithValueTypeFactory =
        KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.IdentitySensitiveOperationsWithValueType ->
            listOfNotNull(createRemoveValueModifierFix(diagnostic.type))
        }

    context(_: KaSession)
    private fun createIdentityEqualsFixes(
        element: KtElement,
        leftType: KaType,
        rightType: KaType,
    ): List<KotlinPsiUpdateModCommandAction<*, *>> {
        val binaryExpression = element as? KtBinaryExpression ?: return emptyList()
        val equalityOperator = when (binaryExpression.operationToken) {
            KtTokens.EQEQEQ -> "=="
            KtTokens.EXCLEQEQEQ -> "!="
            else -> return emptyList()
        }
        return buildList {
            if (isEqualityApplicable(binaryExpression, leftType, rightType)) {
                add(ReplaceIdentityEqualityWithEqualityFix(binaryExpression, equalityOperator))
            }
            createRemoveValueModifierFix(leftType, rightType)?.let(::add)
        }
    }

    /**
     * Mirrors the rule of the compiler for `==` (RULES1 in `FirEqualityCompatibilityChecker`).
     * The compiler checks `==` only when an operand is a builtin type or an inline value class,
     * and with `StrictEqualsForStructuralClasses` also when an operand is a final structural class.
     * Then `==` is not applicable to unrelated operands.
     */
    context(_: KaSession)
    private fun isEqualityApplicable(element: KtElement, leftType: KaType, rightType: KaType): Boolean {
        val left = EqualityOperand.of(leftType) ?: return true
        val right = EqualityOperand.of(rightType) ?: return true
        val isStructuralChecked = element.languageVersionSettings.supportsFeature(LanguageFeature.StrictEqualsForStructuralClasses)
        val isChecked = left.isBuiltin || right.isBuiltin || left.isInlineValueClass || right.isInlineValueClass ||
                isStructuralChecked && (left.isFinalStructuralClass || right.isFinalStructuralClass)
        return !isChecked || !left.isIncompatibleWith(right)
    }

    /**
     * An operand of `==` with the classes of its upper bounds, which decide whether the compiler checks the operand.
     * [isPossiblySubTypeOf] relates the operands without type arguments, so `Box<Int>` and `Box<String>` are related.
     */
    private class EqualityOperand(private val type: KaType, private val bounds: List<KaClassSymbol>) {
        val isBuiltin: Boolean = bounds.any { it.classId in BUILTIN_CLASS_IDS || it.classKind == KaClassKind.ENUM_CLASS }
        val isInlineValueClass: Boolean = bounds.any { (it as? KaNamedClassSymbol)?.isInline == true }
        val isFinalStructuralClass: Boolean = isFinal() && bounds.any { it.isStructural() }

        private fun isFinal(): Boolean = bounds.any { it.classKind != KaClassKind.INTERFACE && it.isFinalClass() }
        private fun isClass(): Boolean = bounds.any { it.classKind != KaClassKind.INTERFACE }
        private fun isConcrete(): Boolean = bounds.size == 1

        context(_: KaSession)
        fun isIncompatibleWith(other: EqualityOperand): Boolean = when {
            isFinal() || other.isFinal() -> isUnrelatedTo(other)
            isConcrete() && other.isConcrete() && isClass() && other.isClass() -> isUnrelatedTo(other)
            else -> false
        }

        context(_: KaSession)
        private fun isUnrelatedTo(other: EqualityOperand): Boolean =
            !(type isPossiblySubTypeOf other.type) && !(other.type isPossiblySubTypeOf type)

        companion object {
            private val BUILTIN_CLASS_IDS: Set<ClassId> = buildSet {
                addAll(StandardClassIds.primitiveTypes)
                addAll(StandardClassIds.unsignedTypes)
                add(StandardClassIds.String)
            }

            /**
             * Gives `null` when a bound is not a class type, for example, an error type.
             */
            context(_: KaSession)
            fun of(type: KaType): EqualityOperand? {
                val bounds = mutableListOf<KaClassSymbol>()
                if (!collectUpperBoundClasses(type, bounds) || bounds.isEmpty()) return null
                // The compiler relates the operands without nullability.
                return EqualityOperand(if (type is KaClassType) type.withNullability(false) else type, bounds)
            }

            context(_: KaSession)
            private fun collectUpperBoundClasses(type: KaType, bounds: MutableList<KaClassSymbol>): Boolean = when (type) {
                is KaClassType -> type.expandedSymbol?.let(bounds::add) != null
                is KaTypeParameterType -> type.symbol.upperBounds.all { collectUpperBoundClasses(it, bounds) }
                is KaIntersectionType -> type.conjuncts.all { collectUpperBoundClasses(it, bounds) }
                is KaFlexibleType -> collectUpperBoundClasses(type.upperBound, bounds)
                is KaDefinitelyNotNullType -> collectUpperBoundClasses(type.original, bounds)
                else -> false
            }

            private fun KaClassSymbol.isFinalClass(): Boolean =
                this !is KaNamedClassSymbol || modality == KaSymbolModality.FINAL

            private fun KaClassSymbol.isStructural(): Boolean {
                val namedClass = this as? KaNamedClassSymbol ?: return false
                return namedClass.isInline || namedClass.isValue || namedClass.isData ||
                        classKind == KaClassKind.ENUM_CLASS || classKind == KaClassKind.ANNOTATION_CLASS
            }
        }
    }

    /**
     * Gives the fix only when one value class is the cause of the diagnostic.
     * With two different value classes, or with a primitive operand, the operation stays forbidden after the fix.
     */
    context(_: KaSession)
    private fun createRemoveValueModifierFix(vararg types: KaType): RemoveValueModifierFix? {
        if (types.any { it.classId in KaStandardTypeClassIds.PRIMITIVES }) return null
        val valueClasses = types.mapNotNullTo(LinkedHashSet()) { it.valueClassSymbol() }
        val valueClass = valueClasses.singleOrNull() ?: return null
        return createRemoveValueModifierFix(valueClass)
    }

    private fun KaType.valueClassSymbol(): KaNamedClassSymbol? =
        ((this as? KaClassType)?.symbol as? KaNamedClassSymbol)?.takeIf { it.isInline || it.isValue }

    /**
     * Removing the modifier keeps the code green only for a final value class in the project sources with no value supertype:
     * a value subclass cannot extend an identity class, and an identity class cannot extend a value class.
     */
    private fun createRemoveValueModifierFix(valueClass: KaNamedClassSymbol): RemoveValueModifierFix? {
        if (valueClass.modality != KaSymbolModality.FINAL) return null
        if (valueClass.isExpect || valueClass.isActual) return null
        if (valueClass.classKind != KaClassKind.CLASS && valueClass.classKind != KaClassKind.OBJECT) return null
        if (valueClass.superTypes.any { it.valueClassSymbol() != null }) return null
        val declaration = valueClass.psi as? KtClassOrObject ?: return null
        if (!declaration.canRefactorElement()) return null
        val modifier = when {
            declaration.hasModifier(KtTokens.VALUE_KEYWORD) -> KtTokens.VALUE_KEYWORD
            declaration.hasModifier(KtTokens.INLINE_KEYWORD) -> KtTokens.INLINE_KEYWORD
            else -> return null
        }
        return RemoveValueModifierFix(declaration, modifier)
    }

    private class ReplaceIdentityEqualityWithEqualityFix(
        element: KtBinaryExpression,
        private val equalityOperator: String,
    ) : KotlinPsiUpdateModCommandAction.ElementContextless<KtBinaryExpression>(element) {

        override fun getFamilyName(): @IntentionFamilyName String =
            KotlinBundle.message("replace.identity.equality.with.equality")

        override fun getActionPresentation(context: ActionContext, element: KtBinaryExpression): Presentation =
            Presentation.of(KotlinBundle.message("replace.0.with.1", element.operationReference.text, equalityOperator))
                .withPriority(PriorityAction.Priority.HIGH)

        override fun invoke(context: ActionContext, element: KtBinaryExpression, updater: ModPsiUpdater) {
            element.operationReference.replace(KtPsiFactory(element.project).createOperationName(equalityOperator))
        }
    }

    /**
     * Removes the `value` modifier, or the deprecated `inline` modifier, and the `@JvmInline` annotation from a class.
     */
    private class RemoveValueModifierFix(
        element: KtClassOrObject,
        modifier: KtModifierKeywordToken,
    ) : RemoveModifierFixBase(element, modifier, isRedundant = false) {

        override fun invoke(context: ActionContext, element: KtModifierListOwner, updater: ModPsiUpdater) {
            KotlinPsiHeuristics.findAnnotation(element, StandardKotlinNames.Jvm.JvmInline)?.deleteJvmInlineAnnotation()
            super.invoke(context, element, updater)
        }
    }
}
