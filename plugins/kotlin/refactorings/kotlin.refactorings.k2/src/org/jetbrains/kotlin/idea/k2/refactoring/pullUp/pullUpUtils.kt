// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pullUp

import com.intellij.psi.PsiClass
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.javaInterop.asPsiClass
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.classSymbol
import org.jetbrains.kotlin.analysis.api.symbols.isDirectSubClassOf
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaStandardTypeClassIds
import org.jetbrains.kotlin.analysis.api.types.KaSubstitutor
import org.jetbrains.kotlin.analysis.api.types.builtinTypes
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.idea.base.analysis.api.utils.allowAnalysisFromWriteActionInEdt
import org.jetbrains.kotlin.idea.base.psi.addModifierKeyword
import org.jetbrains.kotlin.idea.base.psi.removeModifierKeyword
import org.jetbrains.kotlin.idea.refactoring.deleteWithCompanion
import org.jetbrains.kotlin.idea.refactoring.isAbstract
import org.jetbrains.kotlin.idea.refactoring.rename.dropDefaultValue
import org.jetbrains.kotlin.idea.util.withQualifiedNames
import org.jetbrains.kotlin.lexer.KtModifierKeywordToken
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtSuperTypeListEntry

context(session: KaSession)
internal fun createSuperTypeEntryForAddition(
    delegator: KtSuperTypeListEntry,
    targetClass: KtClassOrObject,
    substitutor: KaSubstitutor,
): KtSuperTypeListEntry? {
    val referencedType = delegator.typeReference?.type ?: return null
    val referencedClass = referencedType.expandedSymbol ?: return null

    val targetClassSymbol = targetClass.symbol as? KaClassSymbol ?: return null
    if (targetClassSymbol == referencedClass || targetClassSymbol.isDirectSubClassOf(referencedClass)) return null

    val typeInTargetClass = substitutor.substitute(referencedType)
    if (typeInTargetClass is KaErrorType) return null

    val renderedType = KaRenderer.withQualifiedNames.renderToString(typeInTargetClass)
    return KtPsiFactory(targetClass.project).createSuperTypeEntry(renderedType)
}

context(session: KaSession)
internal fun computeAndRenderReturnType(
    originalCallableSymbol: KaCallableSymbol,
    copiedDeclaration: KtCallableDeclaration,
    substitutor: KaSubstitutor,
): String? {
    if (copiedDeclaration.typeReference != null) return null

    var returnType = originalCallableSymbol.returnType
    if (returnType is KaErrorType) {
        returnType = builtinTypes.nullableAny
    } else {
        returnType = substitutor.substitute(returnType)
    }
    return if (copiedDeclaration is KtProperty || returnType.classId != KaStandardTypeClassIds.UNIT) {
        KaRenderer.withQualifiedNames.renderToString(returnType)
    } else {
        null
    }
}

internal fun makeAbstract(
    member: KtCallableDeclaration,
    targetClass: KtClass,
) {
    if (!targetClass.isInterface()) {
        member.addModifierKeyword(KtTokens.ABSTRACT_KEYWORD)
    }

    val deleteFrom = when (member) {
        is KtProperty -> {
            member.equalsToken ?: member.delegate ?: member.accessors.firstOrNull()
        }

        is KtNamedFunction -> {
            member.equalsToken ?: member.bodyExpression
        }

        else -> null
    }

    if (deleteFrom != null) {
        member.deleteChildRange(deleteFrom, member.lastChild)
    }
}

/**
 * The Java class of a Kotlin class, in place of the deprecated `toLightClass` (KT-85385). Call it on PSI that the run did not change yet.
 *
 * @return null for a class of a script or of a module that is not JVM
 */
internal fun KtClassOrObject.findPsiClass(): PsiClass? = allowAnalysisFromWriteActionInEdt(this) { classSymbol?.asPsiClass() }

internal fun removeOriginalMemberOrAddOverride(member: KtCallableDeclaration) {
    if (member.isAbstract()) {
        member.deleteWithCompanion()
    } else {
        member.addModifierKeyword(KtTokens.OVERRIDE_KEYWORD)
        KtTokens.VISIBILITY_MODIFIERS.types.forEach { member.removeModifierKeyword(it as KtModifierKeywordToken) }
        (member as? KtNamedFunction)?.valueParameters?.forEach { it.dropDefaultValue() }
    }
}
