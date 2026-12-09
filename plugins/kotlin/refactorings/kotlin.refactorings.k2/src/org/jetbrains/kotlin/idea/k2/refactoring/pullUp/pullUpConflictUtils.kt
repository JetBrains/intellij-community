// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pullUp

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiNewExpression
import com.intellij.psi.search.searches.ClassInheritorsSearch
import com.intellij.psi.search.searches.MethodReferencesSearch
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.RefactoringBundle
import com.intellij.util.Processor
import com.intellij.util.containers.MultiMap
import org.jetbrains.annotations.Nls
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.resolveToSymbols
import org.jetbrains.kotlin.analysis.api.rendering.KaPiece
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.pushEmpty
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.scopes.memberScope
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.signatures.substitute
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.classSymbol
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaDeclarationContainerSymbol
import org.jetbrains.kotlin.analysis.api.symbols.name
import org.jetbrains.kotlin.analysis.api.symbols.sourcePsi
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.createInheritanceTypeSubstitutor
import org.jetbrains.kotlin.analysis.api.types.emptySubstitutor
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.base.util.useScope
import org.jetbrains.kotlin.idea.k2.refactoring.findCallableMemberBySignature
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.isVisibleTo
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.renderForConflict
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.idea.refactoring.memberInfo.getChildrenToAnalyze
import org.jetbrains.kotlin.idea.refactoring.pullUp.canMoveMemberToJavaClass
import org.jetbrains.kotlin.idea.refactoring.pullUp.willBeMoved
import org.jetbrains.kotlin.idea.refactoring.pullUp.willBeUsedInSourceClass
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.search.declarationsSearch.HierarchySearchRequest
import org.jetbrains.kotlin.idea.search.declarationsSearch.searchInheritors
import org.jetbrains.kotlin.idea.util.withShortNames
import org.jetbrains.kotlin.idea.util.withValueParameterTypesOnly
import org.jetbrains.kotlin.idea.util.withoutModifiers
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.forEachDescendantOfType

@Nls
context(session: KaSession)
internal fun KaDeclarationSymbol.renderForConflicts(): String = renderForConflict(CallableRenderer)

private val CallableRenderer: KaRenderer = KaRenderer.withShortNames.copy {
    withValueParameterTypesOnly()
    withoutModifiers()
    pushEmpty(KaPiece.PropertyInitializer)
    pushEmpty(KaPiece.PropertyAccessors)
    pushEmpty(KaPiece.ClassBody)
}

context(session: KaSession)
internal fun getClashingMemberInTargetClass(
    data: K2PullUpData,
    callableSymbol: KaCallableSymbol,
): KaCallableSymbol? {
    val targetClassSymbol = data.getTargetClassSymbol() as? KaDeclarationContainerSymbol ?: return null
    val substitutor = data.getSourceToTargetClassSubstitutor()
    return targetClassSymbol.findCallableMemberBySignature(callableSymbol.substitute(substitutor))
}

context(session: KaSession)
private fun checkClashWithSuperDeclaration(
    data: K2PullUpData,
    member: KtNamedDeclaration,
    memberSymbol: KaDeclarationSymbol,
    conflicts: MultiMap<PsiElement, String>,
) {
    if (member is KtParameter) {
        handleParameterClash(member, memberSymbol, conflicts, data)
        return
    }
    if (memberSymbol !is KaCallableSymbol) return
    val clashingSuper = getClashingMemberInTargetClass(data, memberSymbol) ?: return
    if (clashingSuper.modality == KaSymbolModality.ABSTRACT) return
    val targetClassSymbol = data.getTargetClassSymbol()
    val conflictMessage = KotlinBundle.message(
        "text.class.0.already.contains.member.1",
        targetClassSymbol.renderForConflicts(),
        memberSymbol.renderForConflicts()
    )
    conflicts.putValue(member, conflictMessage.capitalize())
}

context(session: KaSession)
private fun handleParameterClash(
    parameter: KtParameter,
    parameterSymbol: KaDeclarationSymbol,
    conflicts: MultiMap<PsiElement, String>,
    data: K2PullUpData,
) {
    parameterSymbol as KaValueParameterSymbol
    val targetClass = data.targetClass as? KtClass ?: return
    val clashingParameter = targetClass.primaryConstructorParameters.find { it.name == parameter.name }
    if (clashingParameter != null) {
        val renderedClashingParameter = renderParameter(clashingParameter)
        val clashMessage = KotlinBundle.message(
            "text.property.would.conflict.with.superclass.primary.constructor.parameter.0",
            parameterSymbol.renderSymbol(),
            renderedClashingParameter,
        )
        conflicts.putValue(parameter, clashMessage.capitalize())
    }
}

