// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.rename

import com.intellij.CommonBundle
import com.intellij.ide.IdeBundle
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.Messages.showYesNoCancelDialog
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsContexts.DialogMessage
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.ElementDescriptionUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.presentation.java.SymbolPresentationUtil
import com.intellij.psi.search.SearchScope
import com.intellij.refactoring.modplan.ModPlanEdit
import com.intellij.refactoring.modplan.rename.ModPlanWritableUsageInfo
import com.intellij.refactoring.rename.ResolvableCollisionUsageInfo
import com.intellij.refactoring.rename.UnresolvableCollisionUsageInfo
import com.intellij.refactoring.util.MoveRenameUsageInfo
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.usageView.UsageInfo
import com.intellij.usageView.UsageViewTypeLocation
import com.intellij.util.ui.EDT
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.kotlin.asJava.namedUnwrappedElement
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.references.AbstractKtReference
import org.jetbrains.kotlin.idea.util.application.isUnitTestMode
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * Parameter can be referenced via named arguments,
 * so we have to expand it's [KtParameter.getUseScope] in case we want to rename it.
 *
 * @see KtParameter.getUseScope
 */
val KtParameter.useScopeForRename: SearchScope
    get() {
        val owner = ownerDeclaration as? KtFunction
        return owner?.useScope ?: useScope
    }

/**
 * A utility function to call [ProgressManager.runProcessWithProgressSynchronously] more conveniently.
 *
 * [progressTitle] is marked as [NlsContexts.DialogMessage] since it's more appropriate in most cases
 * than [NlsContexts.DialogTitle].
 */
@Suppress("DialogTitleCapitalization")
inline fun <T> runProcessWithProgressSynchronously(
    @NlsContexts.DialogMessage progressTitle: String,
    canBeCancelled: Boolean,
    project: Project,
    crossinline action: () -> T
): T = ProgressManager.getInstance().runProcessWithProgressSynchronously(
    ThrowableComputable { action() },
    progressTitle,
    canBeCancelled,
    project
)

/**
 * Runs [action], and shows a modal progress only where one is of use.
 *
 * A rename with a user starts on EDT. The progress there keeps the interface alive while the search
 * runs on another thread. A rename with no user starts on a background thread. A modal progress
 * there stops the interface of a person who asked for nothing, and it needs the write thread to
 * enter the modality. So this runs [action] on the calling thread with no progress, see
 * [runInCancellableReadAction]. The caller shows the progress, if it wants one.
 *
 * A language server counts its own event thread as EDT, so it keeps the progress and the behavior it
 * has today.
 */
internal fun <T> runProcessWithProgressIfOnEdt(
    @NlsContexts.DialogMessage progressTitle: String,
    project: Project,
    action: () -> T,
): T =
    if (EDT.isCurrentThreadEdt()) {
        runProcessWithProgressSynchronously(progressTitle, canBeCancelled = true, project, action)
    } else {
        runInCancellableReadAction(action)
    }

/**
 * Runs [computable] in a read action, and shows a modal progress only where one is of use.
 *
 * It answers for [ActionUtil.underModalProgress] what [runProcessWithProgressIfOnEdt] answers for
 * [runProcessWithProgressSynchronously].
 */
internal fun <T> underModalProgressIfOnEdt(
    project: Project,
    @NlsContexts.ProgressTitle progressTitle: String,
    computable: () -> T,
): T =
    if (EDT.isCurrentThreadEdt()) {
        ActionUtil.underModalProgress(project, progressTitle) { computable() }
    } else {
        runInCancellableReadAction(computable)
    }

/**
 * A headless rename holds the read action of its caller, and that read action cancels [action]. A
 * nested read action cannot, so this runs [action] as it is. With no read action, [action] runs in a
 * non-blocking one, which a write action restarts.
 */
private fun <T> runInCancellableReadAction(action: () -> T): T =
    if (ApplicationManager.getApplication().isReadAccessAllowed) {
        action()
    } else {
        ReadAction.nonBlocking<T>(action).executeSynchronously()
    }

