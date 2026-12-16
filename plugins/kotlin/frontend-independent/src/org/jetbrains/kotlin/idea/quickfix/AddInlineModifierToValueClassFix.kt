// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.quickfix

import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.psi.util.PsiTreeUtil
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
 */
@ApiStatus.Internal
class AddInlineModifierToValueClassFix(
    element: KtClass,
    private val replaceJvmInline: Boolean,
) : AddModifierFix(element, KtTokens.INLINE_KEYWORD) {

    override fun invoke(context: ActionContext, element: KtModifierListOwner, updater: ModPsiUpdater) {
        val klass = element as? KtClass ?: return
        val original = PsiTreeUtil.findSameElementInCopy(klass, context.file())
        val classes = withExpectedActuals(original)
            .filterIsInstance<KtClass>()
            .filter { it == original || it.canBecomeInlineValueClass(replaceJvmInline) }
            .map(updater::getWritable)
        for (target in classes) {
            target.findJvmInlineAnnotation()?.deleteJvmInlineAnnotation()
            target.addModifierKeyword(KtTokens.INLINE_KEYWORD)
        }
    }
}
