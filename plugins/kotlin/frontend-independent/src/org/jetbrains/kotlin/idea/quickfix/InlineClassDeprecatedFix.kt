// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.quickfix

import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.Presentation
import org.jetbrains.kotlin.idea.base.psi.KotlinPsiHeuristics
import org.jetbrains.kotlin.idea.base.psi.addModifierKeyword
import org.jetbrains.kotlin.idea.base.psi.removeModifierKeyword
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.intentions.KotlinPsiUpdateModCommandAction
import org.jetbrains.kotlin.idea.codeinsight.utils.StandardKotlinNames
import org.jetbrains.kotlin.idea.codeinsight.utils.deleteJvmInlineAnnotation
import org.jetbrains.kotlin.idea.util.addAnnotation
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtModifierListOwner

/**
 * Replaces the deprecated `inline class` syntax with [target].
 */
class InlineClassDeprecatedFix(
    element: KtModifierListOwner,
    private val target: Target,
) : KotlinPsiUpdateModCommandAction.ElementContextless<KtModifierListOwner>(element) {

    /**
     * @property text the syntax that replaces `inline`, as the compiler names it in the diagnostic.
     */
    enum class Target(val text: String) {
        VALUE("value"),
        JVM_INLINE_VALUE("@JvmInline value"),
        INLINE_VALUE("inline value"),
    }

    override fun getActionPresentation(context: ActionContext, element: KtModifierListOwner): Presentation =
        Presentation.of(KotlinBundle.message("replace.with.0", target.text))

    override fun getFamilyName(): String = KotlinBundle.message("replace.modifier")

    override fun invoke(
        context: ActionContext,
        element: KtModifierListOwner,
        updater: ModPsiUpdater,
    ) {
        when (target) {
            Target.INLINE_VALUE -> {
                KotlinPsiHeuristics.findAnnotation(element, StandardKotlinNames.Jvm.JvmInline)?.deleteJvmInlineAnnotation()
                element.addModifierKeyword(KtTokens.VALUE_KEYWORD)
            }

            Target.VALUE, Target.JVM_INLINE_VALUE -> {
                element.removeModifierKeyword(KtTokens.INLINE_KEYWORD)
                element.addModifierKeyword(KtTokens.VALUE_KEYWORD)
                if (target == Target.JVM_INLINE_VALUE) {
                    element.addAnnotation(ClassId.topLevel(StandardKotlinNames.Jvm.JvmInline))
                }
            }
        }
    }
}
