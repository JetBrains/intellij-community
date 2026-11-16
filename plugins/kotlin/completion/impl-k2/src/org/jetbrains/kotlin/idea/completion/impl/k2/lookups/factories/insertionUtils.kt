// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.completion.impl.k2.lookups.factories

import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.lookup.Lookup
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.parentsOfType
import org.jetbrains.kotlin.analysis.api.components.QualifierToShortenInfo
import org.jetbrains.kotlin.analysis.api.components.ThisLabelToShortenInfo
import org.jetbrains.kotlin.analysis.api.components.TypeToShortenInfo
import org.jetbrains.kotlin.idea.base.analysis.api.utils.CompanionReferenceToShorten
import org.jetbrains.kotlin.idea.base.analysis.api.utils.ShortenCommandForIde
import org.jetbrains.kotlin.idea.base.analysis.api.utils.allowAnalysisFromWriteActionInEdt
import org.jetbrains.kotlin.idea.base.analysis.api.utils.collectPossibleReferenceShorteningsForIde
import org.jetbrains.kotlin.idea.base.analysis.api.utils.invokeShortening
import org.jetbrains.kotlin.idea.completion.api.CompletionDummyIdentifierProviderService
import org.jetbrains.kotlin.idea.completion.impl.k2.doPostponedOperationsAndUnblockDocument
import org.jetbrains.kotlin.kdoc.psi.impl.KDocName
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtContextParameterList
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDeclarationModifierList
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtTypeReference

/**
 * Inserts [string] and shortens fully qualified references in it.
 *
 * Depending on the position in the file inserts [string] together with a temporary suffix, which is removed after references
 * in [string] are shortened. For example, if a classifier `dependency.Foo` is being completed in the following code:
 * ```
 * foo(n: F<caret>Int)
 * ```
 * inserts [string] together with a space at first:
 * ```
 * foo(n: dependency.Foo Int)
 * ```
 * so that the reference is resolved and shortened successfully. After the shortening is finished, removes the space.
 */
internal fun InsertionContext.insertAndShortenReferencesInStringUsingTemporarySuffix(
    string: String,
    shortenCommand: ShortenCommandForIde? = null,
) {
    val file = file as? KtFile
        ?: return
    val token = file.findElementAt(startOffset)

    val suffixToAffectParsingIfNecessary = token?.let {
        CompletionDummyIdentifierProviderService.getInstance().provideSuffixToAffectParsingIfNecessary(it)
    }

    val temporarySuffix = when {
        token?.parent is KDocName -> ""

        suffixToAffectParsingIfNecessary?.isNotEmpty() == true -> suffixToAffectParsingIfNecessary

        // if a context parameter list in a type has no function type after it, then its type reference is not resolved and therefore cannot be shortened
        token?.isContextParameterWithoutFunctionalTypeDeclaration() == true -> ") () -> Unit"

        // if a context parameter has no owner declaration, then its type reference is not resolved and therefore cannot be shortened
        token?.isContextParameterWithoutOwnerDeclaration() == true -> ") fun"

        caretInTheMiddleOfElement() -> " "

        else -> ""
    }

    document.replaceString(startOffset, tailOffset, string + temporarySuffix)
    commitDocument()

    val fqNameEndOffset = startOffset + string.length
    val rangeMarker = document.createRangeMarker(startOffset, fqNameEndOffset + temporarySuffix.length)
    val fqNameRangeMarker = document.createRangeMarker(startOffset, fqNameEndOffset)

    val defaultReferenceShortening by lazy {
        allowAnalysisFromWriteActionInEdt(file) {
            collectPossibleReferenceShorteningsForIde(
                file = file,
                selection = TextRange(startOffset, fqNameEndOffset),
            )
        }
    }

    val shortenCommand = if (shortenCommand != null
        && editor.caretModel.caretCount == 1
    ) {
        try {
            ShortenCommandForIdeWrapper(
                delegate = shortenCommand,
                copy = file,
            )
        } catch (_: IllegalStateException) {
            // We can only use the existing shortenCommand if the file structure is unaffected by the temporarySuffix.
            // Otherwise, the PSI structure might be different compared to before, which can cause this exception.
            defaultReferenceShortening
        }
    } else {
        defaultReferenceShortening
    }

    shortenCommand.invokeShortening(results = null)

    commitDocument()
    doPostponedOperationsAndUnblockDocument()

    if (temporarySuffix.isNotEmpty() && rangeMarker.isValid && fqNameRangeMarker.isValid) {
        document.deleteString(fqNameRangeMarker.endOffset, rangeMarker.endOffset)
    }
}

