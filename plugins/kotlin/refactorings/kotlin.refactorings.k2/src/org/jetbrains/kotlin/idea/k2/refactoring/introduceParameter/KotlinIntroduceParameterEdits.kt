// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter

import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiReference
import com.intellij.psi.search.PsiSearchScopeUtil
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.searches.MethodReferencesSearch
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.parentOfType
import com.intellij.refactoring.changeSignature.ChangeInfo
import com.intellij.refactoring.changeSignature.ChangeSignatureUsageProcessor
import com.intellij.refactoring.changeSignature.ChangeSignatureUsageProvider
import com.intellij.refactoring.changeSignature.ChangeSignatureUsageProviders
import com.intellij.refactoring.changeSignature.JavaChangeSignatureUsageProcessor
import com.intellij.refactoring.changeSignature.OverriderUsageInfo
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanConflicts
import com.intellij.refactoring.modplan.ModPlanEdit
import com.intellij.usageView.UsageInfo
import com.intellij.util.containers.MultiMap
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.asPsiType
import org.jetbrains.kotlin.analysis.api.resolution.function
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.containingDeclaration
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.asJava.toLightMethods
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.base.analysis.api.utils.collectPossibleReferenceShorteningsForIde
import org.jetbrains.kotlin.idea.base.psi.convertImplicitDelegationCallToExplicit
import org.jetbrains.kotlin.idea.base.psi.kotlinFqName
import org.jetbrains.kotlin.idea.base.psi.removeModifierKeyword
import org.jetbrains.kotlin.idea.base.psi.setCallableReceiverTypeReference
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinChangeInfo
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinChangeSignatureConflictSearcher
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.createType
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.KotlinCallableReferenceUsage
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.KotlinFunctionCallUsage
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.KotlinOverrideUsageInfo
import org.jetbrains.kotlin.idea.k2.refactoring.overriddenDeclarations
import org.jetbrains.kotlin.idea.refactoring.canRefactorElement
import org.jetbrains.kotlin.idea.refactoring.changeSignature.KotlinValVar
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.IntroduceParameterDescriptor
import org.jetbrains.kotlin.idea.refactoring.rename.KotlinRenameRefactoringSupport
import org.jetbrains.kotlin.idea.search.ExpectActualUtils
import org.jetbrains.kotlin.idea.search.ideaExtensions.KotlinReferencesSearchOptions
import org.jetbrains.kotlin.idea.search.ideaExtensions.KotlinReferencesSearchParameters
import org.jetbrains.kotlin.idea.searching.inheritors.findAllOverridings
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtConstructorDelegationCall
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtLabelReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtOperationReferenceExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.KtSuperTypeEntry
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelector
import org.jetbrains.kotlin.psi.psiUtil.hasActualModifier
import org.jetbrains.kotlin.psi.psiUtil.isExpectDeclaration
import org.jetbrains.kotlin.types.Variance
import org.jetbrains.kotlin.util.OperatorNameConventions.COMPARE_TO
import org.jetbrains.kotlin.util.OperatorNameConventions.COMPONENT_REGEX
import org.jetbrains.kotlin.util.OperatorNameConventions.CONTAINS
import org.jetbrains.kotlin.util.OperatorNameConventions.DEC
import org.jetbrains.kotlin.util.OperatorNameConventions.DIV
import org.jetbrains.kotlin.util.OperatorNameConventions.DIV_ASSIGN
import org.jetbrains.kotlin.util.OperatorNameConventions.EQUALS
import org.jetbrains.kotlin.util.OperatorNameConventions.GET
import org.jetbrains.kotlin.util.OperatorNameConventions.GET_VALUE
import org.jetbrains.kotlin.util.OperatorNameConventions.HAS_NEXT
import org.jetbrains.kotlin.util.OperatorNameConventions.INC
import org.jetbrains.kotlin.util.OperatorNameConventions.ITERATOR
import org.jetbrains.kotlin.util.OperatorNameConventions.MINUS
import org.jetbrains.kotlin.util.OperatorNameConventions.MINUS_ASSIGN
import org.jetbrains.kotlin.util.OperatorNameConventions.NEXT
import org.jetbrains.kotlin.util.OperatorNameConventions.NOT
import org.jetbrains.kotlin.util.OperatorNameConventions.PLUS
import org.jetbrains.kotlin.util.OperatorNameConventions.PLUS_ASSIGN
import org.jetbrains.kotlin.util.OperatorNameConventions.PROVIDE_DELEGATE
import org.jetbrains.kotlin.util.OperatorNameConventions.RANGE_TO
import org.jetbrains.kotlin.util.OperatorNameConventions.RANGE_UNTIL
import org.jetbrains.kotlin.util.OperatorNameConventions.REM
import org.jetbrains.kotlin.util.OperatorNameConventions.REM_ASSIGN
import org.jetbrains.kotlin.util.OperatorNameConventions.SET
import org.jetbrains.kotlin.util.OperatorNameConventions.SET_VALUE
import org.jetbrains.kotlin.util.OperatorNameConventions.TIMES
import org.jetbrains.kotlin.util.OperatorNameConventions.TIMES_ASSIGN
import org.jetbrains.kotlin.util.OperatorNameConventions.UNARY_MINUS
import org.jetbrains.kotlin.util.OperatorNameConventions.UNARY_PLUS

