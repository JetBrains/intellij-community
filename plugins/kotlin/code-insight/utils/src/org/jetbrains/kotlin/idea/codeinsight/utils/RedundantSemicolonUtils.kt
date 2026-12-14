// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeinsight.utils

import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.elementType
import com.intellij.psi.util.nextLeafs
import com.intellij.psi.util.prevLeafs
import org.jetbrains.kotlin.KtNodeTypes
import org.jetbrains.kotlin.idea.util.isLineBreak
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.lexer.KtModifierKeywordToken
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtCompanionBlock
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDoWhileExpression
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtImportList
import org.jetbrains.kotlin.psi.KtLoopExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtPackageDirective
import org.jetbrains.kotlin.psi.KtPrefixExpression
import org.jetbrains.kotlin.psi.KtTypeParameterList
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.psiUtil.getChildrenOfType
import org.jetbrains.kotlin.psi.psiUtil.getNextSiblingIgnoringWhitespaceAndComments
import org.jetbrains.kotlin.psi.psiUtil.getPrevSiblingIgnoringWhitespaceAndComments
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.nextLeaf
import org.jetbrains.kotlin.psi.psiUtil.parents
import org.jetbrains.kotlin.psi.psiUtil.prevLeaf
import org.jetbrains.kotlin.util.match

fun isRedundantSemicolon(semicolon: PsiElement): Boolean {
    val nextLeaf = semicolon.nextLeaf { it !is PsiWhiteSpace && it !is PsiComment || it.isLineBreak() }
    val isAtEndOfLine = nextLeaf == null || nextLeaf.isLineBreak()
    if (!isAtEndOfLine) {
        //when there is no imports parser generates empty import list with no spaces
        if (semicolon.parent is KtPackageDirective && (nextLeaf as? KtImportList)?.imports?.isEmpty() == true) {
            return true
        }
        if (semicolon.prevLeaf { it !is PsiWhiteSpace && it !is PsiComment || it.isLineBreak() } is PsiWhiteSpace &&
            !semicolon.isBeforeLeftBrace()
        ) {
            return true
        }
        return false
    }

    if (semicolon.prevLeaf()?.node?.elementType == KtNodeTypes.ELSE) return false

    if (semicolon.parent is KtEnumEntry) return false

    semicolon.parents.match(KtClassBody::class, last = KtClass::class)?.let { clazz ->
        if (clazz.isEnum() && clazz.getChildrenOfType<KtEnumEntry>().isEmpty()) {
            if (semicolon.prevLeaf {
                    it !is PsiWhiteSpace && it !is PsiComment && !it.isLineBreak()
                }?.node?.elementType == KtTokens.LBRACE &&
                clazz.declarations.isNotEmpty()
            ) {
                //first semicolon in enum with no entries, but with some declarations
                return false
            }
        }
    }

    (semicolon.prevLeaf()?.parent as? KtLoopExpression)?.let {
        if (it !is KtDoWhileExpression && it.body == null)
            return false
    }

    (semicolon.prevLeaf()?.parent as? KtIfExpression)?.also { ifExpression ->
        if (ifExpression.then == null)
            return false
    }

    if (nextLeaf.isBeforeLeftBrace()) {
        return false // case with statement starting with '{' and call on the previous line
    }

    return !isSemicolonRequired(semicolon)
}

private fun PsiElement?.isBeforeLeftBrace(): Boolean {
    return this?.nextLeaf {
        it !is PsiWhiteSpace && it !is PsiComment && it.getStrictParentOfType<KDoc>() == null &&
                it.getStrictParentOfType<KtAnnotationEntry>() == null
    }?.node?.elementType == KtTokens.LBRACE
}

private fun isSemicolonRequired(semicolon: PsiElement): Boolean {
    val prevSibling = semicolon.getPrevSiblingIgnoringWhitespaceAndComments()
    val nextSibling = semicolon.getNextSiblingIgnoringWhitespaceAndComments()

    if (prevSibling is KtObjectDeclaration && prevSibling.isCompanion() && prevSibling.nameIdentifier == null && prevSibling.body == null) {
        return true
    }

    if (prevSibling is KtClassOrObject && nextSibling is KtCompanionBlock && prevSibling.endsWithNameOrTypeParameters()) {
        // class Foo; companion { }
        return true
    }

    if (prevSibling is KtNameReferenceExpression && prevSibling.text in softModifierKeywords && nextSibling is KtDeclaration) {
        // enum; class Foo
        return true
    }

    if (prevSibling is KtClass &&
        prevSibling.isLocal &&
        semicolon.nextLeafs.firstOrNull { it !is PsiWhiteSpace && it !is PsiComment }.elementType == KtTokens.LPAR &&
        semicolon.prevLeafs.firstOrNull { it !is PsiWhiteSpace && it !is PsiComment }.elementType != KtTokens.RPAR
    ) return true

    if (nextSibling is KtPrefixExpression && nextSibling.operationToken == KtTokens.EXCL) {
        val typeElement = semicolon.prevLeaf()?.getStrictParentOfType<KtTypeReference>()?.typeElement
        if (typeElement != null) {
            return typeElement !is KtNullableType // trailing '?' fixes parsing
        }
    }

    return false
}

/**
 * Whether this class or object ends with its name or its type parameter list.
 * The parser takes modifiers after them as the modifiers of the primary constructor.
 */
private fun KtClassOrObject.endsWithNameOrTypeParameters(): Boolean {
    val lastChild = lastChild?.getPrevSiblingIgnoringWhitespaceAndComments(withItself = true) ?: return false
    return lastChild == nameIdentifier || lastChild is KtTypeParameterList
}

private val softModifierKeywords: List<String> = KtTokens.SOFT_KEYWORDS.types.mapNotNull { (it as? KtModifierKeywordToken)?.toString() }