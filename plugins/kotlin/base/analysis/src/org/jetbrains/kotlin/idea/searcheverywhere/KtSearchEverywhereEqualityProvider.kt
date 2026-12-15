// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.searcheverywhere

import com.intellij.ide.actions.searcheverywhere.PSIPresentationBgRendererWrapper
import com.intellij.platform.searchEverywhere.equalityProviders.SeEqualItemsAction
import com.intellij.platform.searchEverywhere.equalityProviders.SeFoundItemInfo
import com.intellij.platform.searchEverywhere.equalityProviders.SeItemsEqualityProvider
import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.asJava.classes.KtLightClassForFacade
import org.jetbrains.kotlin.asJava.elements.FakeFileForLightClass
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile

/**
 * Finds the found items that point to the same Kotlin entity: a declaration, its light class, its file, or the facade class of the file.
 * Search Everywhere then shows only one of them.
 *
 * @see org.jetbrains.kotlin.idea.fir.searcheverywhere.K2NativePsiAndKtLightElementEqualityProviderTest
 * @see org.jetbrains.kotlin.idea.fir.searcheverywhere.KtSearchEverywhereEqualityProviderTest
 */
class KtSearchEverywhereEqualityProvider : SeItemsEqualityProvider {
    @Suppress("DEPRECATION")
    override fun compareItems(newItem: SeFoundItemInfo, alreadyFoundItems: Collection<SeFoundItemInfo>): SeEqualItemsAction {
        val newPsiElement = PSIPresentationBgRendererWrapper.toPsi(newItem.item.rawObject) ?: return SeEqualItemsAction.DoNothing
        val result = compareElements(newPsiElement) {
            alreadyFoundItems.asSequence().map { PSIPresentationBgRendererWrapper.toPsi(it.item.rawObject) }
        }

        return when (result) {
            null -> SeEqualItemsAction.DoNothing
            -1 -> SeEqualItemsAction.Skip
            else -> SeEqualItemsAction.Replace(alreadyFoundItems.elementAt(result))
        }
    }
}

/**
 * @return
 * null if a rule is not applicable,
 * -1 if [newItem] should be skipped,
 * the index of [alreadyFoundItems] if an existent element should be replaced
 */
private fun compareElements(
    newItem: PsiElement,
    alreadyFoundItems: () -> Sequence<PsiElement?>,
): Int? {
    fun <T> reduce(
        transformation: PsiElement.() -> T?,
        shouldBeProcessed: (new: T, old: T) -> Boolean,
        shouldBeReplaced: (new: T, old: T) -> Boolean,
    ): Int? {
        val transformedNewItem = newItem.transformation() ?: return null
        return alreadyFoundItems().mapIndexedNotNull(fun(index: Int, alreadyFoundItem: PsiElement?): Int? {
            val transformedOldItem = alreadyFoundItem?.transformation() ?: return null
            if (!shouldBeProcessed(transformedNewItem, transformedOldItem)) return null
            return if (shouldBeReplaced(transformedNewItem, transformedOldItem)) index else -1
        }).firstOrNull()
    }

    return reduce(
        transformation = { this },
        shouldBeProcessed = { new, old ->
            // SeTrivialItemsEqualityProvider is responsible for the "new == old" case
            // TODO: try to get more diagnostics for KTIJ-33858
            new.language.isKindOf(KotlinLanguage.INSTANCE) &&
                    old.language.isKindOf(KotlinLanguage.INSTANCE) &&
                    new.unwrapped == old.unwrapped
        },
        shouldBeReplaced = { new, old -> new is KtElement && old !is KtElement },
    ) ?: reduce(
        transformation = { (this.unwrapped ?: this).withKind() },
        shouldBeProcessed = { new, old ->
            new.second != old.second && getGroupLeader(new.first)?.equals(getGroupLeader(old.first)) == true
        },
        shouldBeReplaced = { new, old -> minOf(new, old, compareBy { it.second }) === new },
    )
}

private fun getGroupLeader(element: PsiElement): KtFile? {
    if (element is KtFile) {
        return element
    }

    if (element is KtLightClassForFacade &&
        element.facadeClassFqName.shortName().asString().removeSuffix("Kt") == element.containingFile.virtualFile.nameWithoutExtension
    ) {
        return when (val containingFile = element.containingFile) {
            is FakeFileForLightClass -> containingFile.ktFile
            else -> containingFile as? KtFile
        }
    }

    if (element is KtClass && element.isTopLevel()) {
        val file = element.parent
        if (file is KtFile &&
            element.name == file.virtualFile.nameWithoutExtension
        ) {
            return file
        }
    }

    return null
}

private enum class Kind {
    KtClassKind, KtFileKind, KtFacadeKind
}

private fun PsiElement.withKind(): Pair<PsiElement, Kind>? = when (this) {
    is KtFile -> this to Kind.KtFileKind
    is KtClass -> this to Kind.KtClassKind
    is KtLightClassForFacade -> this to Kind.KtFacadeKind
    else -> null
}
