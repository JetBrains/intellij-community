// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pullUp

import com.intellij.psi.PsiElement
import com.intellij.util.containers.reverse
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.resolution.function
import org.jetbrains.kotlin.analysis.api.resolution.single
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.resolution.tryResolveCall
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.signatures.asSignature
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.idea.refactoring.isCompanionMemberOf
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.idea.util.withQualifiedNames
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.KtSuperTypeEntry
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.resolution.KtResolvableCall

/**
 * The result of [ModPlanKotlinPullUpAnalyzer].
 *
 * @param elements the physical elements that the write changes, as `write` addresses them by index
 */
internal class KotlinPullUpAnalysis(val elements: List<PsiElement>, val write: KotlinPullUpWrite)

/**
 * The analysis of the Kotlin pull up for a Kotlin target class. It takes the decisions that `K2PullUpHelper.move` takes before it changes
 * the target, on the physical PSI: the visibility, the abstract members, the clashing member, the super call and the initializers. The
 * edit moves the members, see [writeKotlinPullUp].
 *
 * For example, `private fun foo() = 1` of `class B : A()` goes to `A`, and `B` still calls `foo()`: the decision is `private` to
 * `protected`.
 */
internal class ModPlanKotlinPullUpAnalyzer(
    private val sourceClass: KtClassOrObject,
    private val targetClass: KtClass,
    private val infos: List<KotlinMemberInfo>,
) {
    private val data = createPullUpData(sourceClass, targetClass, infos)
    private val elementIndex = ElementIndex()

    fun createAnalysis(): KotlinPullUpAnalysis {
        val sourceIndex = elementIndex.add(sourceClass)
        val targetIndex = elementIndex.add(targetClass)
        val members = infos.mapNotNull { prepare(it) }
        // The super call model exists only if a constructor parameter moves, such as `val i: Int` of `class B(val i: Int) : A(1)`.
        val superCallModel = if (infos.any { it.member is KtParameter }) {
            createSuperCallModel(sourceClass, data)
        } else {
            null
        }
        val initializations = findInitializations(K2PullUpInitializers(data))
        val write = KotlinPullUpWrite(sourceIndex, targetIndex, members, initializations, superCallModel, emptyList())
        return KotlinPullUpAnalysis(elementIndex.elements, write)
    }

    /** What `K2PullUpHelper.move` decides with the analysis of the source and the target, before it changes the target. */
    private fun prepare(info: KotlinMemberInfo): KotlinMemberWrite? {
        val member = info.member
        if (member is KtSuperTypeEntry && info.overrides != null) return prepareSuperType(member)
        if (member !is KtNamedDeclaration) return null
        if (member !is KtCallableDeclaration && member !is KtClassOrObject) return null

        val visibilityChanges = findVisibilityChanges(member, info.isToAbstract, sourceClass, data)
        var clashingSuperIndex = -1
        var removesOverride = false
        var isToAbstract = false
        var renderedType: String? = null
        if (member is KtCallableDeclaration) {
            // The legacy code drops `override` from the copy of the member when the member overrides nothing in the target.
            val memberCopy = member.copy() as KtCallableDeclaration
            val clashingSuper = analyze(sourceClass) { fixOverrideAndGetClashingSuper(data, member, memberCopy) }
            clashingSuperIndex = clashingSuper?.let { elementIndex.add(it) } ?: -1
            removesOverride = member.hasModifier(KtTokens.OVERRIDE_KEYWORD) && !memberCopy.hasModifier(KtTokens.OVERRIDE_KEYWORD)
            isToAbstract = isMovedToAbstract(info.isToAbstract, member, data)
            if (isToAbstract && !member.hasModifier(KtTokens.ABSTRACT_KEYWORD)) {
                renderedType = analyze(sourceClass) {
                    computeAndRenderReturnType(member.symbol as KaCallableSymbol, memberCopy, data.getSourceToTargetClassSubstitutor())
                }
            }
        }
        return KotlinMemberWrite.Declaration(
            memberIndex = elementIndex.add(member),
            removesPublic = data.isInterfaceTarget,
            visibilityChanges = visibilityChanges,
            clashingSuperIndex = clashingSuperIndex,
            isCompanionMember = member is KtCallableDeclaration && member.isCompanionMemberOf(sourceClass),
            isToAbstract = isToAbstract,
            removesOverride = removesOverride,
            renderedType = renderedType,
        )
    }

    /**
     * The entry that the target gets for a moved super interface; no entry if the target inherits the interface already.
     *
     * For example, the pull up moves `X` and `Z` of `class B: X, Y, Z` to the interface `X`. The target is `X`
     * itself, so the entry `X` adds nothing. The result is `interface X : Z` and `class B: Y`.
     */
    private fun prepareSuperType(entry: KtSuperTypeEntry): KotlinMemberWrite? {
        val hasResolvedInterface = analyze(sourceClass) { entry.typeReference?.type?.expandedSymbol?.psi != null }
        if (!hasResolvedInterface) return null
        val addedEntry = analyze(sourceClass) {
            createSuperTypeEntryForAddition(entry, targetClass, data.getSourceToTargetClassSubstitutor())
        }
        return KotlinMemberWrite.SuperType(elementIndex.add(entry), addedEntry?.text)
    }

    /** The decisions of `moveFieldInitializations`: the statements that move to the target constructors, and the new parameters. */
    private fun findInitializations(initializers: K2PullUpInitializers): List<KotlinConstructorInitialization> {
        val result = ArrayList<KotlinConstructorInitialization>()
        for ([constructorElement, propertyToInitializerInfo] in initializers.targetConstructorToPropertyInitializerInfoMap.entries) {
            val propertyInitializations = orderMovedInitializers(propertyToInitializerInfo).map { movedInitializer ->
                val info = movedInitializer.info
                KotlinPropertyInitialization(
                    addedParameters = movedInitializer.addedParameters.map { parameter ->
                        KotlinAddedParameter(elementIndex.add(parameter), parameter.name ?: "_", renderTypeInTarget(parameter))
                    },
                    initializerIndex = info.initializer?.let { elementIndex.add(it) } ?: -1,
                    removedIndexes = info.elementsToRemove.map { elementIndex.add(it) },
                )
            }
            val callers = initializers.targetToSourceConstructors[constructorElement].orEmpty()
            val callerIndexes = callers.map { elementIndex.add(it) }
            result += KotlinConstructorInitialization(elementIndex.add(constructorElement), callerIndexes, propertyInitializations)
        }
        return result
    }

    /** @return the type of [parameter] with the type arguments of the target and with qualified names, such as `kotlin.Int` */
    private fun renderTypeInTarget(parameter: KtParameter): String = analyze(parameter) {
        val substitutedType = data.getSourceToTargetClassSubstitutor().substitute(parameter.symbol.returnType)
        KaRenderer.withQualifiedNames.renderToString(substitutedType)
    }
}