//todo will be simplified after ModPlan `Change signature`
/**
 * The edits of Introduce Parameter for a Kotlin function, a secondary constructor or a class, from the descriptor that the legacy analysis builds. Every decision is made
 * here, on the physical PSI, and the edits only carry it out on the copies with [KotlinSignatureEdits] and a `KtPsiFactory`: no `analyze`
 * runs in an edit.
 *
 * The named arguments of a call are in the order of the parameters, and the new one is named, as the Kotlin change signature writes it,
 * see [CallSites.decideArguments]. An overrider gets the parameter and no default value, and its calls get the argument too.
 *
 * The value of a call is made by the legacy [KotlinFunctionCallUsage.substituteReferences]: a parameter becomes the argument of the call,
 * or its default value, a vararg parameter the array of its arguments, and what the value takes from the receiver of the function is
 * qualified with the receiver of the call. An argument that the legacy writes into a variable before the call gets the variable here too,
 * see [CallSites.decideVariable] and [CallSites.createCallEdit].
 *
 * For a class the primary constructor is changed, and it gets a parameter list if it has none. For example, the selection `1 + 2` with a
 * default value (test `classInPropertyInitializer`):
 * ```
 * class A(a: Int) {            class A(a: Int, i: Int = 1 + 2) {
 *     val x = 1 + 2      ->        val x = i
 * }                            }
 * ```
 * The parameter is `val i` if an occurrence is used outside the initializers, see `IntroduceParameterDescriptor.valVar`. The calls are
 * `A(1)`, `this(1)`, `super(1)` and `: A(1)`.
 *
 * @param target the declaration whose signature changes, see [findTargetDeclaration]; a Java method if it is a base declaration of the
 * function
 * @param searchScope where the usages of [target] are searched; for a Kotlin [target] within its use scope
 * @param lambdaCalls for a lambda parameter, the calls of the parameter that replace the occurrences, one per occurrence: the value is
 * then the lambda of the extraction, which uses no declaration of the function, as the extraction made its inputs the parameters of the
 * lambda; null for another parameter, whose occurrences become its name
 * @return the edits and the conflicts of the legacy change signature; null if a part is not supported, so that the legacy refactoring
 * runs: a usage of a Java base declaration but an overrider, a reference that is neither a call nor what the legacy leaves as it is, a call that does not
 * resolve, an occurrence that is not a plain expression or a part of a string template, a removed receiver of a safe call, a variable for
 * an argument outside a block, a call or an enum class without the value of "Create parameter from usage"
 */
internal fun createIntroduceParameterEdits(
    descriptor: IntroduceParameterDescriptor<KtNamedDeclaration>,
    target: PsiElement,
    searchScope: SearchScope,
    lambdaCalls: List<String>?,
): ModPlanAnalysisResult.Found? {
    val (edits, conflicts) = when (target) {
        is KtNamedDeclaration -> createSignatureEdits(descriptor, target, searchScope)
        is PsiMethod -> createJavaBaseEdits(descriptor, target, searchScope)
        else -> null
    } ?: return null
    val occurrenceEdits = createOccurrenceEdits(descriptor, lambdaCalls) ?: return null
    return ModPlanAnalysisResult.Found(edits + occurrenceEdits, conflicts)
}

/**
 * The edits of the Kotlin [target] and of its usages, and the conflicts that the legacy change signature reports for them. The removed
 * parameters and the place of the new one are those of the change that the legacy gives to its change signature, see [createChangeInfo].
 * An `expect` or `actual` target changes every expect and actual declaration, as the legacy does; a usage in another language, such as
 * a Java call, is changed by the legacy usage processor of its language on the copy, see [createForeignUsageEdit], as is an overrider in
 * another language.
 *
 * For example, the selection `1` in `K.foo` without a default value, with the Java overrider `J.foo` (test `javaOverrider`, shortened):
 * ```
 * open fun foo(a: Int): Int { return a + 1 }   ->   open fun foo(a: Int, i: Int): Int { return a + i }
 * public int foo(int a) { return a; }          ->   public int foo(int a, int i) { return a; }
 * ```
 */
private fun createSignatureEdits(
    descriptor: IntroduceParameterDescriptor<KtNamedDeclaration>,
    target: KtNamedDeclaration,
    searchScope: SearchScope,
): ModPlanAnalysisResult.Found? {
    val changeInfo = descriptor.createChangeInfo(target)
    val parametersToRemove = changeInfo.parametersToRemove
    val receiverShift = if (changeInfo.oldReceiverInfo != null) { 1 } else { 0 }
    val removesReceiver = receiverShift == 1 && parametersToRemove[0]
    // In descending order, as each removal takes the index in the list that the removals before it leave.
    val removedIndices = (parametersToRemove.size - 1 downTo receiverShift).filter { parametersToRemove[it] }.map { it - receiverShift }
    val valueToPass = ((descriptor.newArgumentValue as? KtProperty)?.initializer ?: descriptor.newArgumentValue)?.let(KtPsiUtil::safeDeparenthesize)
    // Without a value, as "Create parameter from usage" introduces it, the legacy gives each call an empty argument, such as `A()` for the
    // entry `A` of an enum class, so the engine supports only a declaration without calls.
    if (valueToPass == null && (removedIndices.isNotEmpty() || removesReceiver || target is KtClass && target.isEnum())) return null

    // The expect and the actual declarations of the target, which the legacy changes all.
    val primaryDeclarations = findExpectedActuals(target) ?: return null
    // The primary declarations get the default value, their overriders do not.
    val overridersByDeclaration = primaryDeclarations.associateWith { (it as? KtNamedFunction)?.findAllOverridings()?.toList().orEmpty() }
    val conflictUsages = ArrayList<UsageInfo>()
    val edits = ArrayList<ModPlanEdit>()
    edits += createDeclarationEdits(descriptor, changeInfo, overridersByDeclaration, removedIndices, valueToPass)
    if (overridersByDeclaration.values.flatten().any { it !is KtNamedFunction } && valueToPass == null) return null
    edits += createForeignOverriderEdits(changeInfo, overridersByDeclaration, conflictUsages) ?: return null
    // With a default value no call changes: the legacy removes no parameter then.
    val callSites = if (descriptor.withDefaultValue || valueToPass == null) {
        null
    }
    else {
        CallSites(descriptor, target, changeInfo, removedIndices, valueToPass)
    }
    edits += createReferenceEdits(changeInfo, target, primaryDeclarations, searchScope, callSites, valueToPass != null, removesReceiver, conflictUsages)
             ?: return null
    edits += createEnumEntryEdits(primaryDeclarations, callSites) ?: return null
    edits += callSites?.importEdits.orEmpty()
    val kotlinOverriders = overridersByDeclaration[target].orEmpty().filterIsInstance<KtNamedFunction>()
    val removedParameterConflicts = descriptor.findRemovedParameterConflicts(target, kotlinOverriders)
    return ModPlanAnalysisResult.Found(edits, findConflicts(changeInfo, conflictUsages, removedParameterConflicts))
}

