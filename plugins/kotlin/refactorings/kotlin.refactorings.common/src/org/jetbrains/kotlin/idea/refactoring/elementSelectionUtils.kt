// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.refactoring

import com.intellij.codeInsight.navigation.PsiTargetNavigator
import com.intellij.codeInsight.unwrap.ScopeHighlighter
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.openapi.util.TextRange
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.concurrency.AppExecutorUtil
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.utils.getExpressionShortText
import org.jetbrains.kotlin.idea.refactoring.introduce.IntroduceRefactoringException
import org.jetbrains.kotlin.idea.refactoring.introduce.KotlinIntroduceVariableService
import org.jetbrains.kotlin.idea.util.ElementKind
import org.jetbrains.kotlin.idea.util.findElements
import org.jetbrains.kotlin.idea.util.application.isUnitTestMode
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtEscapeStringTemplateEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtOperationExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtStatementExpression
import org.jetbrains.kotlin.psi.KtSuperExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTypeElement
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.psiUtil.getNextSiblingIgnoringWhitespaceAndComments
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.psi.psiUtil.getParentOfTypeAndBranch
import org.jetbrains.kotlin.psi.psiUtil.getPrevSiblingIgnoringWhitespaceAndComments
import org.jetbrains.kotlin.psi.psiUtil.isFunctionalExpression
import java.util.concurrent.Callable

@Deprecated("If called on EDT, callback is called on EDT. Use overload, passing `failOnEmptySuggestion = false` instead")
fun selectElement(
    editor: Editor,
    file: KtFile,
    elementKind: ElementKind,
    callback: (PsiElement?) -> Unit
) = selectElement(editor, file, true, listOf(elementKind), callback)

/**
 * @param failOnEmptySuggestion if true, then callback is invoked in the same thread, otherwise in pooled thread
 */
fun selectElement(
    editor: Editor,
    file: KtFile,
    failOnEmptySuggestion: Boolean,
    elementKinds: Collection<ElementKind>,
    callback: (PsiElement?) -> Unit
) {
    if (editor.selectionModel.hasSelection()) {
        val selectionStart = editor.selectionModel.selectionStart
        val selectionEnd = editor.selectionModel.selectionEnd
        val task = Callable {
            findElementAtRange(file, selectionStart, selectionEnd, elementKinds, failOnEmptySuggestion)
        }
        if (failOnEmptySuggestion) {
            callback(task.call())
        } else {
            ReadAction.nonBlocking(task)
                .expireWhen { editor.isDisposed }
                .finishOnUiThread(ModalityState.nonModal()) { element ->
                    callback(element)
                }.submit(AppExecutorUtil.getAppExecutorService())
        }
    } else {
        val offset = editor.caretModel.offset
        smartSelectElement(editor, file, offset, failOnEmptySuggestion, elementKinds, callback)
    }
}

private fun findElementAtRange(
    file: KtFile,
    selectionStart: Int,
    selectionEnd: Int,
    elementKinds: Collection<ElementKind>,
    failOnEmptySuggestion: Boolean
): PsiElement? {
    var adjustedStart = selectionStart
    var adjustedEnd = selectionEnd
    var firstElement: PsiElement = file.findElementAt(adjustedStart)!!
    var lastElement: PsiElement = file.findElementAt(adjustedEnd - 1)!!

    if (PsiTreeUtil.getParentOfType(
            firstElement,
            KtLiteralStringTemplateEntry::class.java,
            KtEscapeStringTemplateEntry::class.java
        ) == null
        && PsiTreeUtil.getParentOfType(
            lastElement,
            KtLiteralStringTemplateEntry::class.java,
            KtEscapeStringTemplateEntry::class.java
        ) == null
    ) {
        firstElement = firstElement.getNextSiblingIgnoringWhitespaceAndComments(true) ?: firstElement
        lastElement = lastElement.getPrevSiblingIgnoringWhitespaceAndComments(true) ?: lastElement
        adjustedStart = firstElement.textRange.startOffset
        adjustedEnd = lastElement.textRange.endOffset
    }

    val service = file.project.service<KotlinIntroduceVariableService>()

    return elementKinds.asSequence()
        .mapNotNull { service.findElement(file, adjustedStart, adjustedEnd, failOnEmptySuggestion, it) }
        .firstOrNull()
}

/**
 * The single element [range] denotes, or `null`.
 */
fun findSingleElementToExtract(file: KtFile, range: TextRange, elementKinds: Collection<ElementKind>): PsiElement? = try {
    when {
        range.endOffset > file.textLength -> null
        range.isEmpty -> elementKinds.firstNotNullOfOrNull { getSmartSelectSuggestions(file, range.startOffset, it).firstOrNull() }
        else -> findElementAtRange(file, range.startOffset, range.endOffset, elementKinds, failOnEmptySuggestion = false)
    }
} catch (_: IntroduceRefactoringException) {
    null
}

/**
 * The elements to refactor when [findSingleElementToExtract] gave nothing
 */
fun findElementsToExtract(file: KtFile, range: TextRange, elementKinds: Collection<ElementKind>): List<PsiElement> {
    if (range.endOffset > file.textLength) return emptyList()

    fun elementsInRange(
        file: KtFile,
        startOffset: Int,
        endOffset: Int,
        elementKinds: Collection<ElementKind>
    ): List<PsiElement> = elementKinds.flatMap { findElements(file, startOffset, endOffset, it).toList() }

    if (!range.isEmpty) return elementsInRange(file, range.startOffset, range.endOffset, elementKinds)

    if (elementKinds.singleOrNull() == ElementKind.EXPRESSION) {
        file.findElementAt(range.startOffset)
            ?.getParentOfTypeAndBranch<KtProperty> { nameIdentifier }
            ?.let { return listOf(it) }
    }

    val document = file.fileDocument
    val line = document.getLineNumber(range.startOffset)
    return elementsInRange(file, document.getLineStartOffset(line), document.getLineEndOffset(line), elementKinds)
}