private fun InsertionContext.caretInTheMiddleOfElement(): Boolean {
    val caretOffset = editor.caretModel.offset
    val textRange = file.findElementAt(caretOffset)
        ?.textRange
        ?: return false

    return textRange.startOffset < caretOffset // todo contains?
            && caretOffset < textRange.endOffset
}

/**
 * Returns the closest context parameter that contains this element, if the parameter has no name, as in `context(Foo)`.
 */
private fun PsiElement.getParentContextParameterWithoutName(): KtParameter? =
    parentsOfType<KtParameter>().firstOrNull { it.isContextParameter }?.takeIf { it.nameIdentifier == null }

private fun PsiElement.isContextParameterWithoutOwnerDeclaration(): Boolean {
    val contextParameterList = getParentContextParameterWithoutName()?.parent as? KtContextParameterList
        ?: return false

    val modifierList = contextParameterList.parent
    if (modifierList is KtDeclarationModifierList) {
        // dangling modifier list
        return false
    }
    return when (modifierList?.parent) {
        is KtDeclaration -> false
        is KtFunctionType -> false
        else -> true
    }
}

private fun PsiElement.isContextParameterWithoutFunctionalTypeDeclaration(): Boolean {
    val contextParameterList = getParentContextParameterWithoutName()?.parent as? KtContextParameterList
        ?: return false

    return contextParameterList.parent.let { it is KtTypeReference || it?.parent is KtTypeReference }
}

private class ShortenCommandForIdeWrapper(
    delegate: ShortenCommandForIde,
    private val copy: KtFile,
) : ShortenCommandForIde {

    override val targetFile: SmartPsiElementPointer<KtFile> =
        copy.createSmartPointer()

    override val importsToAdd: Set<FqName> =
        delegate.importsToAdd

    override val starImportsToAdd: Set<FqName> =
        delegate.starImportsToAdd

    override val listOfTypeToShortenInfo: List<TypeToShortenInfo> =
        delegate.listOfTypeToShortenInfo
            .mapNotNull { (typeToShorten, shortenedReference) ->
                typeToShorten.findSameElementInCopy()
                    ?.let { TypeToShortenInfo(it, shortenedReference) }
            }

    override val listOfQualifierToShortenInfo: List<QualifierToShortenInfo> =
        delegate.listOfQualifierToShortenInfo
            .mapNotNull { (qualifierToShorten, shortenedReference) ->
                qualifierToShorten.findSameElementInCopy()
                    ?.let { QualifierToShortenInfo(it, shortenedReference) }
            }

    override val thisLabelsToShorten: List<ThisLabelToShortenInfo> =
        delegate.thisLabelsToShorten
            .mapNotNull { (labelToShorten) ->
                labelToShorten.findSameElementInCopy()
                    ?.let { ThisLabelToShortenInfo(it) }
            }

    override val kDocQualifiersToShorten: List<SmartPsiElementPointer<KDocName>> =
        delegate.kDocQualifiersToShorten
            .mapNotNull { it.findSameElementInCopy() }

    override val companionReferencesToShorten: List<CompanionReferenceToShorten> =
        delegate.companionReferencesToShorten
            .mapNotNull { (companionReferenceToShorten) ->
                companionReferenceToShorten.findSameElementInCopy()
                    ?.let { CompanionReferenceToShorten(it) }
            }

    private fun <T : KtElement> T.findSameElementInCopy(): T? =
        PsiTreeUtil.findSameElementInCopy(this, copy)

    private fun <T : KtElement> SmartPsiElementPointer<T>.findSameElementInCopy(): SmartPsiElementPointer<T>? =
        element?.findSameElementInCopy()
            ?.createSmartPointer()
}

internal fun Char.isSmartEnterCompletion(): Boolean = this == Lookup.COMPLETE_STATEMENT_SELECT_CHAR
internal fun Char.isReplaceCompletion(): Boolean = this == Lookup.REPLACE_SELECT_CHAR
internal fun Char.isNormalCompletion(): Boolean = this == Lookup.NORMAL_SELECT_CHAR

internal fun Char.isWhiteSpaceCompletionChar(): Boolean = this.isSmartEnterCompletion() || this.isReplaceCompletion() || this.isNormalCompletion()