/**
 * The edits of the signatures of the primary declarations of [overridersByDeclaration] and of their Kotlin overriders: the removed
 * parameters go and the new one comes at its place in the change; only the primary declarations get the default value. An overrider gets
 * the type of the parameter for its base class, as the legacy `createType` substitutes it: `List<T>` of `Base<T>` is `List<String>` in
 * `Child : Base<String>`. A primary declaration loses `override` and an operator `operator` where the change breaks them.
 *
 * @param removedIndices the indices of the removed value parameters, in descending order
 */
private fun createDeclarationEdits(
    descriptor: IntroduceParameterDescriptor<KtNamedDeclaration>,
    changeInfo: KotlinChangeInfo,
    overridersByDeclaration: Map<KtNamedDeclaration, List<PsiElement>>,
    removedIndices: List<Int>,
    valueToPass: KtExpression?,
): List<ModPlanEdit> {
    val target = changeInfo.method
    val newIndex = changeInfo.getNonReceiverParameters().filter { !it.isContextParameter }.indexOfFirst { it.isNewParameter }
    val keptContextIndices = changeInfo.newParameters.filter { it.wasContextParameter }.mapTo(HashSet()) { it.oldIndex }
    val removedContextIndices = changeInfo.methodDescriptor.parameters.filter { it.isContextParameter }.indices.reversed().filter { it !in keptContextIndices }
    val removesReceiver = changeInfo.oldReceiverInfo != null && changeInfo.receiverParameterInfo == null
    // As the legacy, no declaration gets `val` or `var` if the target is an expect declaration.
    val valOrVar = descriptor.valVar.takeIf { it != KotlinValVar.None && !target.isExpectDeclaration() }?.keywordName
    val primaryDeclarations = overridersByDeclaration.keys
    val kotlinOverriders = overridersByDeclaration.values.flatten().filterIsInstance<KtNamedFunction>()
    val edits = ArrayList<ModPlanEdit>()
    for (declaration in (primaryDeclarations + kotlinOverriders).distinct()) {
        val isPrimary = declaration in primaryDeclarations
        val typeText = if (isPrimary) {
            descriptor.newParameterTypeText
        }
        else {
            KtPsiFactory(declaration.project).createType(descriptor.newParameterTypeText, declaration, target, Variance.IN_VARIANCE).text
        }
        val shortenedType = shortenTypeText(typeText, declaration)
        val defaultValueText = valueToPass?.text?.takeIf { isPrimary && descriptor.withDefaultValue }
        val parameterText = (valOrVar?.let { "$it " } ?: "") + "${descriptor.newParameterName}: ${shortenedType.text}" +
                            (defaultValueText?.let { " = $it" } ?: "")
        val parameterCount = ((declaration as? KtFunction)?.valueParameters?.size ?: 0) - removedIndices.size + 1
        val breaksOperator = declaration is KtNamedFunction && isBrokenOperator(declaration, parameterCount)
        // The full type name, as the scratch copy has no import for the short one.
        val dropsOverride = isPrimary && declaration.hasModifier(KtTokens.OVERRIDE_KEYWORD) &&
                            isOverrideLost(declaration, removesReceiver, removedContextIndices, removedIndices, newIndex, "${descriptor.newParameterName}: $typeText")
        edits += ModPlanEdit.update(declaration) { copy: KtNamedDeclaration ->
            if (breaksOperator) copy.removeModifierKeyword(KtTokens.OPERATOR_KEYWORD)
            if (dropsOverride) copy.removeModifierKeyword(KtTokens.OVERRIDE_KEYWORD)
            if (removesReceiver) (copy as? KtCallableDeclaration)?.setCallableReceiverTypeReference(null)
            removedContextIndices.forEach { KotlinSignatureEdits.removeContextParameter(copy, it) }
            removedIndices.forEach { KotlinSignatureEdits.removeParameter(copy, it) }
            KotlinSignatureEdits.addParameter(copy, newIndex, parameterText)
        }
        edits += createImportEdits(declaration.containingKtFile, shortenedType)
    }
    return edits
}

