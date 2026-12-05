// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.refactoring.rename

import com.intellij.model.SymbolPointer
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Pass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.SyntheticElement
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.searches.OverridingMethodsSearch
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.listeners.RefactoringElementListener
import com.intellij.refactoring.modplan.ModPlanOption
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.refactoring.rename.RenameUtil
import com.intellij.refactoring.util.MoveRenameUsageInfo
import com.intellij.refactoring.util.RefactoringUtil
import com.intellij.usageView.UsageInfo
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisFromWriteAction
import org.jetbrains.kotlin.asJava.LightClassUtil
import org.jetbrains.kotlin.asJava.elements.KtLightDeclaration
import org.jetbrains.kotlin.asJava.elements.KtLightMethod
import org.jetbrains.kotlin.asJava.getRepresentativeLightMethod
import org.jetbrains.kotlin.asJava.namedUnwrappedElement
import org.jetbrains.kotlin.asJava.propertyNameByAccessor
import org.jetbrains.kotlin.asJava.toLightMethods
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.base.psi.KotlinPsiHeuristics
import org.jetbrains.kotlin.idea.base.psi.isNameBased
import org.jetbrains.kotlin.idea.base.psi.unquoteKotlinIdentifier
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.base.util.codeUsageScope
import org.jetbrains.kotlin.idea.refactoring.KotlinCommonRefactoringSettings
import org.jetbrains.kotlin.idea.refactoring.conflicts.checkRedeclarationConflicts
import org.jetbrains.kotlin.idea.references.KtDestructuringDeclarationReference
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.search.KotlinSearchUsagesSupport
import org.jetbrains.kotlin.idea.util.application.isUnitTestMode
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.load.java.JvmAbi
import org.jetbrains.kotlin.name.JvmStandardClassIds
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.psiUtil.isPrivate
import org.jetbrains.kotlin.psi.psiUtil.quoteIfNeeded
import org.jetbrains.kotlin.resolve.DataClassResolver
import org.jetbrains.kotlin.utils.SmartList

class RenameKotlinPropertyProcessor : RenameKotlinPsiProcessor() {

  override fun canProcessElement(element: PsiElement): Boolean {
    val namedUnwrappedElement = element.namedUnwrappedElement
    return namedUnwrappedElement is KtProperty || namedUnwrappedElement is PropertyMethodWrapper ||
           (namedUnwrappedElement is KtParameter && namedUnwrappedElement.hasValOrVar())
  }

  override fun isToSearchInComments(psiElement: PsiElement) = KotlinCommonRefactoringSettings.getInstance().RENAME_SEARCH_IN_COMMENTS_FOR_PROPERTY

  override fun setToSearchInComments(element: PsiElement, enabled: Boolean) {
    KotlinCommonRefactoringSettings.getInstance().RENAME_SEARCH_IN_COMMENTS_FOR_PROPERTY = enabled
  }

  override fun isToSearchForTextOccurrences(element: PsiElement) = KotlinCommonRefactoringSettings.getInstance().RENAME_SEARCH_FOR_TEXT_FOR_PROPERTY

  override fun setToSearchForTextOccurrences(element: PsiElement, enabled: Boolean) {
    KotlinCommonRefactoringSettings.getInstance().RENAME_SEARCH_FOR_TEXT_FOR_PROPERTY = enabled
  }

  private fun getJvmNames(element: PsiElement): Pair<String?, String?> {
    return renameRefactoringSupport.getJvmNamesForPropertyAccessors(element)
  }

  protected fun processFoundReferences(
    element: PsiElement,
    allReferences: Collection<PsiReference>
  ): Collection<PsiReference> {
    val references = allReferences.filterNot {  ref ->
        val entry = (ref as? KtDestructuringDeclarationReference)?.element
        entry != null && !entry.isNameBased()
    }
    val (getterJvmName, setterJvmName) = getJvmNames(element)
    return when {
      getterJvmName == null && setterJvmName == null -> references
      element is KtElement -> references.filter {
        it is KtReference || (getterJvmName == null && (it.resolve() as? PsiNamedElement)?.name != setterJvmName) || (setterJvmName == null && (it.resolve() as? PsiNamedElement)?.name != getterJvmName)
      }
      element is KtLightDeclaration<*, *> -> {
        val name = element.name
        if (name == getterJvmName || name == setterJvmName) references.filterNot { it is KtReference } else references
      }
      else -> emptyList()
    }
  }

