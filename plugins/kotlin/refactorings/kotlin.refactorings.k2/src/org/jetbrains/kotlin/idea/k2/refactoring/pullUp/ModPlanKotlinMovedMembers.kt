// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pullUp

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMember
import org.jetbrains.kotlin.asJava.getRepresentativeLightMethod
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty

/**
 * The members that the listeners of the Kotlin pull up hear about after the write, as `K2PullUpHelper` tells them: the light member of
 * each moved function, property and class, found again in the target class. The light member of the source is gone after the write, so
 * [createKeys] describes each member before the write, and [findMembers] finds it after the write.
 *
 * For example, the function `foo(x: Int)` of `Child` goes to `Base`. Its key is the kind, the name `foo` and one parameter. After the
 * write, `findMembers(Base, keys)` gives the light method of `foo` in `Base`.
 */
internal object ModPlanKotlinMovedMembers {
    /** @param parameterCount the number of the parameters of a function, and -1 for the other kinds */
    data class Key(val isClass: Boolean, val isFunction: Boolean, val name: String, val parameterCount: Int)

    /**
     * A super type entry only joins the super type list, and a constructor parameter has no light member of its own:
     * neither is told about.
     */
    fun createKeys(infos: List<KotlinMemberInfo>): List<Key> = infos.mapNotNull { info ->
        when (val member = info.member) {
            is KtNamedFunction -> member.name?.let {
                Key(isClass = false, isFunction = true, name = it, parameterCount = member.valueParameters.size)
            }
            is KtProperty -> member.name?.let { Key(isClass = false, isFunction = false, name = it, parameterCount = -1) }
            is KtParameter -> member.name?.let { Key(isClass = false, isFunction = false, name = it, parameterCount = -1) }
            is KtClassOrObject -> member.name?.let { Key(isClass = true, isFunction = false, name = it, parameterCount = -1) }
            else -> null
        }
    }

    /** @return the light members of [targetClass] that [keys] describe, after the write; the members that are not found are left out */
    fun findMembers(targetClass: PsiElement?, keys: List<Key>): List<PsiMember> {
        val target = targetClass as? KtClass ?: return emptyList()
        return keys.mapNotNull { key ->
            when (val declaration = findDeclaration(target, key)) {
                is KtNamedFunction, is KtProperty -> declaration.getRepresentativeLightMethod()
                is KtClassOrObject -> declaration.toLightClass()
                else -> null
            }
        }
    }

    private fun findDeclaration(target: KtClass, key: Key): KtNamedDeclaration? {
        // A moved member can be in three places of the target:
        // 1. the body: `fun foo(n: Int)` of `class B` is in `interface T`;
        // 2. the companion: `fun foo(n: Int)` of the companion of `B` is in the companion of `T`;
        // 3. the primary constructor: `val s: String` of `class B(val s: String)` is in
        //    `open class A(n: Int, val s: String)`.
        // The body comes first, so the key of the first `foo` finds the member of the body.
        val candidates = target.declarations + target.companionObjects.flatMap { it.declarations } +
                         target.primaryConstructorParameters.filter { it.hasValOrVar() }
        return candidates.filterIsInstance<KtNamedDeclaration>().firstOrNull { declaration ->
            declaration.name == key.name && when (declaration) {
                is KtClassOrObject -> key.isClass
                is KtNamedFunction -> key.isFunction && declaration.valueParameters.size == key.parameterCount
                else -> !key.isClass && !key.isFunction
            }
        }
    }
}