/**
 * What the arguments of the super constructor call look like while the parameters of the run move one by one. The call reaches a Kotlin
 * constructor or a Java one.
 *
 * Each argument is a slot. [parameterSlots] gives the slot of each parameter of the called constructor, or null for a parameter with no
 * argument, such as one with a default value. A moved parameter adds a slot to both lists.
 *
 * For example, `class B(val i: Int) : A(s = "2", n = 1)` with `open class A(n: Int, s: String)`
 * gives the arguments `[s, n]` and the parameter slots `[n, s]`.
 *
 * @param entryPosition the place of the super type entry with the call in the list of the source class
 * @param hasArgumentList whether the entry has parentheses, such as `A()`, and not only the type `A`
 */
internal class SuperCallModel(
    val entryPosition: Int,
    var hasArgumentList: Boolean,
    val arguments: MutableList<ArgumentSlot>,
    val parameterSlots: MutableList<ArgumentSlot?>,
)

/** One argument of the super constructor call. [isNamed] is true for an argument such as `s = "2"`. */
internal class ArgumentSlot(val isNamed: Boolean)

/** @return the model of the super call to the target class; null if the source class does not call a constructor of the target */
internal fun createSuperCallModel(sourceClass: KtClassOrObject, data: K2PullUpData): SuperCallModel? = analyze(sourceClass) {
    val superEntry = data.getSuperEntryForTargetClass() ?: return@analyze null
    val resolvedCall = (superEntry as? KtResolvableCall)?.tryResolveCall()?.single?.function ?: return@analyze null
    val valueArguments = (superEntry as? KtSuperTypeCallEntry)?.valueArgumentList?.arguments.orEmpty()
    val slots = valueArguments.map { ArgumentSlot(it.isNamed()) }
    val argumentToParameter = resolvedCall.valueArgumentMapping.reverse()
    val parameterSlots = resolvedCall.symbol.valueParameters.map { parameter ->
        val argument = argumentToParameter[parameter.asSignature()]?.parent as? KtValueArgument
        argument?.let { slots.getOrNull(valueArguments.indexOf(it)) }
    }
    SuperCallModel(
        sourceClass.superTypeListEntries.indexOf(superEntry),
        (superEntry as? KtSuperTypeCallEntry)?.valueArgumentList != null,
        slots.toMutableList(),
        parameterSlots.toMutableList(),
    )
}