  override fun findCollisions(
    element: PsiElement,
    newName: String,
    allRenames: MutableMap<out PsiElement, String>,
    result: MutableList<UsageInfo>
  ) {
    val declaration = element.namedUnwrappedElement as? KtNamedDeclaration ?: return

    val collisions = SmartList<UsageInfo>()
    checkRedeclarationConflicts(declaration, newName, collisions)
    renameRefactoringSupport.checkUsagesRetargeting(declaration, newName, result, collisions)
    result += collisions
  }

  /**
   * The declaration to rename: the deepest declaration that [callableDeclaration] overrides, or [callableDeclaration] itself, as the
   * answer to the question about the base property decides.
   *
   * For example, `Impl.hits` overrides `Base.hits`. With `askUser` false, `renameBase` true gives `Base.hits`, and false gives
   * `Impl.hits`.
   *
   * @param renameBase the answer to the base-property question when [askUser] is false: false keeps [callableDeclaration]
   * @return null if the user cancels the rename
   */
  internal fun chooseCallableToRename(
    callableDeclaration: KtCallableDeclaration,
    askUser: Boolean,
    renameBase: Boolean = true,
  ): KtCallableDeclaration? {
    val deepestSuperDeclaration = findDeepestOverriddenDeclaration(callableDeclaration)
    if (deepestSuperDeclaration == null || deepestSuperDeclaration == callableDeclaration) {
      return callableDeclaration
    }

    if (!askUser && !renameBase) return callableDeclaration
    if (isUnitTestMode() || !askUser) return deepestSuperDeclaration

    val containsText: String? =
      deepestSuperDeclaration.fqName?.parent()?.asString() ?: (deepestSuperDeclaration.parent as? KtClassOrObject)?.name

    val message = if (containsText != null)
      KotlinBundle.message("text.do.you.want.to.rename.base.property.from.0", containsText)
    else
      KotlinBundle.message("text.do.you.want.to.rename.base.property")

    val result = Messages.showYesNoCancelDialog(
      deepestSuperDeclaration.project,
      message,
      KotlinBundle.message("title.rename.warning"),
      Messages.getQuestionIcon()
    )

    return when (result) {
      Messages.YES -> deepestSuperDeclaration
      Messages.NO -> callableDeclaration
      else -> /* Cancel rename */ null
    }
  }

  override fun substituteElementToRename(element: PsiElement, editor: Editor?): PsiElement? =
    substituteElementToRename(element, askUser = true)

  /**
   * The element to rename instead of [element].
   *
   * For example, `Impl.hits` of `class Impl : Base() { override val hits: Int = 1 }` gives `Base.hits`, if the answer is yes. A local
   * property has no overrides, so it is its own substitute.
   *
   * @param askUser false answers the base-property question with [renameBase].
   *                [ModPlanKotlinPropertyRenameProvider] passes false.
   */
  internal fun substituteElementToRename(element: PsiElement, askUser: Boolean, renameBase: Boolean = true): PsiElement? {
    val namedUnwrappedElement = element.namedUnwrappedElement ?: return null
    // a local property has no overrides, no light-class accessors, and no JvmName
    if (namedUnwrappedElement is KtProperty && namedUnwrappedElement.isLocal) return namedUnwrappedElement

    val callableDeclaration = namedUnwrappedElement as? KtCallableDeclaration
                              ?: throw IllegalStateException("Can't be for element $element there because of canProcessElement()")

    val declarationToRename = chooseCallableToRename(callableDeclaration, askUser, renameBase) ?: return null

    val (getterJvmName, setterJvmName) = getJvmNames(namedUnwrappedElement)
    if (element is KtLightMethod) {
      val name = element.name
      if (element.name != getterJvmName && element.name != setterJvmName) return declarationToRename
      return declarationToRename.toLightMethods().firstOrNull { it.name == name }
    }

    return declarationToRename
  }

