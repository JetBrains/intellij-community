// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.j2k.conversions

import com.intellij.psi.PsiMember
import com.intellij.psi.javadoc.PsiDocComment
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.PsiUtil
import org.jetbrains.kotlin.j2k.ConverterContext
import org.jetbrains.kotlin.j2k.OriginalJavaSemanticResolver
import org.jetbrains.kotlin.j2k.RecursiveConversion
import org.jetbrains.kotlin.j2k.isLocalClass
import org.jetbrains.kotlin.j2k.psi
import org.jetbrains.kotlin.j2k.toJk
import org.jetbrains.kotlin.j2k.tree.JKClass
import org.jetbrains.kotlin.j2k.tree.JKClass.ClassKind.ANNOTATION
import org.jetbrains.kotlin.j2k.tree.JKClass.ClassKind.ENUM
import org.jetbrains.kotlin.j2k.tree.JKClass.ClassKind.INTERFACE
import org.jetbrains.kotlin.j2k.tree.JKConstructor
import org.jetbrains.kotlin.j2k.tree.JKField
import org.jetbrains.kotlin.j2k.tree.JKMethod
import org.jetbrains.kotlin.j2k.tree.JKModalityOwner
import org.jetbrains.kotlin.j2k.tree.JKTreeElement
import org.jetbrains.kotlin.j2k.tree.JKVisibilityOwner
import org.jetbrains.kotlin.j2k.tree.Visibility.INTERNAL
import org.jetbrains.kotlin.j2k.tree.Visibility.PRIVATE
import org.jetbrains.kotlin.j2k.tree.Visibility.PUBLIC
import org.jetbrains.kotlin.j2k.tree.parentOfType
import org.jetbrains.kotlin.j2k.tree.visibility
import org.jetbrains.kotlin.j2k.visibility

class InternalDeclarationConversion(context: ConverterContext) : RecursiveConversion(context) {
    override fun applyToElement(element: JKTreeElement): JKTreeElement {
        if (element !is JKVisibilityOwner || element !is JKModalityOwner) return recurse(element)
        if (element.visibility == PRIVATE && isUsedOutsideNestedClass(element.psi<PsiMember>())) {
            element.visibility = if (element.parentOfType<JKClass>()?.classKind == INTERFACE) PUBLIC else INTERNAL
            return recurse(element)
        }
        if (element.visibility != INTERNAL) return recurse(element)

        val containingClass: JKClass? = element.parentOfType<JKClass>()
        val psiContainingClass = element.psi<PsiMember>()?.containingClass
        val containingClassKind = containingClass?.classKind ?: psiContainingClass?.classKind?.toJk()

        val containingClassVisibility = containingClass?.visibility
            ?: psiContainingClass
                ?.visibility(context.converter.referenceSearcher, OriginalJavaSemanticResolver(), assignNonCodeElements = null)
                ?.visibility

        val defaultVisibility = when {
            context.converter.settings.publicByDefault -> PUBLIC

            containingClass == null && psiContainingClass != null -> {
                // indicates we are changing the context of the element in JKTree and should default to public
                PUBLIC
            }

            else -> INTERNAL
        }

        element.visibility = when {
            containingClassKind == INTERFACE || containingClassKind == ANNOTATION ->
                PUBLIC

            containingClassKind == ENUM && element is JKConstructor ->
                PRIVATE

            element is JKClass && element.isLocalClass() ->
                PUBLIC

            element is JKConstructor && containingClassVisibility != INTERNAL ->
                defaultVisibility

            element is JKField || element is JKMethod ->
                PUBLIC

            else -> defaultVisibility
        }

        return recurse(element)
    }

    // Kotlin hides a private member of a nested class from the rest of the top-level class
    private fun isUsedOutsideNestedClass(psiMember: PsiMember?): Boolean {
        val member = OriginalJavaSemanticResolver().originalElementOrSelf(psiMember ?: return false)
        val nestedClass = member.containingClass ?: return false
        val topLevelClass = PsiUtil.getTopLevelClass(nestedClass)
        if (topLevelClass == null || topLevelClass == nestedClass) return false
        return context.converter.referenceSearcher.findLocalUsages(member, topLevelClass).any {
            val element = it.element
            !PsiTreeUtil.isAncestor(nestedClass, element, true) && PsiTreeUtil.getParentOfType(element, PsiDocComment::class.java) == null
        }
    }
}