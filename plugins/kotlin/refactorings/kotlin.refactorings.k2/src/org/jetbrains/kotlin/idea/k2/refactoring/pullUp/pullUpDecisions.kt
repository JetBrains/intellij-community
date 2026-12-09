// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pullUp

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.allOverriddenSymbols
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.idea.base.psi.addModifierKeyword
import org.jetbrains.kotlin.idea.base.psi.removeModifierKeyword
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.idea.refactoring.pullUp.mustBeAbstractInInterface
import org.jetbrains.kotlin.idea.refactoring.pullUp.willBeUsedInSourceClass
import org.jetbrains.kotlin.idea.refactoring.removeOverrideModifier
import org.jetbrains.kotlin.lexer.KtModifierKeywordToken
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.startOffset
import org.jetbrains.kotlin.psi.psiUtil.visibilityModifierTypeOrDefault

// The decisions of the Kotlin pull up that `K2PullUpHelper` and the ModPlan analysis take in the same way.
// The helper applies a decision at once. The analysis keeps it for the write of the edit.

/**
 * One change of the visibility. It holds the place of the declaration and no PSI, so it applies to the physical member and to a copy.
 *
 * @param declarationIndex the place of the declaration in [findDeclarations] of the member
 */
internal data class KotlinVisibilityChange(
    val declarationIndex: Int,
    val currentModifier: KtModifierKeywordToken,
    val newModifier: KtModifierKeywordToken,
)

/** @return [member] and the declarations in it, in the order of the text */
internal fun findDeclarations(member: KtNamedDeclaration): List<KtNamedDeclaration> =
    listOf(member) + member.collectDescendantsOfType<KtNamedDeclaration>()

/**
 * The changes of the visibility that the pull up of [member] makes: a private member, and the private declarations in it that the source
 * class still uses, become `protected`, or `public` in an interface. The search for the usages in the source class is the only part that
 * needs the analysis.
 *
 * For example, `private fun foo() {}` of `class B : A()` moves to `A`. If `B` calls `foo()`, the change is `private` to `protected`. If
 * nothing in `B` calls it, there is no change.
 *
 * A function that moves to a Java class keeps its body in the source as an `override`, so its usages count. For example,
 * `private val p = 1` and `fun f() = p` move from `B` to the Java class `A`: `p` becomes `protected`, because `B.f()` still reads it.
 */
internal fun findVisibilityChanges(
    member: KtNamedDeclaration,
    isToAbstract: Boolean,
    sourceClass: KtClassOrObject,
    data: K2PullUpData,
): List<KotlinVisibilityChange> {
    val modifiersToLift = if (data.isInterfaceTarget) {
        MODIFIERS_TO_LIFT_IN_INTERFACE
    } else {
        MODIFIERS_TO_LIFT_IN_SUPERCLASS
    }
    if (member.visibilityModifierTypeOrDefault() !in modifiersToLift) return emptyList()
    val declarations = findDeclarations(member)
    val changes = ArrayList<KotlinVisibilityChange>()
    val membersLeavingSource = if (data.targetClass is KtClass) {
        data.membersToMove
    } else {
        data.membersToMove.filter { it !is KtNamedFunction }
    }
    fun lift(declaration: KtNamedDeclaration, ignoreUsages: Boolean) {
        val newModifier = if (data.isInterfaceTarget) {
            KtTokens.PUBLIC_KEYWORD
        } else {
            KtTokens.PROTECTED_KEYWORD
        }
        val currentModifier = declaration.visibilityModifierTypeOrDefault()
        if (currentModifier !in modifiersToLift) return
        if (ignoreUsages || willBeUsedInSourceClass(declaration, sourceClass, membersLeavingSource)) {
            changes += KotlinVisibilityChange(declarations.indexOf(declaration), currentModifier, newModifier)
        }
    }
    // The walk covers the member, and for a class the declarations in it. A member that becomes abstract is lifted with no search,
    // because the source keeps an `override` of it. Another declaration is lifted only if the source still uses it.
    // For example:
    //   private fun privateFun() = 0        // in class Foo : I, used by `refer()`
    //   fun privateFun() = 0                // in interface I, now public
    member.accept(object : KtVisitorVoid() {
        override fun visitNamedDeclaration(declaration: KtNamedDeclaration) {
            when (declaration) {
                is KtClass -> {
                    lift(declaration, false)
                    declaration.declarations.forEach { it.accept(this) }
                }

                is KtNamedFunction, is KtProperty -> lift(declaration, declaration == member && isToAbstract)
            }
        }
    })
    return changes
}