private fun renderParameter(parameter: KtParameter): String = buildString {
    if (parameter.hasValOrVar()) {
        append(parameter.valOrVarKeyword?.text)
        append(' ')
    }
    append(parameter.name)
    append(": ")
    append(parameter.typeReference?.text)
}

context(session: KaSession)
private fun KaValueParameterSymbol.renderSymbol(): String {
    val keyword = if (isVal) "val" else "var"
    val name = name.asString()
    val renderedType = KaRenderer.withShortNames.renderToString(returnType)

    return "$keyword $name: $renderedType"
}

private fun PsiClass.isSourceOrTarget(data: K2PullUpData): Boolean {
    var element = unwrapped
    if (element is KtObjectDeclaration && element.isCompanion()) element = element.containingClassOrObject

    return element == data.sourceClass || element == data.targetClass
}

context(session: KaSession)
private fun checkAccidentalOverrides(
    data: K2PullUpData,
    member: KtNamedDeclaration,
    memberSymbol: KaDeclarationSymbol,
    conflicts: MultiMap<PsiElement, String>,
) {
    if (memberSymbol is KaCallableSymbol && !member.hasModifier(KtTokens.PRIVATE_KEYWORD)) {
        val memberSymbolInTargetClass = memberSymbol.substitute(data.getSourceToTargetClassSubstitutor())
        val sequence =
            HierarchySearchRequest<PsiElement>(data.targetClass, data.targetClass.useScope()).searchInheritors().asIterable().asSequence()
                .filterNot { it.isSourceOrTarget(data) }.mapNotNull { it.unwrapped }.filterIsInstance<KtClassOrObject>()

        for (it in sequence) {
            val subClassSymbol = it.symbol as KaClassSymbol
            val substitutor =
                createInheritanceTypeSubstitutor(subClassSymbol, data.getTargetClassSymbol()) ?: emptySubstitutor

            val memberSymbolInSubClass = memberSymbolInTargetClass.substitute(substitutor)
            val clashingMemberSymbol = memberSymbolInSubClass.let {
                subClassSymbol.findCallableMemberBySignature(it)
            } ?: continue

            val clashingMember = clashingMemberSymbol.sourcePsi<PsiElement>() ?: continue
            val message = KotlinBundle.message(
                "text.member.0.in.super.class.will.clash.with.existing.member.of.1",
                memberSymbol.renderForConflicts(),
                it.symbol.renderForConflicts()
            )

            conflicts.putValue(clashingMember, message.capitalize())
        }
    }
}

context(session: KaSession)
private fun checkInnerClassToInterface(
    data: K2PullUpData, member: KtNamedDeclaration, memberSymbol: KaDeclarationSymbol, conflicts: MultiMap<PsiElement, String>
) {
    if (data.isInterfaceTarget && memberSymbol is KaNamedClassSymbol && memberSymbol.isInner) {
        val message = KotlinBundle.message(
            "text.inner.class.0.cannot.be.moved.to.interface",
            memberSymbol.renderForConflicts(),
        )
        conflicts.putValue(member, message.capitalize())
    }
}

context(session: KaSession)
private fun checkVisibility(
    data: K2PullUpData, memberInfo: KotlinMemberInfo, memberSymbol: KaDeclarationSymbol, conflicts: MultiMap<PsiElement, String>
) {
    fun reportConflictIfAny(targetSymbol: KaDeclarationSymbol) {
        if (targetSymbol.visibility == KaSymbolVisibility.PUBLIC || targetSymbol.visibility == KaSymbolVisibility.LOCAL) return
        if (targetSymbol.psi in data.membersToMove.associateWith { it.symbol.psi }) return
        val target = targetSymbol.sourcePsi<PsiElement>() ?: return

        val targetElement = target as? PsiNamedElement ?: return
        if (!targetElement.isVisibleTo(data.targetClass)) {
            val message = RefactoringBundle.message(
                "0.uses.1.which.is.not.accessible.from.the.superclass",
                memberSymbol.renderForConflicts(),
                targetSymbol.renderForConflicts(),
            )
            conflicts.putValue(target, message.capitalize())
        }
    }

    val member = memberInfo.member
    val childrenToCheck = memberInfo.getChildrenToAnalyze()
    if (memberInfo.isToAbstract && member is KtCallableDeclaration) {
        if (member.typeReference == null) {
            (memberSymbol as KaCallableSymbol).returnType.let { returnType ->
                val typeInTargetClass = data.getSourceToTargetClassSubstitutor().substitute(returnType)
                val symbolToCheck = typeInTargetClass.expandedSymbol
                if (symbolToCheck != null) {
                    reportConflictIfAny(symbolToCheck)
                }
            }
        }
    }

    childrenToCheck.forEach { children ->
        children.accept(object : KtTreeVisitorVoid() {
            override fun visitReferenceExpression(expression: KtReferenceExpression) {
                super.visitReferenceExpression(expression)

                expression.references.flatMap { (it as? KtReference)?.resolveToSymbols() ?: emptyList() }
                    .filterIsInstance<KaDeclarationSymbol>().forEach { reportConflictIfAny(it) }
            }
        })
    }
}