  override fun substituteElementToRename(element: PsiElement, editor: Editor, renameCallback: Pass<in PsiElement>) {
    val namedUnwrappedElement = element.namedUnwrappedElement ?: return

    val callableDeclaration = namedUnwrappedElement as? KtCallableDeclaration
                              ?: throw IllegalStateException("Can't be for element $element there because of canProcessElement()")

    fun preprocessAndPass(substitutedJavaElement: PsiElement) {
      val (getterJvmName, setterJvmName) = getJvmNames(namedUnwrappedElement)
      val elementToProcess = if (element is KtLightMethod) {
        val name = element.name
        if (element.name != getterJvmName && element.name != setterJvmName) {
          substitutedJavaElement
        }
        else {
          substitutedJavaElement.toLightMethods().firstOrNull { it.name == name }
        }
      }
      else
        substitutedJavaElement

      renameCallback.accept(elementToProcess)
    }

    val deepestSuperDeclaration = findDeepestOverriddenDeclaration(callableDeclaration)
    if (deepestSuperDeclaration == null || deepestSuperDeclaration == callableDeclaration) {
      return preprocessAndPass(callableDeclaration)
    }

    val superPsiMethods = listOfNotNull(deepestSuperDeclaration.getRepresentativeLightMethod())
    checkSuperMethodsWithPopup(callableDeclaration, superPsiMethods, editor) {
      preprocessAndPass(if (it.size > 1) deepestSuperDeclaration else callableDeclaration)
    }
  }

  class PropertyMethodWrapper(private val propertyMethod: PsiMethod) : PsiNamedElement by propertyMethod,
                                                                       NavigationItem by propertyMethod {
    override fun getName() = propertyMethod.name
    override fun setName(name: String) = this
    override fun copy() = this
  }

    override fun prepareRenaming(element: PsiElement, newName: String, allRenames: MutableMap<PsiElement, String>, scope: SearchScope) {
        prepareRenaming(element, newName, allRenames, scope, askUser = true)
    }

    /**
     * Collects the other elements the rename must change.
     *
     * For example, the Java code renames the light getter `getFirst` of `interface AP { var first: Int }` to `getSecond`. The setter
     * `setFirst` is the other accessor: with `renameOtherAccessor` true it is renamed to `setSecond`, with false it keeps its name.
     *
     * @param askUser false answers the second-accessor question with [renameOtherAccessor].
     *                [ModPlanKotlinPropertyRenameProvider] passes false.
     */
    internal fun prepareRenaming(
        element: PsiElement,
        newName: String,
        allRenames: MutableMap<PsiElement, String>,
        scope: SearchScope,
        askUser: Boolean,
        renameOtherAccessor: Boolean = true,
    ) {
        super.prepareRenaming(element, newName, allRenames, scope)

        val namedUnwrappedElement = element.namedUnwrappedElement
        if (namedUnwrappedElement is KtProperty && namedUnwrappedElement.isLocal) {
            ForeignUsagesRenameProcessor.prepareRenaming(element, newName, allRenames, scope)
            return
        }

        val propertyMethods = when (namedUnwrappedElement) {
            is KtProperty -> runReadAction { LightClassUtil.getLightClassPropertyMethods(namedUnwrappedElement) }
            is KtParameter -> runReadAction { LightClassUtil.getLightClassPropertyMethods(namedUnwrappedElement) }
            else -> throw IllegalStateException("Can't be for element $element there because of canProcessElement()")
        }

        val newPropertyName = if (element is KtLightMethod) propertyNameByAccessor(newName, element) else newName

        val (getterJvmName, setterJvmName) = runReadAction { getJvmNames(namedUnwrappedElement) }

        val getter = propertyMethods.getter as? KtLightMethod
        val setter = propertyMethods.setter as? KtLightMethod
        if (newPropertyName != null
            && getter != null && setter != null
            && (element == getter || element == setter)
            && propertyNameByAccessor(getter.name, getter) == propertyNameByAccessor(setter.name, setter)
        ) {
            val accessorToRename = if (element == getter) setter else getter
            val newAccessorName = if (element == getter) JvmAbi.setterName(newPropertyName) else JvmAbi.getterName(newPropertyName)
            if (!askUser && renameOtherAccessor || askUser && (isUnitTestMode() || Messages.showYesNoDialog(
                    KotlinBundle.message("text.do.you.want.to.rename.0.as.well", accessorToRename.name),
                    RefactoringBundle.message("rename.title"),
                    Messages.getQuestionIcon()
                ) == Messages.YES)
            ) {
                allRenames[accessorToRename] = newAccessorName
            }
        }

        val originalName = (element as PsiNamedElement).name ?: return
        for (propertyMethod in propertyMethods) {
            val mangledPropertyName = if (propertyMethod is KtLightMethod && propertyMethod.isMangled) {
                val suffix = renameRefactoringSupport.getModuleNameSuffixForMangledName(propertyMethod.name)
                if (suffix != null && newPropertyName != null) renameRefactoringSupport.mangleInternalName(
                    newPropertyName,
                    suffix
                )
                else null
            } else null

            val adjustedPropertyName = mangledPropertyName ?: newPropertyName
            if (element is KtDeclaration && adjustedPropertyName != null) {
                val wrapper = PropertyMethodWrapper(propertyMethod)
                when {
                    JvmAbi.isGetterName(propertyMethod.name) && getterJvmName == null ->
                        allRenames[wrapper] = JvmAbi.getterName(adjustedPropertyName)

                    JvmAbi.isSetterName(propertyMethod.name) && setterJvmName == null ->
                        allRenames[wrapper] = JvmAbi.setterName(adjustedPropertyName)
                }
            }
            addRenameElements(propertyMethod, originalName, adjustedPropertyName, allRenames, scope)
        }

        val baseName = originalName
        val newBaseName = if (renameRefactoringSupport.demangleInternalName(baseName) == originalName) {
            renameRefactoringSupport.mangleInternalName(
                newName,
                renameRefactoringSupport.getModuleNameSuffixForMangledName(baseName)!!
            )
        } else newName
        val safeNewName = newName.quoteIfNeeded()

        prepareOverrideRenaming(element, baseName, newBaseName.quoteIfNeeded(), safeNewName, allRenames)

        ForeignUsagesRenameProcessor.prepareRenaming(element, newName, allRenames, scope)
    }