/**
 * Whether [declaration], which has `override`, overrides nothing after the change of its parameters. The legacy decides it after
 * the write (`dropOverrideKeywordIfNecessary`); here the same check runs before the write, on a scratch copy of the file.
 *
 * For example, only `Derived.calculate` changes, and `a + 1` becomes the parameter `i` in place of `a`: the function still overrides
 * `Base.calculate(Int)` and keeps `override`. With a parameter `i: String` it would lose it.
 * ```
 * open class Base { open fun calculate(a: Int): Int = a + 1 }
 * class Derived : Base() { override fun calculate(a: Int): Int = a + 1 }   ->   override fun calculate(i: Int): Int = i
 * ```
 */
private fun isOverrideLost(
    declaration: KtNamedDeclaration,
    removesReceiver: Boolean,
    removedContextIndices: List<Int>,
    removedIndices: List<Int>,
    newIndex: Int,
    parameterText: String,
): Boolean {
    val scratchFile = declaration.containingKtFile.copy() as KtFile
    val scratchDeclaration = PsiTreeUtil.findSameElementInCopy(declaration, scratchFile) as? KtCallableDeclaration ?: return false
    if (removesReceiver) scratchDeclaration.setCallableReceiverTypeReference(null)
    removedContextIndices.forEach { KotlinSignatureEdits.removeContextParameter(scratchDeclaration, it) }
    removedIndices.forEach { KotlinSignatureEdits.removeParameter(scratchDeclaration, it) }
    KotlinSignatureEdits.addParameter(scratchDeclaration, newIndex, parameterText)
    return KotlinRenameRefactoringSupport.getInstance().overridesNothing(scratchDeclaration)
}

/**
 * The edits of the overriders in another language, such as a Java method, which the legacy usage processor of its language changes on
 * the copy; [conflictUsages] gets their usages.
 *
 * @return null if no usage processor takes an overrider
 */
private fun createForeignOverriderEdits(
    changeInfo: KotlinChangeInfo,
    overridersByDeclaration: Map<KtNamedDeclaration, List<PsiElement>>,
    conflictUsages: MutableList<UsageInfo>,
): List<ModPlanEdit>? {
    val edits = ArrayList<ModPlanEdit>()
    for ([declaration, declarationOverriders] in overridersByDeclaration) {
        // A Kotlin overrider is changed natively, as the declaration.
        for (overrider in declarationOverriders.filter { it !is KtNamedFunction }) {
            val provider = ChangeSignatureUsageProviders.findProvider(overrider.language) ?: return null
            // A Java overrider, `public int foo(int a)` of `class J extends K`, gets `public int foo(int a, int i)` (test `javaOverrider`).
            // Skipped, as in the legacy: an overrider that its provider gives no usage for.
            conflictUsages += provider.createOverrideUsageInfo(changeInfo, overrider, declaration, true, true, true, ArrayList<UsageInfo>()) ?: continue
            edits += ModPlanEdit.update(overrider) { copy: PsiElement ->
                provider.createOverrideUsageInfo(changeInfo, copy, declaration, true, true, true, ArrayList<UsageInfo>())?.let { processForeignUsage(changeInfo, it) }
            }
        }
    }
    return edits
}

/**
 * The edits of the references of [primaryDeclarations] in [searchScope]: the calls by [callSites], the usages in another language and
 * the implicit delegations of secondary constructors; [conflictUsages] gets their usages and the callable references. The calls of a
 * class are those of its primary constructor, as the legacy searches them. A call in an argument of another call is changed before it,
 * as the outer call writes the text of its arguments.
 *
 * @param callSites null if no call changes: with a default value, or without a value, when only a declaration without calls is supported
 * @param hasValue whether the calls get a value, see [callSites]
 * @return null if a reference is not supported
 */
