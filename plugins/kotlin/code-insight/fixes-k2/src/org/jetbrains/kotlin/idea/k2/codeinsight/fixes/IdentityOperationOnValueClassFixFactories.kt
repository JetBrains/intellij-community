// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.fixes

import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.Presentation
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaStandardTypeClassIds
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.isSubtypeOf
import org.jetbrains.kotlin.analysis.api.types.withNullability
import org.jetbrains.kotlin.idea.base.psi.KotlinPsiHeuristics
import org.jetbrains.kotlin.idea.base.psi.removeModifierKeyword
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.intentions.KotlinPsiUpdateModCommandAction
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixFactory
import org.jetbrains.kotlin.idea.codeinsight.utils.StandardKotlinNames
import org.jetbrains.kotlin.idea.quickfix.RemoveModifierFixBase
import org.jetbrains.kotlin.idea.refactoring.canRefactorElement
import org.jetbrains.kotlin.lexer.KtModifierKeywordToken
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtElement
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
            listOfNotNull(createMakeNotValueFix(diagnostic.valueClassOrPrimitive))
        }

    val synchronizedBlockOnValueClassOrPrimitiveWarningFactory =
        KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.SynchronizedBlockOnValueClassOrPrimitiveWarning ->
            listOfNotNull(createMakeNotValueFix(diagnostic.valueClassOrPrimitive))
        }

    val identitySensitiveOperationsWithValueTypeFactory =
        KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.IdentitySensitiveOperationsWithValueType ->
            listOfNotNull(createMakeNotValueFix(diagnostic.type))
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
            if (areComparableByEquality(leftType, rightType)) {
                add(ReplaceIdentityEqualityWithEqualityFix(binaryExpression, equalityOperator))
            }
            createMakeNotValueFix(leftType, rightType)?.let(::add)
        }
    }

    /**
     * `==` is also not applicable to two unrelated class types, for example, two different final value classes.
     */
    context(_: KaSession)
    private fun areComparableByEquality(leftType: KaType, rightType: KaType): Boolean {
        val left = leftType.withNullability(true)
        val right = rightType.withNullability(true)
        if (left !is KaClassType || right !is KaClassType) return true
        return left.isSubtypeOf(right) || right.isSubtypeOf(left)
    }

    /**
     * Gives the fix only when one value class is the cause of the diagnostic.
     * With two different value classes, or with a primitive operand, the operation stays forbidden after the fix.
     */
    context(_: KaSession)
    private fun createMakeNotValueFix(vararg types: KaType): MakeNotValueFix? {
        if (types.any { it.classId in KaStandardTypeClassIds.PRIMITIVES }) return null
        val valueClasses = types.mapNotNullTo(LinkedHashSet()) { it.valueClassSymbol() }
        val valueClass = valueClasses.singleOrNull() ?: return null
        return createMakeNotValueFix(valueClass)
    }

    context(_: KaSession)
    private fun KaType.valueClassSymbol(): KaNamedClassSymbol? =
        ((this as? KaClassType)?.symbol as? KaNamedClassSymbol)?.takeIf { it.isInline || it.isValue }

    /**
     * Removing the modifier keeps the code green only for a final value class in the project sources with no value supertype:
     * a value subclass cannot extend an identity class, and an identity class cannot extend a value class.
     */
    context(_: KaSession)
    private fun createMakeNotValueFix(valueClass: KaNamedClassSymbol): MakeNotValueFix? {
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
        return MakeNotValueFix(declaration, modifier)
    }

    private class ReplaceIdentityEqualityWithEqualityFix(
        element: KtBinaryExpression,
        private val equalityOperator: String,
    ) : KotlinPsiUpdateModCommandAction.ElementContextless<KtBinaryExpression>(element) {

        override fun getFamilyName(): @IntentionFamilyName String =
            KotlinBundle.message("replace.identity.equality.with.equality")

        override fun getActionPresentation(context: ActionContext, element: KtBinaryExpression): Presentation =
            Presentation.of(KotlinBundle.message("replace.0.with.1", element.operationReference.text, equalityOperator))

        override fun invoke(context: ActionContext, element: KtBinaryExpression, updater: ModPsiUpdater) {
            element.operationReference.replace(KtPsiFactory(element.project).createOperationName(equalityOperator))
        }
    }

    /**
     * Removes the `value` modifier, or the deprecated `inline` modifier, and the `@JvmInline` annotation from a class.
     */
    private class MakeNotValueFix(
        element: KtClassOrObject,
        private val modifier: KtModifierKeywordToken,
    ) : KotlinPsiUpdateModCommandAction.ElementContextless<KtClassOrObject>(element) {

        override fun getFamilyName(): @IntentionFamilyName String = KotlinBundle.message("make.class.not.value")

        override fun getActionPresentation(context: ActionContext, element: KtClassOrObject): Presentation? {
            if (!element.hasModifier(modifier)) return null
            return Presentation.of(
                KotlinBundle.message("make.0.not.1", RemoveModifierFixBase.getElementName(element), modifier.value)
            )
        }

        override fun invoke(context: ActionContext, element: KtClassOrObject, updater: ModPsiUpdater) {
            KotlinPsiHeuristics.findAnnotation(element, StandardKotlinNames.Jvm.JvmInline)?.delete()
            element.removeModifierKeyword(modifier)
        }
    }
}
