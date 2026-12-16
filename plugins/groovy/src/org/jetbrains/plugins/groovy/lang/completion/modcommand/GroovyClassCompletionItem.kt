// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.lang.completion.modcommand

import com.intellij.codeInsight.completion.AllClassesGetter
import com.intellij.codeInsight.completion.JavaCompletionUtil
import com.intellij.java.completion.modcommand.ClassReferenceCompletionItem
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcompletion.ModCompletionItem
import com.intellij.modcompletion.ModCompletionItemPresentation
import com.intellij.modcompletion.PsiUpdateCompletionItem
import com.intellij.openapi.util.NlsSafe
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.ThreeState
import org.jetbrains.plugins.groovy.lang.completion.GroovyClassNameInsertHandler
import org.jetbrains.plugins.groovy.lang.completion.GroovyCompletionUtil
import org.jetbrains.plugins.groovy.lang.psi.GroovyFileBase
import org.jetbrains.plugins.groovy.lang.psi.GroovyPsiElement
import org.jetbrains.plugins.groovy.lang.psi.api.toplevel.imports.GrImportStatement

/**
 * A class name, inserted as [GroovyClassNameInsertHandler] does in the classic completion:
 * - in an import, the qualified name;
 * - in the name of a variable declared without a type (`private Foo`), the short name and an import when the name refers to no
 *   class;
 * - elsewhere, the short name, with an import or the qualified name when the short name refers to another class;
 * - after `new`, also the parentheses of the constructor call, with the caret inside them when a constructor has parameters.
 *
 * @param presentableName the name to show and insert in place of the name of the class: the name an import gives it
 *                        (`import a.B as C`), or the name with the outer class (`Outer.Inner`)
 */
internal class GroovyClassCompletionItem(
  private val psiClass: PsiClass,
  private val presentableName: @NlsSafe String? = null,
) : PsiUpdateCompletionItem<PsiClass>(presentableName ?: psiClass.name!!, psiClass) {

  override fun presentation(): ModCompletionItemPresentation =
    ClassReferenceCompletionItem(psiClass).withPresentableName(presentableName).presentation()

  override fun isValid(): Boolean = psiClass.isValid

  override fun update(actionContext: ActionContext, insertionContext: ModCompletionItem.InsertionContext, updater: ModPsiUpdater) {
    if (!psiClass.isValid) return
    val file = updater.psiFile
    val document = updater.document
    PsiDocumentManager.getInstance(updater.project).commitDocument(document)
    val endOffset = updater.caretOffset
    if (file !is GroovyFileBase || PsiTreeUtil.findElementOfClassAtOffset(file, endOffset - 1, GrImportStatement::class.java, false) != null) {
      val qualifiedName = psiClass.qualifiedName ?: return
      document.replaceString(JavaCompletionUtil.findQualifiedNameStart(endOffset, document), endOffset, qualifiedName)
      return
    }

    val position = file.findElementAt(endOffset - 1)
    val parentheses = GroovyClassNameInsertHandler.shouldInsertParentheses(position)

    if (GroovyClassNameInsertHandler.isInVariable(position) || GroovyCompletionUtil.isInPossibleClosureParameter(position)) {
      val referenced = JavaPsiFacade.getInstance(updater.project).resolveHelper.resolveReferencedClass(mainLookupString(), position)
      if (referenced == null) {
        file.addImportForClass(psiClass)
        return
      }
      if (file.manager.areElementsEquivalent(referenced, psiClass)) return
    }
    AllClassesGetter.tryShorten(file, updater, psiClass)

    if (parentheses && insertionContext.insertionCharacter != '[') {
      PsiDocumentManager.getInstance(updater.project).commitDocument(document)
      val place = PsiTreeUtil.getParentOfType(file.findElementAt(updater.caretOffset - 1), GroovyPsiElement::class.java, false)
      val hasParameters = place != null && GroovyCompletionUtil.hasConstructorParameters(psiClass, place)
      insertCallParentheses(updater, if (hasParameters) ThreeState.YES else ThreeState.NO)
    }
  }
}