  internal enum class UsageKind {
    SIMPLE_PROPERTY_USAGE,
    GETTER_USAGE,
    SETTER_USAGE
  }

  /** @return whether [usage] refers to the getter named [oldGetterName], to the setter named [oldSetterName], or to the property */
  internal fun getUsageKind(usage: UsageInfo, oldGetterName: String, oldSetterName: String): UsageKind {
      val refElement = usage.reference?.resolve()
      return if (refElement is PsiMethod) {
          val refElementName = refElement.name
          val refElementNameToCheck = (
                  if (usage is MangledJavaRefUsageInfo)
                      renameRefactoringSupport.demangleInternalName(refElementName)
                  else
                      null
                  ) ?: refElementName

          when (refElementNameToCheck) {
              oldGetterName -> UsageKind.GETTER_USAGE
              oldSetterName -> UsageKind.SETTER_USAGE
              else -> UsageKind.SIMPLE_PROPERTY_USAGE
          }
      } else {
          UsageKind.SIMPLE_PROPERTY_USAGE
      }
  }

  private fun addRenameElements(
    psiMethod: PsiMethod,
    oldName: String?,
    newName: String?,
    allRenames: MutableMap<PsiElement, String>,
    scope: SearchScope
  ) {
    val allOverriders = runProcessWithProgressIfOnEdt(
      KotlinBundle.message("rename.searching.for.all.overrides"),
      psiMethod.project,
    ) {
      OverridingMethodsSearch.search(psiMethod, scope, true).findAll()
    }

    for (overrider in allOverriders) {
      val overriderElement = overrider.namedUnwrappedElement

      if (overriderElement != null && overriderElement !is SyntheticElement) {
        RenameUtil.assertNonCompileElement(overriderElement)

        val overriderName = overriderElement.name

        if (overriderElement is PsiMethod) {
          if (newName != null && Name.isValidIdentifier(newName)) {
            val isGetter = overriderElement.parameterList.parametersCount == 0
            allRenames[overriderElement] = if (isGetter) JvmAbi.getterName(newName) else JvmAbi.setterName(newName)
          }
        }
        else {
          val demangledName =
            if (newName != null && overrider is KtLightMethod && overrider.isMangled) {
              renameRefactoringSupport.demangleInternalName(newName)
            }
            else {
              null
            }
          val adjustedName = demangledName ?: newName
          val newOverriderName = RefactoringUtil.suggestNewOverriderName(overriderName, oldName, adjustedName)
          if (newOverriderName != null) {
            allRenames[overriderElement] = newOverriderName
          }
        }
      }
    }
  }