fun checkConflictsAndReplaceUsageInfos(
    element: PsiElement,
    allRenames: Map<out PsiElement?, String>,
    result: MutableList<UsageInfo>
) {
    element.getOverriddenFunctionWithDefaultValues(allRenames)?.let { baseFunction ->
        result += LostDefaultValuesInOverridingFunctionUsageInfo(element.unwrapped as KtNamedFunction, baseFunction)
    }

    val usageIterator = result.listIterator()
    while (usageIterator.hasNext()) {
        val usageInfo = usageIterator.next() as? MoveRenameUsageInfo ?: continue
        val ref = usageInfo.reference as? AbstractKtReference<*> ?: continue
        if (!ref.canRename()) {
            val refElement = usageInfo.element ?: continue
            val referencedElement = usageInfo.referencedElement ?: continue
            usageIterator.set(UnresolvableConventionViolationUsageInfo(refElement, referencedElement))
        }
    }
}

class UnresolvableConventionViolationUsageInfo(
    element: PsiElement,
    referencedElement: PsiElement
) : UnresolvableCollisionUsageInfo(element, referencedElement) {
    override fun getDescription(): String = KotlinBundle.message("naming.convention.will.be.violated.after.rename")
}

/**
 * A collision of the rename of a function that overrides a function with default values, if the base function is not renamed with it:
 * [apply] writes the default values of the base function into the parameters of the function. `checkConflictsAndReplaceUsageInfos`
 * makes it.
 */
class LostDefaultValuesInOverridingFunctionUsageInfo(
    function: KtNamedFunction,
    private val baseFunction: KtNamedFunction
) : ResolvableCollisionUsageInfo(function, function), ModPlanWritableUsageInfo {
    fun apply() {
        (element as? KtNamedFunction)?.let { copyDefaultValues(it) }
    }

    /** The edit of [apply]: the base function is not renamed, so its default values are the ones of the code now. */
    override fun asModPlanEdits(newName: String, renamed: Map<PsiElement, String>): List<ModPlanEdit>? {
        val function = element as? KtNamedFunction ?: return null
        return listOf(ModPlanEdit.update(function) { copy -> copyDefaultValues(copy) })
    }

    private fun copyDefaultValues(function: KtNamedFunction) {
        for ((subParam, superParam) in (function.valueParameters zip baseFunction.valueParameters)) {
            val defaultValue = superParam.defaultValue ?: continue
            subParam.dropDefaultValue()
            subParam.addRange(superParam.equalsToken, defaultValue)
        }
    }
}

private fun PsiElement.getOverriddenFunctionWithDefaultValues(allRenames: Map<out PsiElement?, String>): KtNamedFunction? {
    val elementsToRename = allRenames.keys.mapNotNull { it?.unwrapped }
    val function = unwrapped as? KtNamedFunction ?: return null
    val overridenFunctions = KotlinRenameRefactoringSupport.getInstance().getAllOverridenFunctions(function)
    return overridenFunctions
        .filterIsInstance<KtNamedFunction>()
        .firstOrNull { it !in elementsToRename && it.valueParameters.any { it.hasDefaultValue() } }
}

@ApiStatus.Internal
fun KtParameter.dropDefaultValue() {
    val from = equalsToken ?: return
    val to = defaultValue ?: from
    deleteChildRange(from, to)
}

private fun KtNamedDeclaration.isAbstract(): Boolean = when {
    hasModifier(KtTokens.ABSTRACT_KEYWORD) -> true
    (containingClassOrObject as? KtClass)?.isInterface() != true -> false
    this is KtProperty -> initializer == null && delegate == null && accessors.isEmpty()
    this is KtNamedFunction -> !hasBody()
    else -> false
}

