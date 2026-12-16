// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeinsight.utils

import org.jetbrains.kotlin.idea.base.psi.KotlinPsiHeuristics
import org.jetbrains.kotlin.idea.base.psi.deleteAnnotationEntry
import org.jetbrains.kotlin.kdoc.psi.impl.KDocName
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * Whether this class is a single-field `value class` without `inline`.
 * A class with `@JvmInline` counts only with [withJvmInline].
 */
fun KtClass.canBecomeInlineValueClass(withJvmInline: Boolean): Boolean {
    if (!isValue() || isInline() || isInterface()) return false
    if (primaryConstructorParameters.size != 1) return false
    return withJvmInline || findJvmInlineAnnotation() == null
}

fun KtClass.findJvmInlineAnnotation(): KtAnnotationEntry? =
    KotlinPsiHeuristics.findAnnotation(this, StandardKotlinNames.Jvm.JvmInline)

/**
 * Deletes this `@JvmInline` annotation entry.
 * Then deletes each `import kotlin.jvm.JvmInline` of the file that no other code of the file uses.
 */
fun KtAnnotationEntry.deleteJvmInlineAnnotation() {
    val file = containingKtFile
    deleteAnnotationEntry()
    file.deleteUnusedJvmInlineImports()
}

private fun KtFile.deleteUnusedJvmInlineImports() {
    val imports = importDirectives.filter { !it.isAllUnder && it.importedFqName == StandardKotlinNames.Jvm.JvmInline }
    for (import in imports) {
        val name = import.aliasName ?: StandardKotlinNames.Jvm.JvmInline.shortName().asString()
        val isUsed = anyDescendantOfType<KtNameReferenceExpression> { reference ->
            reference.getReferencedName() == name && reference.getStrictParentOfType<KtImportDirective>() == null
        } || anyDescendantOfType<KDocName> { it.lastChild?.text == name }
        if (!isUsed) import.delete()
    }
}