  internal fun findDeepestOverriddenDeclaration(declaration: KtCallableDeclaration): KtCallableDeclaration? {
    if (declaration.modifierList?.hasModifier(KtTokens.OVERRIDE_KEYWORD) == true) {
      val deepestSuperDeclarations = runProcessWithProgressIfOnEdt(
        KotlinBundle.message("rename.searching.for.super.declaration"),
        declaration.project,
      ) {
        runReadAction {
          KotlinSearchUsagesSupport.SearchUtils.findDeepestSuperMethodsNoWrapping(declaration)
        }
      }

      // Take one of supers for now - API doesn't support substitute to several elements (IDEA-48796)
      return deepestSuperDeclarations
        .filterIsInstance<KtCallableDeclaration>()
        .firstOrNull()
    }

    return null
  }

  override fun findReferences(
    element: PsiElement,
    searchScope: SearchScope,
    searchInCommentsAndStrings: Boolean
  ): Collection<PsiReference> {
    val referenceSearchScope = if (element is KtParameter && element.isPrivate()) {
        (element.ownerFunction as? KtPrimaryConstructor)?.codeUsageScope()?.union(searchScope) ?: searchScope
    }
    else {
      searchScope
    }
    val references = super.findReferences(element, referenceSearchScope, searchInCommentsAndStrings)
    return processFoundReferences(element, references)
  }

  //TODO: a very long and complicated method, even recursive. mb refactor it somehow? at least split by PsiElement types?
  override fun renameElement(
    element: PsiElement,
    newName: String,
    usages: Array<UsageInfo>,
    listener: RefactoringElementListener?
  ) {
    val newNameUnquoted = newName.unquoteKotlinIdentifier()
    if (element is KtLightMethod) {
      if (element.modifierList.hasAnnotation(JvmStandardClassIds.JVM_NAME.asString())) {
        return super.renameElement(element, newName, usages, listener)
      }
    }

    if (element !is KtProperty && element !is KtParameter) {
      super.renameElement(element, newName, usages, listener)
      return
    }

    val name = (element as KtNamedDeclaration).name!!
    val oldGetterName = JvmAbi.getterName(name)
    val oldSetterName = JvmAbi.setterName(name)

    if (KotlinPsiHeuristics.isEnumCompanionPropertyWithEntryConflict(element, newNameUnquoted)) {
      for ((i, usage) in usages.withIndex()) {
        if (usage !is MoveRenameUsageInfo) continue
        val ref = usage.reference ?: continue
        // TODO: Enum value can't be accessed from Java in case of conflict with companion member
        if (ref is KtReference) {
          val newRef = (ref.bindToElement(element) as? KtSimpleNameExpression)?.mainReference ?: continue
          usages[i] = MoveRenameUsageInfo(newRef, usage.referencedElement)
        }
      }
    }

      val wasRequiredOverride = (element.unwrapped as? KtNamedFunction)?.let { renameRefactoringSupport.overridesNothing(it) } != true

      val (_, refKindUsages) = if (element is KtProperty && element.isLocal) {
          // a local property has no accessor methods, so every usage is a simple property usage
          val allUsages = usages.toList()
          allUsages to mapOf(UsageKind.SIMPLE_PROPERTY_USAGE to allUsages)
      } else @OptIn(KaAllowAnalysisFromWriteAction::class) allowAnalysisFromWriteAction {
          val adjustedUsages = if (element is KtParameter) {
              usages.filterNot {
                  val refTarget = it.reference?.resolve()
                  refTarget is KtLightMethod && DataClassResolver.isComponentLike(Name.guessByFirstCharacter(refTarget.name))
              }
          } else {
              usages.toList()
          }

          val refKindUsages = adjustedUsages.groupBy { usage: UsageInfo -> getUsageKind(usage, oldGetterName, oldSetterName) }

          adjustedUsages to refKindUsages
      }

    super.renameElement(
      element.copy(), JvmAbi.setterName(newNameUnquoted).quoteIfNeeded(),
      refKindUsages[UsageKind.SETTER_USAGE]?.toTypedArray() ?: arrayOf(),
      null,
    )

    super.renameElement(
      element.copy(), JvmAbi.getterName(newNameUnquoted).quoteIfNeeded(),
      refKindUsages[UsageKind.GETTER_USAGE]?.toTypedArray() ?: arrayOf(),
      null,
    )

    super.renameElement(
      element, newName,
      refKindUsages[UsageKind.SIMPLE_PROPERTY_USAGE]?.toTypedArray() ?: arrayOf(),
      null,
    )

      usages.forEach { (it as? KtResolvableCollisionUsageInfo)?.apply() }

      if (wasRequiredOverride) {
          renameRefactoringSupport.dropOverrideKeywordIfNecessary(element)
      }

      listener?.elementRenamed(element)
  }

}