fun getSmartSelectSuggestions(
    file: PsiFile,
    offset: Int,
    elementKind: ElementKind,
    isOriginalOffset: Boolean = true,
): List<KtElement> {
    if (offset < 0) return emptyList()

    var element: PsiElement? = file.findElementAt(offset) ?: return emptyList()

    if (element is PsiWhiteSpace
        || isOriginalOffset && element is LeafPsiElement && element.elementType == KtTokens.RPAR
        || element is PsiComment
        || element is LeafPsiElement && (element.elementType == KtTokens.DOT || element.elementType == KtTokens.COMMA)
        || element?.getParentOfType<KDoc>(strict = true, KtDeclaration::class.java) != null
    ) return getSmartSelectSuggestions(file, offset - 1, elementKind, isOriginalOffset = false)

    val elements = ArrayList<KtElement>()
    while (element != null && !(element is KtBlockExpression && element.parent !is KtFunctionLiteral) &&
        !(element is KtNamedFunction && !element.isFunctionalExpression())
        && element !is KtClassBody
    ) {
        var addElement = false
        var keepPrevious = true

        if (element is KtTypeElement) {
            addElement =
                elementKind == ElementKind.TYPE_ELEMENT
                        && element.getParentOfTypeAndBranch<KtUserType>(true) { qualifier } == null
            if (!addElement) {
                keepPrevious = false
            }
        } else if (element is KtExpression && (element !is KtStatementExpression || element.isFunctionalExpression())) {
            addElement = elementKind == ElementKind.EXPRESSION

            if (addElement) {
                if (element is KtParenthesizedExpression) {
                    addElement = false
                } else if (KtPsiUtil.isLabelIdentifierExpression(element)) {
                    addElement = false
                } else if (element.parent is KtQualifiedExpression) {
                    val qualifiedExpression = element.parent as KtQualifiedExpression
                    if (qualifiedExpression.receiverExpression !== element) {
                        addElement = false
                    }
                } else if (element.parent is KtCallElement
                    || element.parent is KtThisExpression
                    || PsiTreeUtil.getParentOfType(element, KtSuperExpression::class.java) != null
                ) {
                    addElement = false
                } else if (element.parent is KtOperationExpression) {
                    val operationExpression = element.parent as KtOperationExpression
                    if (operationExpression.operationReference === element) {
                        addElement = false
                    }
                }
                if (addElement) {
                    val service = element.project.service<KotlinIntroduceVariableService>()
                    if (service.hasUnitType(element)) {
                        addElement = false
                    }
                }
            }
        }

        if (addElement) {
            elements.add(element as KtElement)
        }

        if (!keepPrevious) {
            elements.clear()
        }

        element = element.parent
    }
    return elements
}

private fun smartSelectElement(
    editor: Editor,
    file: PsiFile,
    offset: Int,
    failOnEmptySuggestion: Boolean,
    elementKinds: Collection<ElementKind>,
    callback: (PsiElement?) -> Unit
) {
    ReadAction.nonBlocking(Callable {
        elementKinds.flatMap { getSmartSelectSuggestions(file, offset, it) }
    }).expireWhen { editor.isDisposed }
        .finishOnUiThread(ModalityState.nonModal()) { elements ->
            if (elements.isEmpty()) {
                if (failOnEmptySuggestion) throw IntroduceRefactoringException(
                    KotlinBundle.message("cannot.refactor.not.expression")
                )
                callback(null)
                return@finishOnUiThread
            }

            if (elements.size == 1 || isUnitTestMode()) {
                callback(elements.first())
                return@finishOnUiThread
            }

            val highlighter = ScopeHighlighter(editor)
            val title = if (elementKinds.size == 1) {
                when (elementKinds.iterator().next()) {
                    ElementKind.EXPRESSION -> KotlinBundle.message("popup.title.expressions")
                    ElementKind.TYPE_ELEMENT, ElementKind.TYPE_CONSTRUCTOR -> KotlinBundle.message("popup.title.types")
                }
            } else {
                KotlinBundle.message("popup.title.elements")
            }

            PsiTargetNavigator(elements)
                .presentationProvider { element -> TargetPresentation.builder(getExpressionShortText(element)).presentation() }
                .builderConsumer { builder ->
                    builder
                        .setMovable(false)
                        .setResizable(false)
                        .setRequestFocus(true)
                        .setItemChosenCallback { presentation -> callback((presentation.item as SmartPsiElementPointer<*>).element) }
                        .setItemSelectedCallback { presentation ->
                            highlighter.dropHighlight()
                            val psiElement = (presentation?.item as? SmartPsiElementPointer<*>)?.element ?: return@setItemSelectedCallback
                            highlighter.highlight(psiElement, listOf(psiElement))
                        }
                        .addListener(object : JBPopupListener {
                            override fun onClosed(event: LightweightWindowEvent) {
                                highlighter.dropHighlight()
                            }
                        })
                }
                .createPopup(file.project, title)
                .showInBestPositionFor(editor)
        }.submit(AppExecutorUtil.getAppExecutorService())

}