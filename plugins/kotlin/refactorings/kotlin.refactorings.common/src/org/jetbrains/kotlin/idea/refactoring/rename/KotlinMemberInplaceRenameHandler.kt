// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.refactoring.rename

import com.intellij.lang.Language
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.RefactoringActionHandler
import com.intellij.refactoring.rename.inplace.InplaceRefactoring
import com.intellij.refactoring.rename.inplace.MemberInplaceRenameHandler
import com.intellij.refactoring.rename.inplace.MemberInplaceRenamer
import com.intellij.refactoring.rename.inplace.VariableInplaceRenamer
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.base.psi.unquoteKotlinIdentifier
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.jetbrains.kotlin.psi.KtThisExpression

class KotlinMemberInplaceRenameHandler : MemberInplaceRenameHandler() {
    private class RenamerImpl(
        elementToRename: PsiNamedElement,
        substitutedElement: PsiElement?,
        editor: Editor,
        currentName: String,
        oldName: String
    ) : MemberInplaceRenamer(elementToRename, substitutedElement, editor, currentName, oldName) {
        override fun isIdentifier(newName: String?, language: Language?): Boolean {
            if (newName == "" && (variable as? KtObjectDeclaration)?.isCompanion() == true) return true
            return super.isIdentifier(newName, language)
        }

        override fun acceptReference(reference: PsiReference): Boolean {
            val refElement = reference.element
            val textRange = reference.rangeInElement
            val referenceText = refElement.text.substring(textRange.startOffset, textRange.endOffset)
            if (reference is KtReferenceExpression &&
                referenceText.unquoteKotlinIdentifier() == myElementToRename.name) {
                return true
            }
            // reject non-kotlin references which are not quoted but quoting is required by the language
            return referenceText == ((myElementToRename as? PsiNameIdentifierOwner)?.nameIdentifier?.text ?: myElementToRename.name)
        }

        override fun startsOnTheSameElement(handler: RefactoringActionHandler?, element: PsiElement?): Boolean {
            return variable == element && (handler is MemberInplaceRenameHandler || handler is KotlinRenameDispatcherHandler)
        }

        override fun createInplaceRenamerToRestart(variable: PsiNamedElement, editor: Editor, initialName: String): VariableInplaceRenamer {
            return RenamerImpl(variable, substituted, editor, initialName, myOldName)
        }
    }

    override fun doRename(elementToRename: PsiElement,
                          editor: Editor,
                          dataContext: DataContext?): InplaceRefactoring? {
        if (elementToRename is KtNameReferenceExpression) {
            return super.doRename(elementToRename.mainReference.resolve() ?: elementToRename, editor, dataContext)
        }
        return super.doRename(elementToRename, editor, dataContext)
    }

    override fun createMemberRenamer(element: PsiElement, elementToRename: PsiNameIdentifierOwner, editor: Editor): MemberInplaceRenamer {
        val currentElementToRename = elementToRename.substitute() as PsiNameIdentifierOwner
        val nameIdentifier = currentElementToRename.nameIdentifier

        // Move caret if constructor range doesn't intersect with the one of the containing class
        val offset = editor.caretModel.offset
        val editorPsiFile = PsiDocumentManager.getInstance(element.project).getPsiFile(editor.document)
        if (nameIdentifier != null && editorPsiFile == elementToRename.containingFile && elementToRename is KtPrimaryConstructor && offset !in nameIdentifier.textRange && offset in elementToRename.textRange) {
            editor.caretModel.moveToOffset(nameIdentifier.textOffset)
        }

        val currentName = nameIdentifier?.text ?: ""
        return RenamerImpl(currentElementToRename, element, editor, currentName, currentName)
    }

    override fun isAvailable(element: PsiElement?, editor: Editor, file: PsiFile): Boolean {
        if (!editor.settings.isVariableInplaceRenameEnabled) return false
        return isMemberInplaceRenameAvailable(element, file.findElementAt(editor.caretModel.offset))
    }
}

/**
 * Whether the inline rename of [KotlinMemberInplaceRenameHandler] can start on [element]. A variable that
 * [KotlinVariableInplaceRenameHandler] renames is not a member.
 *
 * For example, in `this@Outer` the label allows the rename of the class `Outer`, and the keyword `this` does not.
 *
 * @param elementAtCaret the element at the caret
 */
internal fun isMemberInplaceRenameAvailable(element: PsiElement?, elementAtCaret: PsiElement?): Boolean {
    val currentElement = element?.substitute()?.unwrapped as? KtNamedDeclaration ?: return false
    if (element is KtLightElement<*, *> && element is PsiNamedElement && element.name != currentElement.name) return false
    val thisExpression = PsiTreeUtil.getParentOfType(elementAtCaret, KtThisExpression::class.java)
    if (thisExpression != null && PsiTreeUtil.isAncestor(thisExpression.instanceReference, elementAtCaret!!, false)) {
        return false
    }
    return currentElement.nameIdentifier != null && !isVariableInplaceRenameAvailable(currentElement)
}

private fun PsiElement.substitute(): PsiElement {
    if (this is KtPrimaryConstructor) return getContainingClassOrObject()
    if (this is KtNameReferenceExpression) return mainReference.resolve() ?: this
    return this
}