/** Applies [changes] of [findVisibilityChanges] to [member] or to a copy of it. [removesPublic] is true for an interface target. */
internal fun applyVisibilityChanges(member: KtNamedDeclaration, removesPublic: Boolean, changes: List<KotlinVisibilityChange>) {
    if (removesPublic) {
        member.removeModifierKeyword(KtTokens.PUBLIC_KEYWORD)
    }
    val declarations = findDeclarations(member)
    for (change in changes) {
        val declaration = declarations[change.declarationIndex]
        if (change.newModifier != KtTokens.PUBLIC_KEYWORD) {
            declaration.addModifierKeyword(change.newModifier)
        } else {
            declaration.removeModifierKeyword(change.currentModifier)
        }
    }
}

/**
 * Drops `override` from [targetMember], the member that moves, where the member of the target class does not override anything.
 *
 * For example, `fun foo(s: String, x: X)` of `class B<X>: A<String, X>()` overrides the abstract
 * `foo(t: String, u: U)` of `A`. That member is the clashing one: the moved `fun foo(s: String, x: U)` replaces it in `A`, with no
 * `override`.
 *
 * @return the member of the target class that [sourceMember] clashes with, or null
 */
context(session: KaSession)
internal fun fixOverrideAndGetClashingSuper(
    data: K2PullUpData,
    sourceMember: KtCallableDeclaration,
    targetMember: KtCallableDeclaration,
): KtCallableDeclaration? {
    val callableSymbol = sourceMember.symbol as KaCallableSymbol

    if (callableSymbol.allOverriddenSymbols.none()) {
        targetMember.removeOverrideModifier()
        return null
    }

    val clashingSuperSymbol = getClashingMemberInTargetClass(data, callableSymbol) ?: return null
    if (clashingSuperSymbol.allOverriddenSymbols.none()) {
        targetMember.removeOverrideModifier()
    }
    return clashingSuperSymbol.psi as? KtCallableDeclaration
}

/**
 * @return whether the member becomes abstract in the target: the user asked for it, or a property with state goes to an interface.
 * For example, in an interface `val x = 1` becomes `val x: Int`, and `val y: Int get() = 2` keeps its getter.
 */
internal fun isMovedToAbstract(isToAbstract: Boolean, member: KtCallableDeclaration, data: K2PullUpData): Boolean = when {
    isToAbstract -> true
    !data.isInterfaceTarget -> false
    member is KtProperty -> member.mustBeAbstractInInterface()
    else -> false
}

/** @return the data of a pull up of [infos], with the members in the order of the text */
internal fun createPullUpData(
    sourceClass: KtClassOrObject,
    targetClass: PsiNamedElement,
    infos: List<KotlinMemberInfo>,
): K2PullUpData =
    K2PullUpData(
        sourceClass,
        targetClass,
        infos.mapNotNull { it.member as? KtNamedDeclaration }.sortedBy { it.startOffset },
    )

/**
 * The places of the physical elements that the write changes. The analysis puts an element in once and the write finds it by the index.
 */
internal class ElementIndex {
    val elements = ArrayList<PsiElement>()

    fun add(element: PsiElement): Int {
        val index = elements.indexOf(element)
        if (index >= 0) return index
        elements.add(element)
        return elements.size - 1
    }
}