private fun createReferenceEdits(
    changeInfo: KotlinChangeInfo,
    target: KtNamedDeclaration,
    primaryDeclarations: List<KtNamedDeclaration>,
    searchScope: SearchScope,
    callSites: CallSites?,
    hasValue: Boolean,
    removesReceiver: Boolean,
    conflictUsages: MutableList<UsageInfo>,
): List<ModPlanEdit>? {
    // A class without a primary constructor but with secondary ones is not a target of the legacy, and the delegation of those would need a primary one.
    if (primaryDeclarations.any { it is KtClass && it.primaryConstructor == null && it.secondaryConstructors.isNotEmpty() }) return null
    val searchTarget = (target as? KtClass)?.primaryConstructor ?: target
    val references = primaryDeclarations.flatMap { findReferences((it as? KtClass)?.primaryConstructor ?: it, searchScope) }
    val calls = references.mapNotNull { findCall(it.element) }
    // The legacy imports a member of an object whose receiver it removes in each file of a call.
    val importOfCalls = (target as? KtCallableDeclaration)?.takeIf { removesReceiver && it.containingClassOrObject is KtObjectDeclaration }?.kotlinFqName
    // The secondary constructors that delegate to the target implicitly: the legacy writes `super(...)` there.
    val implicitDelegators = LinkedHashSet<KtSecondaryConstructor>()
    val referenceEdits = ArrayList<Pair<PsiElement, ModPlanEdit>>()
    val importEdits = ArrayList<ModPlanEdit>()
    for (reference in references) {
        val element = reference.element
        // A label, `this@b` in `fun Int.b()`, never changes.
        if (element is KtLabelReferenceExpression || element.parentOfType<KtImportDirective>() != null) continue
        val call = findCall(element)
        if (call == null) {
            // The legacy change signature has no usage of a reference in KDoc or of an operator or an infix call: they stay as they are.
            if (element.parentOfType<KDoc>() != null || element is KtOperationReferenceExpression) continue
            val callableReference = (element.parent as? KtCallableReferenceExpression)?.takeIf { it.callableReference == element }
            if (callableReference != null) {
                // Only a conflict if its type changes, "Callable reference '::foo' will no longer match the expected function type" (test
                // `callableReferenceWithoutDefault`): a new parameter or a removed receiver never changes the qualifier of a reference.
                conflictUsages += analyze(callableReference) { KotlinCallableReferenceUsage.create(callableReference, changeInfo) }
                continue
            }
            if (element.language != KotlinLanguage.INSTANCE) {
                if (!hasValue) return null
                val provider = ChangeSignatureUsageProviders.findProvider(element.language) ?: return null
                // A Java call, `k.foo(1)` (test `javaCallerOfKotlinFunction`), is changed by the usage processor of its language.
                // The legacy leaves a reference that its provider gives no usage for, such as a Java class that extends the class.
                conflictUsages += provider.createUsageInfo(changeInfo, reference, searchTarget, true, true) ?: continue
                referenceEdits += element to createForeignUsageEdit(changeInfo, provider, element, searchTarget)
                continue
            }
            // `class C : A { constructor(i: Int) }` references the target by its type, and delegates to it with no call.
            val subclass = element.parentOfType<KtSuperTypeEntry>()?.parentOfType<KtClass>()
            if (subclass != null) {
                implicitDelegators += subclass.secondaryConstructors.filter { it.hasImplicitDelegationCall() }
                continue
            }
            // A class is also referenced by its type.
            if (target is KtClass) continue
            return null
        }
        if (call is KtConstructorDelegationCall && call.isImplicit) {
            implicitDelegators += call.parent as KtSecondaryConstructor
            continue
        }
        if (callSites == null) {
            if (!hasValue) return null
            continue
        }
        val hasNestedCall = calls.any { it != call && PsiTreeUtil.isAncestor(call.getQualifiedExpressionForSelector() ?: call, it, true) }
        referenceEdits += call to (callSites.createCallEdit(call, removesReceiver, hasNestedCall) ?: return null)
        if (importOfCalls != null) {
            importEdits += ModPlanEdit.update(call.containingKtFile) { copy: KtFile -> KotlinSignatureEdits.addImport(copy, importOfCalls, false) }
        }
    }
    if (!hasValue && implicitDelegators.isNotEmpty()) return null
    if (callSites != null) {
        for (constructor in implicitDelegators) {
            if (!analyze(constructor) { isDelegationTo(constructor.getDelegationCall(), target, searchTarget) }) continue
            referenceEdits += constructor to (createImplicitDelegationEdit(constructor, callSites) ?: return null)
        }
    }
    // An inner call ends before the call around it, and a call before another one ends before it.
    val orderedEdits = referenceEdits.sortedWith(compareBy({ it.first.containingFile.virtualFile?.path }, { it.first.textRange.endOffset }))
    return orderedEdits.map { it.second } + importEdits
}

/**
 * The edit of [constructor], which delegates to the target implicitly: the legacy writes `super(...)` there, so `constructor(i: Int)`
 * becomes `constructor(i: Int) : super(1 + 2)`.
 *
 * @return null if the delegation is not supported, or an argument needs a variable, which has no place before the delegation
 */
private fun createImplicitDelegationEdit(constructor: KtSecondaryConstructor, callSites: CallSites): ModPlanEdit? {
    val variables = ArrayList<SeparateVariable>()
    val arguments = callSites.decideArguments(constructor.getDelegationCall(), variables) ?: return null
    if (variables.isNotEmpty()) return null
    return ModPlanEdit.update(constructor) { copy: KtSecondaryConstructor ->
        KotlinSignatureEdits.setArguments(copy.getDelegationCall().takeIf { !it.isImplicit } ?: copy.convertImplicitDelegationCallToExplicit(false), arguments)
    }
}

/**
 * The edits of the entries of the enum classes of [primaryDeclarations] that have no argument list, which the legacy
 * `KotlinEnumEntryWithoutSuperCallUsage` gives one: `A` becomes `A(1)` for the value `1`, or `A()` if no call changes ([callSites] is
 * null).
 *
 * For example, the selection `1` without a default value (test `enumEntriesWithoutArguments`):
 * ```
 * enum class E {           enum class E(i: Int) {
 *     A, B;          ->        A(1), B(1);
 *     val n = 1                val n = i
 * }                        }
 * ```
 *
 * @return null if an entry would need the arguments of other parameters, which the legacy leaves out
 */
private fun createEnumEntryEdits(primaryDeclarations: List<KtNamedDeclaration>, callSites: CallSites?): List<ModPlanEdit>? {
    val enumClasses = primaryDeclarations.filterIsInstance<KtClass>().filter { it.isEnum() }
    val entries = enumClasses.flatMap { it.declarations }.filterIsInstance<KtEnumEntry>().filter { it.superTypeListEntries.isEmpty() }
    if (entries.isEmpty()) return emptyList()
    val argumentText = if (callSites == null) {
        null
    }
    else {
        // The legacy leaves an entry without arguments as it is if the constructor has other parameters.
        if (enumClasses.any { findParameters(it).isNotEmpty() }) return null
        callSites.findValueTextWithoutParameters() ?: return null
    }
    return entries.map { entry -> ModPlanEdit.update(entry) { copy: KtEnumEntry -> KotlinSignatureEdits.addEnumEntryArguments(copy, argumentText) } }
}