fun checkSuperMethodsWithPopup(
    declaration: KtNamedDeclaration,
    deepestSuperMethods: List<PsiElement>,
    editor: Editor,
    action: (List<PsiElement>) -> Unit
) {
    if (deepestSuperMethods.isEmpty()) return action(listOf(declaration))

    val title = getRenameBaseTitle(declaration, deepestSuperMethods) ?: return action(listOf(declaration))

    if (isUnitTestMode()) return action(deepestSuperMethods)

    val kindIndex = when (declaration) {
        is KtNamedFunction -> 1 // "function"
        is KtProperty, is KtParameter -> 2 // "property"
        else -> return
    }

    val unwrappedSupers = deepestSuperMethods.mapNotNull { it.namedUnwrappedElement }
    val hasJavaMethods = unwrappedSupers.any { it is PsiMethod }
    val hasKtMembers = unwrappedSupers.any { it is KtNamedDeclaration }
    val superKindIndex = when {
        hasJavaMethods && hasKtMembers -> 3 // "member"
        hasJavaMethods -> 4 // "method"
        else -> kindIndex
    }

    val renameBase = KotlinBundle.message("rename.base.0", superKindIndex + (if (deepestSuperMethods.size > 1) 10 else 0))
    val renameCurrent = KotlinBundle.message("rename.only.current.0", kindIndex)

    JBPopupFactory.getInstance()
        .createPopupChooserBuilder(listOf(renameBase, renameCurrent))
        .setTitle(title)
        .setMovable(false)
        .setResizable(false)
        .setRequestFocus(true)
        .setRenderer(textListCellRenderer { item -> item })
        .setItemChosenCallback { value: String? ->
            if (value == null) return@setItemChosenCallback
            val chosenElements = if (value == renameBase) deepestSuperMethods + declaration else listOf(declaration)
            action(chosenElements)
        }
        .createPopup()
        .showInBestPositionFor(editor)
}

/**
 * The declarations to rename when [declaration] overrides something.
 *
 * @param askUser false answers the question with the base declarations. A caller with no user, such
 *                as an MCP tool or a language server, passes false.
 *                See `HeadlessRenamePsiElementProcessor`.
 */
fun checkSuperMethods(
    declaration: KtNamedDeclaration,
    deepestSuperMethods: List<PsiElement>,
    askUser: Boolean = true,
): List<PsiElement> {
    if (deepestSuperMethods.isEmpty()) return listOf(declaration)

    val title = getRenameBaseTitle(declaration, deepestSuperMethods) ?: return listOf(declaration)
    if (isUnitTestMode() || !askUser) return deepestSuperMethods

    val exitCode = showYesNoCancelDialog(
        declaration.project, title, IdeBundle.message("title.warning"),
        KotlinBundle.message("button.rename.base"),
        KotlinBundle.message("button.rename.current"), CommonBundle.getCancelButtonText(), Messages.getQuestionIcon()
    )

    return when (exitCode) {
        Messages.YES -> deepestSuperMethods
        Messages.NO -> listOf(declaration)
        else -> emptyList()
    }
}

/**
 * @return the whole question whether to rename [deepestSuperMethods] instead of [declaration], for example
 * `"run overrides function of Runner. Do you want to rename the base declarations instead?"`
 */
internal fun getRenameBaseQuestion(declaration: KtNamedDeclaration, deepestSuperMethods: List<PsiElement>): @Nls String {
    val title = deepestSuperMethods.firstOrNull()?.let { getRenameBaseTitle(declaration, deepestSuperMethods) }
                ?: return KotlinBundle.message("rename.declaration.question.0", declaration.name.orEmpty())
    return StringUtil.removeHtmlTags(KotlinBundle.message("rename.declaration.question.0.1", title))
}

private fun getRenameBaseTitle(declaration: KtNamedDeclaration,
                               deepestSuperMethods: List<PsiElement>): @DialogMessage String? {
    val superMethod = deepestSuperMethods.first()
    val (superClass, isAbstract) = when (superMethod) {
        is PsiMember -> superMethod.containingClass to superMethod.hasModifierProperty(PsiModifier.ABSTRACT)
        is KtNamedDeclaration -> superMethod.containingClassOrObject to superMethod.isAbstract()
        else -> null
    } ?: return null

    if (superClass == null) return null

    return KotlinBundle.message(
        "rename.declaration.title.0.implements.1.2.of.3",
        declaration.name ?: "",
        if (isAbstract) 1 else 2,
        ElementDescriptionUtil.getElementDescription(superMethod, UsageViewTypeLocation.INSTANCE),
        SymbolPresentationUtil.getSymbolPresentableText(superClass)
    )
}