/**
 * The rename on the ModPlan engine of the elements that [RenameKotlinPropertyProcessor] renames.
 *
 * The processor asks two questions with a dialog: about the base property in `substituteElementToRename`, and about the other accessor
 * in `prepareRenaming`. The ModPlan path must not show a dialog there. So this provider asks the two questions before, as ModPlan
 * questions, and calls the processor with `askUser = false` and the answers.
 *
 * For example, `Impl.hits` overrides `Base.hits`, and the user renames `Impl.hits` to `count`. The answer yes to the first question renames
 * both:
 * ```
 * open class Base { open val hits: Int = 0 }
 * class Impl : Base() { override val hits: Int = 1 }   // rename Impl.hits to count
 * // after, the answer yes
 * open class Base { open val count: Int = 0 }
 * class Impl : Base() { override val count: Int = 1 }
 * ```
 */
@ApiStatus.Internal
class ModPlanKotlinPropertyRenameProvider :
  ModPlanKotlinRenameProvider<RenameKotlinPropertyProcessor>(RenameKotlinPropertyProcessor()) {
  override fun substitute(element: PsiElement, answers: ModPlanOptionValues): PsiElement? =
    processor.substituteElementToRename(element, askUser = false, answers.get(ModPlanKotlinRenameOptions.RENAME_BASE_DECLARATION))

  /**
   * The question about the base property, which `chooseCallableToRename` of the processor asks. A local property, and a property that
   * overrides nothing, have no question:
   * ```
   * open class Base { open val hits: Int = 0 }
   * class Impl : Base() { override val hits: Int = 1 }   // rename Impl.hits: rename Base.hits instead?
   * ```
   */
  override fun createQuestionsBeforeSubstitute(subject: SymbolPointer, element: PsiElement): List<ModPlanQuestion> {
    val callableDeclaration = element.namedUnwrappedElement as? KtCallableDeclaration ?: return emptyList()
    // A local property has no overrides.
    if (callableDeclaration is KtProperty && callableDeclaration.isLocal) return emptyList()
    // The deepest property that it overrides. No override, no question.
    //   Impl.hits  -> Base.hits: the question
    //   Base.hits  -> null: no question
    val deepestSuperDeclaration = processor.findDeepestOverriddenDeclaration(callableDeclaration)
    if (deepestSuperDeclaration == null || deepestSuperDeclaration == callableDeclaration) return emptyList()
    return listOf(BasePropertyQuestion(subject, createRenameBaseDeclarationQuestion(callableDeclaration, listOf(deepestSuperDeclaration))))
  }

  /**
   * The question about the other accessor, which `prepareRenaming` of the processor asks for the rename of a getter or a setter. The
   * condition is the one of `prepareRenaming`. The question is asked if
   * 1. the element is a light accessor, and the new name gives the name of a property;
   * 2. its origin is a property that is not local, or a parameter;
   * 3. the property has a getter and a setter, and the element is one of them. A `val` has no setter, so it has no question;
   * 4. both accessors name the same property.
   * ```
   * // Kotlin
   * interface AP { var first: Int }
   * // Java
   * ap.getFirst();   // rename getFirst to getSecond: rename setFirst as well?
   * ```
   */
  override fun createQuestionsBeforePrepare(element: PsiElement, newName: String): List<ModPlanQuestion> {
    // A light accessor, and a new name that gives the name of a property.
    //   getFirst -> getSecond             -> the property second: asked
    //   the light field of an enum entry  -> not a light method: no question
    if (element !is KtLightMethod || propertyNameByAccessor(newName, element) == null) return emptyList()
    // The origin is a property that is not local, or a parameter. A local property has no accessors.
    val propertyMethods = when (val namedUnwrappedElement = element.namedUnwrappedElement) {
      is KtProperty -> if (namedUnwrappedElement.isLocal) return emptyList() else LightClassUtil.getLightClassPropertyMethods(namedUnwrappedElement)
      is KtParameter -> LightClassUtil.getLightClassPropertyMethods(namedUnwrappedElement)
      else -> return emptyList()
    }
    // Both accessors must exist, and the element is one of them.
    //   var first  -> the question
    //   val first  -> no setter: no question
    val getter = propertyMethods.getter as? KtLightMethod ?: return emptyList()
    val setter = propertyMethods.setter as? KtLightMethod ?: return emptyList()
    if (element != getter && element != setter) return emptyList()
    // 4. Both accessors must name the same property.
    if (propertyNameByAccessor(getter.name, getter) != propertyNameByAccessor(setter.name, setter)) return emptyList()
    return listOf(OtherAccessorQuestion(if (element == getter) { setter.name } else { getter.name }))
  }

  /**
   * As `prepareRenaming` of the processor, with the answer to the question about the other accessor instead of its dialog.
   *
   * For example, the light getter `getFirst` of `AP` is renamed to `getSecond`: the answer yes renames `setFirst` to `setSecond` too, the
   * answer no keeps it.
   */
  override fun prepareRenaming(element: PsiElement, newName: String, renamed: MutableMap<PsiElement, String>, answers: ModPlanOptionValues) {
    // The scope of the three-parameter prepareRenaming of the base class.
    val scope = PsiSearchHelper.getInstance(element.project).getUseScope(element)
    processor.prepareRenaming(element, newName, renamed, scope, askUser = false, answers.get(ModPlanKotlinRenameOptions.RENAME_OTHER_ACCESSOR))
  }

  /**
   * The question "rename the base property instead?". Its answer is [ModPlanKotlinRenameOptions.RENAME_BASE_DECLARATION].
   *
   * For example, the dialog of `Impl.hits`: the answer yes gives true, so `Base.hits` is renamed; the answer no gives false, so
   * `Impl.hits` is renamed alone; a cancel cancels the rename.
   *
   * @property fallback the form for a client without the dialog of `chooseCallableToRename`
   */
  private inner class BasePropertyQuestion(
    private val subject: SymbolPointer,
    private val fallback: ModPlanQuestion.Form,
  ) : ModPlanQuestion.Custom {
    override fun options(): List<ModPlanOption<*>> = listOf(ModPlanKotlinRenameOptions.RENAME_BASE_DECLARATION)

    /** Shows the dialog of `chooseCallableToRename`. A cancel cancels the rename. */
    override fun ask(project: Project, currentValues: ModPlanOptionValues): ModPlanOptionValues? {
      val callableDeclaration = subject.element()?.namedUnwrappedElement as? KtCallableDeclaration ?: return currentValues
      val chosen = processor.chooseCallableToRename(callableDeclaration, askUser = true) ?: return null
      return currentValues.with(ModPlanKotlinRenameOptions.RENAME_BASE_DECLARATION, chosen != callableDeclaration)
    }

    override fun fallback(): ModPlanQuestion.Form = fallback
  }

  /**
   * The question "rename the other accessor as well?". Its answer is [ModPlanKotlinRenameOptions.RENAME_OTHER_ACCESSOR]. It shows the
   * dialog of `prepareRenaming`. The rename of a Java accessor asks it too, see [KotlinAwareJavaGetterRenameProcessor].
   *
   * For example, `getFirst` is renamed: the dialog asks "Do you want to rename setFirst() as well?", and the form for a client without
   * the dialog has the answers "Rename setFirst() as well" and "Keep the name of setFirst()".
   */
  @ApiStatus.Internal
  class OtherAccessorQuestion(private val accessorName: String) : ModPlanQuestion.Custom {
    override fun options(): List<ModPlanOption<*>> = listOf(ModPlanKotlinRenameOptions.RENAME_OTHER_ACCESSOR)

    override fun ask(project: Project, currentValues: ModPlanOptionValues): ModPlanOptionValues {
      val answer = Messages.showYesNoDialog(project, KotlinBundle.message("text.do.you.want.to.rename.0.as.well", accessorName),
                                            RefactoringBundle.message("rename.title"), Messages.getQuestionIcon())
      return currentValues.with(ModPlanKotlinRenameOptions.RENAME_OTHER_ACCESSOR, answer == Messages.YES)
    }

    override fun fallback(): ModPlanQuestion.Form = ModPlanQuestion.Form.yesNo(
      ModPlanKotlinRenameOptions.RENAME_OTHER_ACCESSOR,
      KotlinBundle.message("rename.0.as.well", accessorName),
      KotlinBundle.message("keep.the.name.of.0", accessorName),
    )
  }
}
