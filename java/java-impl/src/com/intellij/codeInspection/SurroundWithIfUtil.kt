// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("SurroundWithIfUtil")

package com.intellij.codeInspection

import com.intellij.codeInsight.BlockUtils
import com.intellij.codeInsight.generation.surroundWith.JavaWithIfSurrounder
import com.intellij.java.syntax.parser.JavaKeywords
import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.LambdaUtil
import com.intellij.psi.PsiCodeBlock
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiIfStatement
import com.intellij.psi.PsiLabeledStatement
import com.intellij.psi.PsiLambdaExpression
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiReturnStatement
import com.intellij.psi.PsiStatement
import com.intellij.psi.PsiSwitchExpression
import com.intellij.psi.PsiSwitchLabelStatement
import com.intellij.psi.PsiSwitchLabeledRuleStatement
import com.intellij.psi.PsiType
import com.intellij.psi.PsiTypes
import com.intellij.psi.PsiYieldStatement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.PsiTypesUtil
import com.siyeh.ig.psiutils.ControlFlowUtils
import com.siyeh.ipp.trivialif.MergeIfAndIntention

/**
 * Surrounds the statement with an `if` statement. When the enclosing method, lambda or switch expression
 * must produce a result, and it may complete normally after the change, adds a statement that produces the default result.
 *
 * @param anchorStatement the statement to surround
 * @param elements        the statement, preceded by its inspection suppression comment if any
 * @param condition       the condition of the generated `if` statement
 * @return the added default result, or null if no result was added
 */
internal fun surroundWithIf(project: Project, anchorStatement: PsiElement, elements: Array<PsiElement>, condition: String): PsiExpression? {
  val contextBefore = ResultContext.from(anchorStatement)
  val mayCompleteNormallyBefore = contextBefore == null || contextBefore.mayCompleteNormally()
  var ifStatement = JavaWithIfSurrounder().surroundStatements(project, anchorStatement.parent, elements, condition)
  val contextAfter = if (mayCompleteNormallyBefore || ifStatement == null) null else ResultContext.from(ifStatement)
  var defaultResult: PsiExpression? = null
  if (ifStatement != null && contextAfter != null && contextAfter.mayCompleteNormally()) {
    val resultStatement = contextAfter.addDefaultResultAfter(ifStatement)
    // BlockUtils.addAfter can replace the if statement with a copy inside a new code block
    var prevStatement = PsiTreeUtil.skipWhitespacesAndCommentsBackward(resultStatement)
    while (prevStatement is PsiLabeledStatement) {
      prevStatement = prevStatement.statement
    }
    ifStatement = prevStatement as? PsiIfStatement
    defaultResult = when (resultStatement) {
      is PsiReturnStatement -> resultStatement.returnValue
      is PsiYieldStatement -> resultStatement.expression
      else -> null
    }
  }
  if (ifStatement != null) {
    MergeIfAndIntention.mergeWithNestedIf(ifStatement)
  }
  return defaultResult
}

/**
 * The code that must produce a result of [type] with a [keyword] statement.
 * The code is wrong when its [region] may complete normally.
 *
 * @param region the code block or statement that must not complete normally
 * @param type the type of the result
 * @param keyword the "return" or "yield" keyword
 */
private class ResultContext(val region: PsiElement, val type: PsiType, val keyword: String) {
  fun mayCompleteNormally(): Boolean =
    if (region is PsiCodeBlock) ControlFlowUtils.codeBlockMayCompleteNormally(region)
    else ControlFlowUtils.statementMayCompleteNormally(region as PsiStatement)

  fun addDefaultResultAfter(anchor: PsiStatement): PsiStatement {
    val text = "$keyword ${PsiTypesUtil.getDefaultValueOfType(type)};"
    val newStatement = JavaPsiFacade.getElementFactory(anchor.project).createStatementFromText(text, anchor)
    return BlockUtils.addAfter(anchor, newStatement)
  }

  companion object {
    fun from(element: PsiElement): ResultContext? {
      val owner = PsiTreeUtil.getParentOfType(element, PsiMember::class.java, PsiLambdaExpression::class.java,
                                              PsiSwitchExpression::class.java)
      return when (owner) {
        is PsiMethod -> create(owner.body, owner.returnType, JavaKeywords.RETURN)
        is PsiLambdaExpression -> create(owner.body, LambdaUtil.getFunctionalInterfaceReturnType(owner), JavaKeywords.RETURN)
        is PsiSwitchExpression -> fromSwitchExpression(owner, element)
        else -> null
      }
    }

    private fun fromSwitchExpression(switchExpression: PsiSwitchExpression, element: PsiElement): ResultContext? {
      val body = switchExpression.body
      if (body == null || !PsiTreeUtil.isAncestor(body, element, true)) return null
      var topStatement = element
      while (topStatement.parent != body) {
        topStatement = topStatement.parent ?: return null
      }
      if (topStatement is PsiSwitchLabeledRuleStatement) {
        return create(topStatement.body, switchExpression.type, JavaKeywords.YIELD)
      }
      // Only the last statement of a statement group cannot fall through to the next group
      val nextStatement = PsiTreeUtil.getNextSiblingOfType(topStatement, PsiStatement::class.java)
      if (nextStatement == null || nextStatement is PsiSwitchLabelStatement) {
        return create(topStatement, switchExpression.type, JavaKeywords.YIELD)
      }
      return null
    }

    private fun create(region: PsiElement?, type: PsiType?, keyword: String): ResultContext? {
      if (region == null || region !is PsiCodeBlock && region !is PsiStatement || type == null || PsiTypes.voidType() == type) return null
      return ResultContext(region, type, keyword)
    }
  }
}