/**
 * Adds the argument for [member], the new parameter at [parameterIndex] of the target constructor, to [model]. The argument goes after
 * the argument of the parameter before it, and it gets a name if that argument has one. If the parameter before it has no argument, or
 * if there is no parameter before it, the argument goes last.
 *
 * For example, `class B(val i: Int) : A(s = "2", n = 1)` adds `i` after `n` and `s` of `A`. The argument of `s` is `s = "2"`, so the call
 * `A(s = "2", n = 1)` becomes `A(s = "2", i = i, n = 1)`. For `class B(val s: String, val b: Boolean) : A(1)` the arguments have no
 * names, and `A(1)` becomes `A(1, s, b)`.
 *
 * @return the change for the write, with the place in the argument list at the time of this move
 */
internal fun moveToSuperCall(model: SuperCallModel, member: KtParameter, parameterIndex: Int): KotlinSuperCallChange {
    val needsExplicitCall = !model.hasArgumentList
    model.hasArgumentList = true
    val previousSlot = model.parameterSlots.getOrNull(parameterIndex - 1)
    val name = member.name!!
    val argumentName = name.takeIf { previousSlot != null && previousSlot.isNamed }
    val newSlot = ArgumentSlot(argumentName != null)
    val insertAfterIndex = if (previousSlot == null) {
        -1
    } else {
        model.arguments.indexOf(previousSlot)
    }
    if (previousSlot == null) {
        model.arguments.add(newSlot)
    } else {
        model.arguments.add(insertAfterIndex + 1, newSlot)
    }
    // The next moved parameter of the same run sees this argument: `b` of `class B(val s: String, val b: Boolean)` goes after `s`.
    model.parameterSlots.add(parameterIndex.coerceIn(0, model.parameterSlots.size), newSlot)
    return KotlinSuperCallChange(model.entryPosition, needsExplicitCall, insertAfterIndex, argumentName, name)
}

/** @return a copy of [this] for one write: the write changes the model, and each build of the command starts from the analysis */
internal fun SuperCallModel.copyModel(): SuperCallModel {
    val slotCopies = arguments.associateWith { ArgumentSlot(it.isNamed) }
    return SuperCallModel(
        entryPosition,
        hasArgumentList,
        arguments.mapTo(ArrayList()) { slotCopies.getValue(it) },
        parameterSlots.mapTo(ArrayList()) { slot -> slot?.let { slotCopies.getValue(it) } },
    )
}