/**
 * The edits of the Java base declaration [base] of the function and of its overriders, as the legacy Java change signature makes them:
 * [base] and its Java overriders by the legacy `JavaChangeSignatureUsageProcessor.processPrimaryMethod` on the copy, a Kotlin overrider
 * natively. As in the legacy, the parameters to remove and the default value are not used, so a call would get an empty argument: the
 * engine supports only a base declaration without calls and other usages in [searchScope]; the usages outside it are left as they are.
 *
 * For example, the selection `1` in `A.m`, which overrides the Java `I.m` (test `withJavaSuper`, shortened):
 * ```
 * void m();                         ->   void m(int i);
 * override fun m() { val p = 1 }    ->   override fun m(i: Int) { val p = i }
 * ```
 */
private fun createJavaBaseEdits(
    descriptor: IntroduceParameterDescriptor<KtNamedDeclaration>,
    base: PsiMethod,
    searchScope: SearchScope,
): ModPlanAnalysisResult.Found? {
    val callable = descriptor.callable
    val typeReference = KtPsiFactory.contextual(callable).createType(descriptor.newParameterTypeText, callable, callable, Variance.INVARIANT)
    val psiType = analyze(typeReference) { typeReference.type.asPsiType(base, true) }
    val changeInfo = descriptor.createJavaChangeInfo(base, psiType)
    val processors = ChangeSignatureUsageProcessor.EP_NAME.extensionList
    val usages = processors.flatMap { it.findUsages(changeInfo).asList() }
        .filter { usage -> usage.element.let { it == null || PsiSearchScopeUtil.isInScope(searchScope, it) } }
    val edits = ArrayList<ModPlanEdit>()
    edits += ModPlanEdit.update(base) { copy: PsiMethod -> JavaChangeSignatureUsageProcessor.processPrimaryMethod(changeInfo, copy, null, true) }
    val kotlinOverriders = usages.filterIsInstance<KotlinOverrideUsageInfo>().mapNotNull { it.element }
    for (usage in usages) {
        val element = usage.element
        when {
            // A Java overrider, `public void m()` of `class J implements I`, gets `public void m(int i)` (test `withJavaSuperAndJavaOverrider`).
            usage is OverriderUsageInfo && usage.isOriginalOverrider -> {
                edits += ModPlanEdit.update(usage.overridingMethod) { copy: PsiMethod ->
                    JavaChangeSignatureUsageProcessor.processPrimaryMethod(changeInfo, copy, base, false)
                }
            }
            // A Kotlin overrider, `override fun m()`, gets `override fun m(i: Int)` (test `withJavaSuper`).
            usage is KotlinOverrideUsageInfo && element is KtNamedFunction -> {
                val shortenedType = shortenTypeText(descriptor.newParameterTypeText, element)
                val parameterText = "${descriptor.newParameterName}: ${shortenedType.text}"
                val parameterCount = element.valueParameters.size
                edits += ModPlanEdit.update(element) { copy: KtNamedFunction -> KotlinSignatureEdits.addParameter(copy, parameterCount, parameterText) }
                edits += createImportEdits(element.containingKtFile, shortenedType)
            }
            // The legacy also finds the references in the body of a Kotlin overrider, which change only if a parameter is renamed.
            element != null && kotlinOverriders.any { PsiTreeUtil.isAncestor(it, element, false) } -> continue
            // Refused: a call or another usage of the base declaration, which would get an empty argument (see the KDoc).
            else -> return null
        }
    }
    val conflicts = ModPlanConflicts.builder()
    processors.forEach { conflicts.addBrokenConflicts(it.findConflicts(changeInfo, Ref(usages.toTypedArray()))) }
    return ModPlanAnalysisResult.Found(edits, conflicts.build())
}

/**
 * Whether the operator [function] is no longer an operator with [parameterCount] value parameters, so that the legacy removes `operator`
 * after the write (the diagnostic `INAPPLICABLE_OPERATOR_MODIFIER`). The engine decides before the write, by the number of value parameters
 * of the convention of the name; `get`, `set` and `invoke` take any further parameter.
 *
 * For example, the selection `1` in `plus` without a default value (test `operatorCall`, shortened): `plus` with two parameters is no
 * operator:
 * ```
 * operator fun plus(o: V): V { return V(x + o.x + 1) }   ->   fun plus(o: V, i: Int): V { return V(x + o.x + i) }
 * V(1).plus(V(2))                                        ->   V(1).plus(V(2), 1)
 * ```
 */
private fun isBrokenOperator(function: KtNamedFunction, parameterCount: Int): Boolean {
    if (!function.hasModifier(KtTokens.OPERATOR_KEYWORD)) return false
    val name = function.nameAsName ?: return false
    val unaryNames = setOf(UNARY_PLUS, UNARY_MINUS, NOT, INC, DEC, ITERATOR, NEXT, HAS_NEXT)
    val binaryNames = setOf(
        PLUS, MINUS, TIMES, DIV, REM, RANGE_TO, RANGE_UNTIL, CONTAINS, COMPARE_TO, EQUALS,
        PLUS_ASSIGN, MINUS_ASSIGN, TIMES_ASSIGN, DIV_ASSIGN, REM_ASSIGN,
    )
    val counts = when {
        name in unaryNames || COMPONENT_REGEX.matches(name.asString()) -> 0..0
        name in binaryNames -> 1..1
        name == GET -> 1..Int.MAX_VALUE
        name == SET -> 2..Int.MAX_VALUE
        name == GET_VALUE || name == PROVIDE_DELEGATE -> 2..2
        name == SET_VALUE -> 3..3
        else -> return false
    }
    return parameterCount !in counts
}

/**
 * The conflicts of the Kotlin change signature that the legacy runs for [changeInfo], such as a clash of the parameter name or of the
 * signature, and those of [usages]: a call in another language that gets the value, a callable reference whose type changes. The usages
 * are those that the legacy finds and the engine supports. [removedParameterConflicts] are those of [findRemovedParameterConflicts].
 */
