// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.quickfix

import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.idea.base.psi.addModifierKeyword
import org.jetbrains.kotlin.idea.codeinsight.utils.canBecomeInlineValueClass
import org.jetbrains.kotlin.idea.codeinsight.utils.deleteJvmInlineAnnotation
import org.jetbrains.kotlin.idea.codeinsight.utils.findJvmInlineAnnotation
import org.jetbrains.kotlin.idea.search.ExpectActualUtils.withExpectedActuals
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtModifierListOwner

/**
 * Adds the `inline` modifier to a single-field `value class`, and replaces its `@JvmInline` annotation.
 * It also changes the linked `expect` and `actual` classes that are inline in the same way.
 * A `@JvmInline` linked class counts only with [replaceJvmInline].
 *
 * The compiler quick fix and the fix of the migration inspection share this class.
 * Then the editor shows them as one item.
 *
 * [create] finds the linked classes, because the inspection results view calls [invoke] on the EDT, where analysis is not allowed.
 */
@ApiStatus.Internal
class AddInlineModifierToValueClassFix private constructor(
    element: KtClass,
    private val replaceJvmInline: Boolean,
    private val linkedClasses: List<SmartPsiElementPointer<KtClass>>,
) : AddModifierFix(element, KtTokens.INLINE_KEYWORD) {

    override fun invoke(context: ActionContext, element: KtModifierListOwner, updater: ModPsiUpdater) {
        val klass = element as? KtClass ?: return
        val linked = linkedClasses
            .mapNotNull { it.element }
            .filter { it.canBecomeInlineValueClass(replaceJvmInline) }
            .map(updater::getWritable)
        for (target in (listOf(klass) + linked).distinct()) {
            if (target.isInline()) continue
            target.findJvmInlineAnnotation()?.deleteJvmInlineAnnotation()
            target.addModifierKeyword(KtTokens.INLINE_KEYWORD)
        }
    }

    companion object {
        /**
         * Finds the linked `expect` and `actual` classes of [element].
         * Call it in a background read action.
         */
        fun create(element: KtClass, replaceJvmInline: Boolean): AddInlineModifierToValueClassFix {
            val linkedClasses = withExpectedActuals(element)
                .filterIsInstance<KtClass>()
                .filter { it != element && it.canBecomeInlineValueClass(replaceJvmInline) }
                .map { it.createSmartPointer() }
            return AddInlineModifierToValueClassFix(element, replaceJvmInline, linkedClasses)
        }
    }
}
