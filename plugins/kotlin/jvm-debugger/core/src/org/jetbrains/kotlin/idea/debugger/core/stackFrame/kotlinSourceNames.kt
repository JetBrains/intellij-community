// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.core.stackFrame

import com.intellij.debugger.DebuggerContext
import com.intellij.debugger.impl.DebuggerContextImpl
import com.intellij.debugger.ui.impl.watch.DebuggerTreeNodeExpression
import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiNameHelper
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.lexer.KtKeywordToken
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtFile

/**
 * True when Java rejects [name] (`default`, `my value`) or it is a Kotlin hard keyword (`when`).
 * `_state$volatile` stays on the platform path, where the converter maps it.
 */
internal fun needsKotlinSourceName(name: String, project: Project): Boolean =
    !PsiNameHelper.getInstance(project).isIdentifier(name) || KtTokens.KEYWORDS.types.any { (it as KtKeywordToken).value == name }

internal fun isKotlinContext(context: DebuggerContext?): Boolean =
    (context as? DebuggerContextImpl)?.sourcePosition?.file is KtFile

/**
 * The watch root placeholder for Kotlin text that Java cannot parse, such as `obj.default`.
 * Children build on it, and `KotlinEvaluationExpressionConverter` puts [kotlinText] back.
 */
internal fun kotlinTreeRoot(kotlinText: String, project: Project, imports: Set<String>?): PsiExpression {
    val root = JavaPsiFacade.getElementFactory(project).createExpressionFromText(DebuggerTreeNodeExpression.WATCH_ROOT_NAME, null)
    root.putUserData(DebuggerTreeNodeExpression.WATCH_ROOT_KEY, DebuggerTreeNodeExpression.WatchRoot(kotlinText, KotlinLanguage.INSTANCE))
    if (imports != null) {
        root.putUserData(DebuggerTreeNodeExpression.ADDITIONAL_IMPORTS_KEY, HashSet(imports))
    }
    return root
}