private fun findConflicts(
    changeInfo: KotlinChangeInfo,
    usages: List<UsageInfo>,
    removedParameterConflicts: MultiMap<PsiElement, String>,
): ModPlanConflicts =
    ModPlanConflicts.builder()
        .addBrokenConflicts(KotlinChangeSignatureConflictSearcher(changeInfo, Ref(usages.toTypedArray())).findConflicts())
        .addBrokenConflicts(removedParameterConflicts)
        .build()

/**
 * The conflicts of the parameters that the change removes from the whole hierarchy of [target], although another function than the one
 * with the replaced occurrences uses them. `parametersToRemove` is found by the usages in that one function only.
 *
 * For example, `a` is a conflict in `Base.foo` if `a + 1` of `Derived.foo` becomes the parameter:
 * ```
 * open class Base { open fun foo(a: Int): Int = a + 1 }
 * class Derived : Base() { override fun foo(a: Int): Int = a + 1 }
 * ```
 *
 * @param overriders the Kotlin functions that override [target]
 */
internal fun IntroduceParameterDescriptor<KtNamedDeclaration>.findRemovedParameterConflicts(
    target: KtNamedDeclaration,
    overriders: List<KtNamedFunction>,
): MultiMap<PsiElement, String> {
    val conflicts = MultiMap<PsiElement, String>()
    val function = callable as? KtNamedFunction ?: return conflicts
    if (withDefaultValue || parametersToRemove.isEmpty()) return conflicts
    val declarations = (listOf(target) + overriders).filterIsInstance<KtNamedFunction>().distinct().filter { it != function }
    for (declaration in declarations) {
        val usages = analyze(declaration) {
            with(KotlinFirIntroduceParameterHandler()) { findInternalUsagesOfParametersAndReceiver(declaration) }
        }
        for (removedElement in parametersToRemove) {
            val element = findCorrespondingElement(removedElement, function, declaration) ?: continue
            if (usages[element].isEmpty()) continue
            val name = (element as? KtParameter)?.name ?: KotlinBundle.message("text.receiver")
            conflicts.putValue(element, KotlinBundle.message("parameter.used.in.declaration.body.warning", name))
        }
    }
    return conflicts
}

/** The parameter or the receiver type of [declaration] at the place that [element] has in [function], a function of the same hierarchy. */
private fun findCorrespondingElement(element: KtElement, function: KtNamedFunction, declaration: KtNamedFunction): KtElement? = when {
    element !is KtParameter -> declaration.receiverTypeReference
    element.isContextParameter -> declaration.contextParameters.getOrNull(function.contextParameters.indexOf(element))
    else -> declaration.valueParameters.getOrNull(function.valueParameters.indexOf(element))
}

/** The edits that add the imports and the star imports that [shortenedType] needs to [file]. */
internal fun createImportEdits(file: KtFile, shortenedType: ShortenedType): List<ModPlanEdit> =
    shortenedType.importsToAdd.map { fqName -> ModPlanEdit.update(file) { copy: KtFile -> KotlinSignatureEdits.addImport(copy, fqName, false) } } +
    shortenedType.starImportsToAdd.map { fqName -> ModPlanEdit.update(file) { copy: KtFile -> KotlinSignatureEdits.addImport(copy, fqName, true) } }

/**
 * The references of [declaration] as the legacy change signature searches them: a constructor is also searched by its light methods, as
 * a Java call `new A(1)` references them; only in [searchScope].
 */
private fun findReferences(declaration: KtNamedDeclaration, searchScope: SearchScope): List<PsiReference> {
    val scope = declaration.useScope.intersectWith(searchScope)
    val options = KotlinReferencesSearchOptions(
        acceptCallableOverrides = true,
        acceptOverloads = false,
        acceptExtensionsOfDeclarationClass = false,
        acceptCompanionObjectMembers = false
    )
    val references = LinkedHashSet<PsiReference>()
    references += ReferencesSearch.search(KotlinReferencesSearchParameters(declaration, scope, false, null, options)).findAll()
    if (declaration is KtConstructor<*>) {
        // As the legacy change signature searches them (KT-85385 has no replacement yet).
        @Suppress("DEPRECATION")
        declaration.toLightMethods().flatMapTo(references) { MethodReferencesSearch.search(it, scope, true).findAll() }
    }
    // In the order of the text, as the legacy processes the calls, which decides the names of the variables before them.
    return references.distinctBy { it.element to it.rangeInElement }
        .sortedWith(compareBy({ it.element.containingFile.virtualFile?.path }, { it.element.textRange.startOffset }))
}

/**
 * The expect declaration of [target] and its actual declarations, which the legacy changes all (`ExpectActualUtils.withExpectedActuals`),
 * or [target] alone if it is neither; null if one of them is not a declaration that the engine changes, such as an actual class whose
 * actual constructor is a secondary one, or cannot be changed. The caller checks that [target] can be changed.
 */
private fun findExpectedActuals(target: KtNamedDeclaration): List<KtNamedDeclaration>? {
    if (!target.isExpectDeclaration() && !target.hasActualModifier()) return listOf(target)
    return ExpectActualUtils.withExpectedActuals(target).map { declaration ->
        (declaration as? KtNamedDeclaration)?.takeIf {
            isSupportedTarget(it) && it.canRefactorElement() && (it !is KtClass || it.secondaryConstructors.none { constructor -> constructor.hasActualModifier() })
        } ?: return null
    }
}

