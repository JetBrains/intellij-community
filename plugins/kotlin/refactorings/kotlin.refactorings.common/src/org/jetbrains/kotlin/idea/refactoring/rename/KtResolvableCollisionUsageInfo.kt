// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.refactoring.rename

import com.intellij.psi.PsiElement
import com.intellij.refactoring.modplan.ModPlanEdit
import com.intellij.refactoring.modplan.rename.ModPlanWritableUsageInfo
import com.intellij.refactoring.rename.ResolvableCollisionUsageInfo
import org.jetbrains.kotlin.idea.base.psi.replaced
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtSimpleNameExpression

/**
 * A collision that the rename resolves by changing the usage itself: [apply] writes it after the rename, as the legacy rename does. It has
 * no reference, so the write of the references does not touch it.
 *
 * For example, the function `alpha` is renamed to `Helper`, and the class `Helper` is in scope: the call `Helper(1)` of the class would
 * reach the function, so it is replaced by `Outer.Helper(1)`, see [UsageInfoWithReplacement].
 */
abstract class KtResolvableCollisionUsageInfo(
    element: PsiElement,
    referencedElement: PsiElement
) : ResolvableCollisionUsageInfo(element, referencedElement) {
    // To prevent simple rename via PsiReference
    override fun getReference() = null

    abstract fun apply()
}

/**
 * A usage that [replacement] replaces: the new name would reach another declaration, so the usage is qualified.
 * ```
 * class Outer {
 *     class Helper(val x: Int)
 *     class Inner {
 *         fun alpha(x: Int) {}                   // rename alpha to Helper
 *         fun use(): Int = Helper(1).x           // after: Outer.Helper(1).x
 *     }
 * }
 * ```
 */
class UsageInfoWithReplacement(
    element: PsiElement,
    referencedElement: PsiElement,
    private val replacement: KtElement
) : KtResolvableCollisionUsageInfo(element, referencedElement), ModPlanWritableUsageInfo {
    override fun apply() {
        element?.let { replace(it) }
    }

    /**
     * The edit of [apply], with the replacement that the analysis made. The base analysis adds it after the edits of the references.
     * For example, the call `Helper(1)` becomes `Outer.Helper(1)`.
     */
    override fun asModPlanEdits(newName: String, renamed: Map<PsiElement, String>): List<ModPlanEdit>? =
        element?.let { listOf(ModPlanEdit.update(it) { copy -> replace(copy) }) }

    private fun replace(element: PsiElement) {
        val toBeReplaced = (element.parent as? KtCallableReferenceExpression)?.takeIf {
            // ::element -> this::newElement
            replacement is KtCallableReferenceExpression
        } ?: element
        toBeReplaced.replaced(replacement).let {
            KotlinRenameRefactoringSupport.getInstance().shortenReferencesLater(it)
        }
    }
}

/**
 * A reference to a class that gets the qualified name [newFqName]: its short new name would reach another class of the file.
 * ```
 * package ref
 * import lib.LibType
 * class CustomType {}                                                   // rename CustomType to LibType
 * class Referrer1 { fun method(p1a: CustomType, p1b: String) {} }       // after: p1a: ref.LibType
 * class Referrer2 { fun method(p2a: CustomType, p2b: LibType) {} }      // after: p2a: ref.LibType, p2b stays lib.LibType
 * ```
 */
class UsageInfoWithFqNameReplacement(
    element: KtSimpleNameExpression,
    referencedElement: PsiElement,
    private val newFqName: FqName
) : KtResolvableCollisionUsageInfo(element, referencedElement), ModPlanWritableUsageInfo {
    override fun apply() {
        (element as? KtSimpleNameExpression)?.mainReference?.bindToFqName(newFqName)
    }

    /**
     * The edit of [apply]: the reference gets the new qualified name of the renamed declaration, which the analysis knows. A usage that is
     * not a simple name gives null, and the base analysis reports a broken conflict.
     */
    override fun asModPlanEdits(newName: String, renamed: Map<PsiElement, String>): List<ModPlanEdit>? {
        val expression = element as? KtSimpleNameExpression ?: return null
        return listOf(ModPlanEdit.update(expression) { copy -> copy.mainReference.bindToFqName(newFqName) })
    }
}