context(session: KaSession)
internal fun collectConflicts(
    sourceClass: KtClassOrObject,
    targetClass: PsiNamedElement,
    memberInfos: List<KotlinMemberInfo>,
    conflicts: MultiMap<PsiElement, String>,
) {
    val declarationInfos = memberInfos.filterIsInstance<KotlinMemberInfo.Declaration>()
    val pullUpData = K2PullUpData(
        sourceClass, targetClass, declarationInfos.map { it.declaration })

    for (memberInfo in declarationInfos) {
        val member = memberInfo.declaration
        val memberSymbol = member.symbol

        checkClashWithSuperDeclaration(pullUpData, member, memberSymbol, conflicts)
        checkAccidentalOverrides(pullUpData, member, memberSymbol, conflicts)
        checkInnerClassToInterface(pullUpData, member, memberSymbol, conflicts)
        checkFunInterfaceConstraints(pullUpData, memberInfo, memberSymbol, conflicts)
        checkVisibility(pullUpData, memberInfo, memberSymbol, conflicts)
    }
    checkVisibilityInAbstractedMembers(memberInfos, conflicts)
}

/**
 * A constructor property that goes to a Java class adds a parameter to the constructor that the source class calls. Each other call of
 * that constructor gets no argument for it. Call it outside of an analysis: it searches the calls.
 *
 * For example, `class B(val n: Int) : A()`, `class C : A()` and `new A()` give the conflict on `n`, as `C` and `new A()` do not compile
 * after the move.
 */
internal fun checkOtherJavaConstructorCalls(
    sourceClass: KtClassOrObject,
    targetClass: PsiNamedElement,
    memberInfos: List<KotlinMemberInfo>,
    conflicts: MultiMap<PsiElement, String>,
) {
    if (targetClass !is PsiClass) return
    val parameter = memberInfos.firstNotNullOfOrNull { info ->
        (info.member as? KtParameter)?.takeIf { it.canMoveMemberToJavaClass(targetClass, null) }
    } ?: return
    val data = K2PullUpData(sourceClass, targetClass, emptyList())
    val superConstructor = findJavaSuperConstructor(data) ?: return
    val superEntry = analyze(sourceClass) { data.getSuperEntryForTargetClass() } ?: return
    val constructor = superConstructor.constructor
    val hasOtherCall = if (constructor != null) {
        !MethodReferencesSearch.search(constructor, constructor.useScope, true).forEach(Processor { reference ->
            PsiTreeUtil.isAncestor(superEntry, reference.element, false)
        })
    } else {
        // The default constructor has no PSI: a subclass calls it, and so does a call of the class.
        val hasOtherSubclass = !ClassInheritorsSearch.search(targetClass, false).forEach(Processor { it.unwrapped == sourceClass })
        hasOtherSubclass || !ReferencesSearch.search(targetClass).forEach(Processor { reference ->
            val element = reference.element
            val parent = element.parent
            val isCall = parent is PsiNewExpression || (parent is KtCallExpression && parent.calleeExpression == element)
            !isCall || PsiTreeUtil.isAncestor(superEntry, element, false)
        })
    }
    if (!hasOtherCall) return
    val message = KotlinBundle.message(
        "text.constructor.of.0.gets.parameter.1.other.calls.get.no.argument",
        targetClass.name ?: "",
        parameter.name ?: ""
    )
    conflicts.putValue(parameter, message)
}