/**
 * The edit of a usage in another language, such as a Java call `k.foo(1)`, which the legacy usage processor of its language changes on
 * the copy: the usage is created again by [provider] for the reference of the copy, as the legacy creates it for the physical one.
 */
private fun createForeignUsageEdit(
    changeInfo: KotlinChangeInfo,
    provider: ChangeSignatureUsageProvider,
    element: PsiElement,
    searchTarget: KtNamedDeclaration,
): ModPlanEdit = ModPlanEdit.update(element) { copy: PsiElement ->
    val reference = copy.reference ?: return@update
    provider.createUsageInfo(changeInfo, reference, searchTarget, true, true)?.let { processForeignUsage(changeInfo, it) }
}

/**
 * Processes [usage] as the legacy change signature does (`ChangeSignatureProcessorBase.doChangeSignature`): before the change of the
 * declaration, then after it, each time by the first usage processor that takes it.
 */
private fun processForeignUsage(changeInfo: ChangeInfo, usage: UsageInfo) {
    val processors = ChangeSignatureUsageProcessor.EP_NAME.extensionList
    val usages = arrayOf(usage)
    val _ = processors.any { it.processUsage(changeInfo, usage, true, usages) }
    val _ = processors.any { it.processUsage(changeInfo, usage, false, usages) }
}

/** Whether the implicit [delegation] of a secondary constructor calls the constructor [searchTarget] of [target], or the default one of the class [target]. */
context(_: KaSession)
private fun isDelegationTo(delegation: KtConstructorDelegationCall, target: KtNamedDeclaration, searchTarget: KtNamedDeclaration): Boolean {
    val symbol = delegation.resolveSuccessfulCall()?.function?.symbol ?: return false
    return symbol.psi == searchTarget || symbol.psi == null && symbol.containingDeclaration?.psi == target
}

/**
 * The declaration whose signature changes, as the legacy `performRefactoring` takes it: the first base declaration of [callable] if
 * [refactorSuperMethods] and it overrides one, such as a Kotlin function, a Java method or a method of a library, else [callable].
 */
internal fun findTargetDeclaration(callable: KtNamedDeclaration, refactorSuperMethods: Boolean): PsiElement {
    val overridden = if (refactorSuperMethods && callable is KtNamedFunction) overriddenDeclarations(callable, emptyList()).firstOrNull() else null
    return overridden ?: callable
}

/** Whether [element] is a function, a secondary constructor or a class: a declaration that the engine changes. */
internal fun isSupportedTarget(element: PsiElement?): Boolean = element is KtNamedFunction || element is KtSecondaryConstructor || element is KtClass

/** The value parameters of a function or a secondary constructor, or the parameters of the primary constructor of a class. */
internal fun findParameters(callable: KtNamedDeclaration): List<KtParameter> = when (callable) {
    is KtClass -> callable.primaryConstructorParameters
    is KtFunction -> callable.valueParameters
    else -> emptyList()
}

/**
 * The call that [reference] is the callee of: a call `A(1)`, a delegation call `this(1)` or `super(1)`, or a super type call `: A(1)`;
 * null if it is not.
 */
private fun findCall(reference: PsiElement): KtCallElement? =
    (reference.parent as? KtCallElement)?.takeIf { it.calleeExpression == reference }
    ?: reference.parentOfType<KtSuperTypeCallEntry>()?.takeIf { it.calleeExpression.constructorReferenceExpression == reference }

/**
 * The text of [typeText] as it reads in [context], `kotlin.Int` as `Int`, the imports and the star imports (of a package) that the short
 * text needs, which the caller adds to the file of [context]. The legacy shortens the written type after the write, which needs `analyze`;
 * here the shortening runs on a scratch type code fragment in the context of the physical declaration, before the write.
 *
 * For example, the type `java.io.File` gives the text `File` and the import `java.io.File` (test `typeNeedsImport`):
 * ```
 * fun foo() {                         import java.io.File
 *     val p = java.io.File("a")   ->  fun foo(file: File) {
 * }                                       val p = file
 *                                     }
 * ```
 */
internal fun shortenTypeText(typeText: String, context: KtElement): ShortenedType {
    val fragment = KtPsiFactory(context.project).createTypeCodeFragment(typeText, context)
    val typeReference = fragment.getContentElement() ?: return ShortenedType(typeText, emptySet(), emptySet())
    val command = analyze(fragment) { collectPossibleReferenceShorteningsForIde(fragment, typeReference.textRange) }
    // The shortening of a type removes its qualifier and may rename its reference: as text edits, so that nothing is written.
    var shortened = fragment.text
    val infos = command.listOfTypeToShortenInfo.sortedByDescending { it.typeToShorten.element?.referenceExpression?.textRange?.startOffset ?: -1 }
    for ((typeToShorten, shortenedReference) in infos) {
        val type = typeToShorten.element ?: continue
        val reference = type.referenceExpression ?: continue
        val referenceRange = reference.textRange
        shortened = shortened.replaceRange(referenceRange.startOffset, referenceRange.endOffset, shortenedReference ?: reference.text)
        shortened = shortened.removeRange(type.textRange.startOffset, referenceRange.startOffset)
    }
    return ShortenedType(shortened, command.importsToAdd, command.starImportsToAdd)
}

/**
 * The type text of [shortenTypeText] and what it needs.
 *
 * @param importsToAdd the imports that [text] needs
 * @param starImportsToAdd the packages whose star imports [text] needs
 */
internal class ShortenedType(val text: String, val importsToAdd: Set<FqName>, val starImportsToAdd: Set<FqName>)
