// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.tree.java

import com.intellij.java.syntax.lexer.JavaLexer
import com.intellij.java.syntax.lexer.SUFFIX_LOOKAHEAD
import com.intellij.java.syntax.lexer.canReplaceJavaToken
import com.intellij.lang.ASTNode
import com.intellij.lang.java.JavaLanguage
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.syntax.psi.ElementTypeConverters
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiJavaModule
import com.intellij.psi.impl.source.tree.JavaElementType
import com.intellij.psi.impl.source.tree.TreeUtil
import com.intellij.psi.impl.source.tree.reparseLeafWithLexerCheck
import com.intellij.psi.javadoc.PsiDocComment
import com.intellij.psi.tree.java.JavaLeafReparser
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.PsiUtil

/**
 * Gives an identifier, literal or comment leaf of a Java file a new text, if the Java lexer reads the new text as the same token.
 * See [canReplaceJavaToken] for the check.
 * The check uses the lexer of the language level of the file, because a keyword depends on the language level.
 *
 * The check refuses a leaf in a file with another language in its view provider, as in JSP.
 * It refuses a leaf in a `module-info.java` file, because the module parser reads the texts of many identifiers.
 * It refuses a leaf in a doc comment, because the doc lexer and not the Java lexer reads the text around it.
 * The registry key `java.reparse.leaves` turns the check off.
 */
internal class JavaLeafReparserImpl : JavaLeafReparser {
  override fun reparseLeaf(leaf: ASTNode, newText: CharSequence): ASTNode? {
    if (!Registry.`is`("java.reparse.leaves", true)) return null
    val syntaxType = ElementTypeConverters.getConverter(JavaLanguage.INSTANCE).convert(leaf.elementType) ?: return null
    val file = leaf.psi?.containingFile as? PsiJavaFile ?: return null
    if (file.language !== JavaLanguage.INSTANCE) return null
    if (file.name == PsiJavaModule.MODULE_INFO_FILE) return null
    if (PsiTreeUtil.getParentOfType(leaf.psi, PsiDocComment::class.java) != null) return null

    val lexer = JavaLexer(PsiUtil.getLanguageLevel(file))
    return reparseLeafWithLexerCheck(leaf, newText, previousTokenCount = 2, suffixLookahead = SUFFIX_LOOKAHEAD,
                                     tokenNode = ::docCommentOrSelf, tokenText = ::tokenText) { previous, suffix ->
      canReplaceJavaToken(lexer, syntaxType, leaf.chars, previous, newText, suffix)
    }
  }
}

/**
 * Returns the text of [token] as the Java lexer reads it.
 * An unparsed code block ends with its closing brace when it has one, so the result is this brace.
 */
private fun tokenText(token: ASTNode): CharSequence {
  val chars = token.chars
  return if (token.elementType === JavaElementType.CODE_BLOCK && TreeUtil.isCollapsedChameleon(token) && chars.endsWith('}')) "}" else chars
}

/** Returns the doc comment that holds [leaf], or [leaf] if no doc comment holds it. The Java lexer reads a doc comment as one token. */
private fun docCommentOrSelf(leaf: ASTNode): ASTNode = PsiTreeUtil.getParentOfType(leaf.psi, PsiDocComment::class.java, false)?.node ?: leaf