/**
 * Reports each chosen member that the move to a Java class leaves in the source class, so the user does not get a run that ignores it.
 * Call it outside of an analysis: it searches the usages.
 *
 * For example, the move to the Java class `A` keeps two members in `B`:
 * - `private val x = 1` that `B` does not use, because only a used private property moves;
 * - `n` of `class B(val n: Int) : A("x")` with `A(String... rest)`, because the parameter would go before the arguments of the vararg.
 */
internal fun checkMembersThatStayInSource(
    sourceClass: KtClassOrObject,
    targetClass: PsiNamedElement,
    memberInfos: List<KotlinMemberInfo>,
    conflicts: MultiMap<PsiElement, String>,
) {
    if (targetClass !is PsiClass) return
    val data = K2PullUpData(sourceClass, targetClass, emptyList())
    val hasSuperConstructor by lazy(LazyThreadSafetyMode.NONE) { findJavaSuperConstructor(data) != null }
    for (info in memberInfos) {
        val declarationInfo = info as? KotlinMemberInfo.Declaration ?: continue
        val member = declarationInfo.declaration
        if (member !is KtProperty && member !is KtParameter) continue
        if (!member.canMoveMemberToJavaClass(targetClass, declarationInfo.javaLiteralInitializerText, declarationInfo.hasJavaGetter)) continue
        val message = when {
            !declarationInfo.hasJavaGetter && !willBeUsedInSourceClass(member, sourceClass, emptyList()) ->
                KotlinBundle.message("text.private.property.0.stays.in.1.because.it.is.not.used", member.name ?: "", sourceClass.name ?: "")

            member is KtParameter && !hasSuperConstructor ->
                KotlinBundle.message(
                    "text.constructor.property.0.stays.in.1.because.no.constructor.of.2.gets.it",
                    member.name ?: "",
                    sourceClass.name ?: "",
                    targetClass.name ?: "",
                )

            else -> continue
        }
        conflicts.putValue(member, message)
    }
}

context(session: KaSession)
internal fun checkVisibilityInAbstractedMembers(
    memberInfos: List<KotlinMemberInfo>,
    conflicts: MultiMap<PsiElement, String>,
) {
    val membersToMove = ArrayList<KtNamedDeclaration>()
    val membersToAbstract = ArrayList<KtNamedDeclaration>()

    for (memberInfo in memberInfos.filterIsInstance<KotlinMemberInfo.Declaration>()) {
        val member = memberInfo.declaration
        (if (memberInfo.isToAbstract) membersToAbstract else membersToMove).add(member)
    }

    for (member in membersToAbstract) {
        val memberSymbol = member.symbol
        member.forEachDescendantOfType<KtSimpleNameExpression> {
            val target = it.mainReference.resolve() as? KtNamedDeclaration ?: return@forEachDescendantOfType
            if (!target.willBeMoved(membersToMove)) return@forEachDescendantOfType
            if (target.hasModifier(KtTokens.PRIVATE_KEYWORD)) {
                val targetSymbol = target.symbol
                val memberText = memberSymbol.renderForConflicts()
                val targetText = targetSymbol.renderForConflicts()
                val message = KotlinBundle.message("text.0.uses.1.which.will.not.be.accessible.from.subclass", memberText, targetText)
                conflicts.putValue(target, message.capitalize())
            }
        }
    }
}

context(session: KaSession)
private fun checkFunInterfaceConstraints(
    data: K2PullUpData,
    memberInfo: KotlinMemberInfo,
    memberSymbol: KaDeclarationSymbol,
    conflicts: MultiMap<PsiElement, String>,
) {
    val memberName = memberSymbol.name?.takeIf {
        memberSymbol.modality == KaSymbolModality.ABSTRACT || memberInfo.isToAbstract
    } ?: return

    val targetClassSymbol = (data.targetClass as? KtClassOrObject)?.classSymbol as? KaNamedClassSymbol ?: return
    if (!targetClassSymbol.isFun) return

    val key = when (memberSymbol) {
        is KaPropertySymbol -> "text.fun.interface.cannot.have.abstract.properties"
        is KaFunctionSymbol ->
            if (targetClassSymbol.hasSingleAbstractFunction()) "text.fun.interface.must.have.one.abstract.function" else null

        else -> null
    } ?: return

    val message = KotlinBundle.message(key, memberName, targetClassSymbol.name)

    conflicts.putValue(memberInfo.member, message.capitalize())
}

context(_: KaSession)
private fun KaNamedClassSymbol.hasSingleAbstractFunction(): Boolean =
    memberScope.callables
        .filterIsInstance<KaFunctionSymbol>()
        .count { it.modality == KaSymbolModality.ABSTRACT } == 1
