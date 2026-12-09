// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pullUp

import com.intellij.codeInsight.AnnotationUtil
import com.intellij.codeInsight.NullableNotNullManager
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiParameter
import com.intellij.psi.PsiPrimitiveType
import com.intellij.psi.PsiStatement
import com.intellij.psi.PsiSubstitutor
import com.intellij.psi.PsiType
import com.intellij.psi.PsiTypes
import com.intellij.psi.PsiVariable
import com.intellij.psi.TypeAnnotationProvider
import com.intellij.psi.codeStyle.JavaCodeStyleManager
import com.intellij.psi.impl.light.LightField
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.classMembers.MemberInfoBase
import com.intellij.refactoring.memberPullUp.JavaPullUpHelper
import com.intellij.refactoring.memberPullUp.PullUpData
import com.intellij.refactoring.memberPullUp.PullUpHelper
import com.intellij.refactoring.util.RefactoringUtil
import com.intellij.util.containers.reverse
import com.intellij.util.text.UniqueNameGenerator
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.asPsiType
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.resolution.function
import org.jetbrains.kotlin.analysis.api.resolution.single
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.resolution.tryResolveCall
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.signatures.asSignature
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.isSubClassOf
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaSubstitutor
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.isMarkedNullable
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.asJava.getRepresentativeLightMethod
import org.jetbrains.kotlin.asJava.namedUnwrappedElement
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.base.analysis.api.utils.allowAnalysisFromWriteActionInEdt
import org.jetbrains.kotlin.idea.base.analysis.api.utils.shortenReferences
import org.jetbrains.kotlin.idea.base.psi.addSuperType
import org.jetbrains.kotlin.idea.base.psi.appendParameter
import org.jetbrains.kotlin.idea.base.psi.appendValueArgument
import org.jetbrains.kotlin.idea.base.psi.convertImplicitDelegationCallToExplicit
import org.jetbrains.kotlin.idea.base.psi.getOrCreateCompanionObject
import org.jetbrains.kotlin.idea.base.psi.getOrCreatePrimaryConstructor
import org.jetbrains.kotlin.idea.base.psi.insertValueArgumentAfter
import org.jetbrains.kotlin.idea.base.psi.removeModifierKeyword
import org.jetbrains.kotlin.idea.base.psi.removeSuperType
import org.jetbrains.kotlin.idea.base.psi.replaced
import org.jetbrains.kotlin.idea.base.psi.setCallableTypeReference
import org.jetbrains.kotlin.idea.base.psi.setParameterTypeReference
import org.jetbrains.kotlin.idea.base.util.reformatted
import org.jetbrains.kotlin.idea.refactoring.createJavaField
import org.jetbrains.kotlin.idea.refactoring.createJavaMethod
import org.jetbrains.kotlin.idea.refactoring.deleteWithCompanion
import org.jetbrains.kotlin.idea.refactoring.isCompanionMemberOf
import org.jetbrains.kotlin.idea.refactoring.pullUp.addMemberToTarget
import org.jetbrains.kotlin.idea.refactoring.pullUp.canMoveMemberToJavaClass
import org.jetbrains.kotlin.idea.refactoring.pullUp.doAddCallableMember
import org.jetbrains.kotlin.idea.refactoring.pullUp.findJavaLiteralInitializerText
import org.jetbrains.kotlin.idea.refactoring.pullUp.makeAbstract
import org.jetbrains.kotlin.idea.refactoring.pullUp.toKtDeclarationWrapperAware
import org.jetbrains.kotlin.idea.refactoring.pullUp.willBeUsedInSourceClass
import org.jetbrains.kotlin.idea.refactoring.rename.KotlinRenameRefactoringSupport
import org.jetbrains.kotlin.idea.util.withQualifiedNames
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.Name.identifier
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.KtSuperTypeEntry
import org.jetbrains.kotlin.psi.KtSuperTypeListEntry
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.parameterIndex
import org.jetbrains.kotlin.resolution.KtResolvableCall

internal val MODIFIERS_TO_LIFT_IN_SUPERCLASS = listOf(KtTokens.PRIVATE_KEYWORD)
internal val MODIFIERS_TO_LIFT_IN_INTERFACE = listOf(KtTokens.PRIVATE_KEYWORD, KtTokens.PROTECTED_KEYWORD, KtTokens.INTERNAL_KEYWORD)

internal val CONSTRUCTOR_VAL_VAR_MODIFIERS = listOf(
    KtTokens.OPEN_KEYWORD,
    KtTokens.FINAL_KEYWORD,
    KtTokens.OVERRIDE_KEYWORD,
    KtTokens.PUBLIC_KEYWORD,
    KtTokens.INTERNAL_KEYWORD,
    KtTokens.PROTECTED_KEYWORD,
    KtTokens.PRIVATE_KEYWORD,
    KtTokens.LATEINIT_KEYWORD
)

internal class K2PullUpHelper(
    private val javaData: PullUpData,
    private val data: K2PullUpData,
) : PullUpHelper<MemberInfoBase<PsiMember>> {
    private val initializers = K2PullUpInitializers(data)

    /** The light class of the source class. It is read before the first move, as [findPsiClass] needs the PSI that the run did not change. */
    private val sourcePsiClass = data.sourceClass.findPsiClass()

    private var dummyField: PsiField? = null

    private fun addMovedMember(newMember: KtNamedDeclaration) {
        if (newMember is KtProperty) {
            // Add dummy light field since PullUpProcessor won't invoke moveFieldInitializations() if no PsiFields are present
            if (dummyField == null) {
                val factory = JavaPsiFacade.getElementFactory(newMember.project)
                val dummyField = object : LightField(
                    newMember.manager,
                    factory.createField("dummy", PsiTypes.booleanType()),
                    factory.createClass("Dummy"),
                ) {
                    // Prevent processing by JavaPullUpHelper
                    override fun getLanguage(): KotlinLanguage = KotlinLanguage.INSTANCE
                }
                javaData.movedMembers.add(dummyField)
            }
        }

        when (newMember) {
            is KtProperty, is KtNamedFunction -> {
                newMember.getRepresentativeLightMethod()?.let { javaData.movedMembers.add(it) }
            }

            is KtClassOrObject -> {
                newMember.toLightClass()?.let { javaData.movedMembers.add(it) }
            }
        }
    }

    override fun setCorrectVisibility(info: MemberInfoBase<PsiMember>) {
        val member = info.member.namedUnwrappedElement as? KtNamedDeclaration ?: return
        val changes = findVisibilityChanges(member, info.isToAbstract, data.sourceClass, data)
        applyVisibilityChanges(member, data.isInterfaceTarget, changes)
    }

    override fun encodeContextInfo(info: MemberInfoBase<PsiMember>): Unit = Unit

    private fun moveSuperInterface(member: KtSuperTypeEntry, substitutor: PsiSubstitutor) {
        val realMemberPsi = allowAnalysisFromWriteActionInEdt(member) {
            member.typeReference?.type?.expandedSymbol?.psi ?: return
        }
        val targetAlreadyInheritsInterface = allowAnalysisFromWriteActionInEdt(member) {
            val classSymbol = member.typeReference?.type?.expandedSymbol ?: return
            data.getTargetClassSymbol().isSubClassOf(classSymbol)
        }
        when (data.targetClass) {
            is KtClass -> {
                allowAnalysisFromWriteActionInEdt(data.sourceClass) {
                    addSuperTypeEntry(
                        member,
                        data.targetClass,
                        data.getSourceToTargetClassSubstitutor(),
                    )
                }
                data.sourceClass.removeSuperType(member)
            }

            is PsiClass -> {
                val sourcePsiClass = sourcePsiClass ?: return
                val superTypeForTarget = findJavaSuperTypeForTarget(member, sourcePsiClass, realMemberPsi, substitutor) ?: return

                data.sourceClass.removeSuperType(member)

                if (targetAlreadyInheritsInterface) return

                addJavaSuperType(data.targetClass, superTypeForTarget.canonicalText)
            }
        }
        return
    }

    private fun moveToJavaClass(member: KtNamedDeclaration, substitutor: PsiSubstitutor) {
        if (data.targetClass !is PsiClass) return
        if (member is KtParameter) {
            val superConstructor = findJavaSuperConstructor(data) ?: return
            val field = createJavaMember(member, data.sourceClass, data.targetClass, substitutor) as? PsiField ?: return
            val parameterIndex = addParameterToJavaConstructor(field, data.targetClass, superConstructor.constructor).parameterIndex
            passParameterToSuperCall(data, member, parameterIndex)
            return
        }
        createJavaMember(member, data.sourceClass, data.targetClass, substitutor) ?: return
        removeMemberMovedToJavaClass(member)
    }

    override fun move(info: MemberInfoBase<PsiMember>, substitutor: PsiSubstitutor) {
        val member = info.member.toKtDeclarationWrapperAware(data.sourceClass) ?: return

        if (member is KtSuperTypeEntry && info.overrides != null) {
            moveSuperInterface(member, substitutor)
            return
        }
        if (member !is KtNamedDeclaration) return

        val targetClass = data.targetClass
        if (targetClass is PsiClass) {
            moveToJavaClass(member, substitutor)
            return
        } else if (targetClass !is KtClass) return

        val markedElements = allowAnalysisFromWriteActionInEdt(member) {
            markElements(
                member,
                data.sourceClass,
                targetClass,
                data.getSourceToTargetClassSubstitutor(),
                movedMembers = data.membersToMove,
            ) + markTypeReferences(member)
        }
        val memberCopy = member.copy() as KtNamedDeclaration

        fun moveClassOrObject(member: KtClassOrObject, memberCopy: KtClassOrObject): KtClassOrObject {
            if (data.isInterfaceTarget) {
                memberCopy.removeModifierKeyword(KtTokens.INNER_KEYWORD)
            }

            val movedMember = addMemberToTarget(memberCopy, targetClass) as KtClassOrObject
            member.deleteWithCompanion()
            return movedMember
        }

        fun moveCallableMember(member: KtCallableDeclaration, memberCopy: KtCallableDeclaration): KtCallableDeclaration {
            val movedMember: KtCallableDeclaration
            val clashingSuper = allowAnalysisFromWriteActionInEdt(member) {
                fixOverrideAndGetClashingSuper(data, member, memberCopy)
            }

            val psiFactory = KtPsiFactory(member.project)

            val originalIsAbstract = member.hasModifier(KtTokens.ABSTRACT_KEYWORD)
            val toAbstract = isMovedToAbstract(info.isToAbstract, member, data)

            val classToAddTo =
                if (member.isCompanionMemberOf(data.sourceClass)) targetClass.getOrCreateCompanionObject() else targetClass

            if (toAbstract) {
                if (!originalIsAbstract) {
                    val renderedType = allowAnalysisFromWriteActionInEdt(member) {
                        computeAndRenderReturnType(
                            member.symbol as KaCallableSymbol,
                            memberCopy,
                            data.getSourceToTargetClassSubstitutor(),
                        )
                    }
                    if (renderedType != null) {
                        memberCopy.setCallableTypeReference(KtPsiFactory(member.project).createType(renderedType))
                    }
                    makeAbstract(memberCopy, targetClass)
                }

                movedMember = doAddCallableMember(memberCopy, clashingSuper, classToAddTo)
                if (member.typeReference == null) {
                    movedMember.typeReference?.let(::shortenReferences)
                }
                if (movedMember.nextSibling.anyDescendantOfType<PsiComment>()) {
                    movedMember.parent.addAfter(psiFactory.createNewLine(), movedMember)
                }

                removeOriginalMemberOrAddOverride(member)
            } else {
                movedMember = doAddCallableMember(memberCopy, clashingSuper, classToAddTo)
                if (member is KtParameter && movedMember is KtParameter) {
                    passParameterToSuperCall(data, member, movedMember.parameterIndex())
                } else {
                    member.deleteWithCompanion()
                }
            }

            if (originalIsAbstract && data.isInterfaceTarget) {
                movedMember.removeModifierKeyword(KtTokens.ABSTRACT_KEYWORD)
            }

            if (movedMember.hasModifier(KtTokens.ABSTRACT_KEYWORD)) {
                targetClass.makeAbstract()
            }
            return movedMember
        }

        try {
            val movedMember = when (member) {
                is KtCallableDeclaration -> moveCallableMember(member, memberCopy as KtCallableDeclaration)
                is KtClassOrObject -> moveClassOrObject(member, memberCopy as KtClassOrObject)
                else -> return
            }

            movedMember.modifierList?.reformatted()

            applyMarking(movedMember, targetClass)
            rebindTypeReferences(movedMember, data.membersToMove)
            addMovedMember(movedMember)
        } finally {
            clearMarking(markedElements)
        }
    }

    override fun postProcessMember(member: PsiMember) {
        val declaration = member.unwrapped as? KtNamedDeclaration ?: return
        KotlinRenameRefactoringSupport.getInstance().dropOverrideKeywordIfNecessary(declaration)
    }

    override fun moveFieldInitializations(movedFields: LinkedHashSet<PsiField>) {
        val psiFactory = KtPsiFactory(data.sourceClass.project)

        fun addUsedParameters(constructorElement: KtElement, usedParameters: List<KtParameter>) {
            if (usedParameters.isEmpty()) return
            val constructor: KtConstructor<*> = when (constructorElement) {
                is KtConstructor<*> -> constructorElement
                is KtClass -> constructorElement.getOrCreatePrimaryConstructor()
                else -> return
            }

            with(constructor.getValueParameterList()!!) {
                usedParameters.forEach {
                    val newParameter = appendParameter(it)

                    val renderedType = analyze(it) {
                        val originalType = it.symbol.returnType
                        val substitutedType = data.getSourceToTargetClassSubstitutor().substitute(originalType)
                        KaRenderer.withQualifiedNames.renderToString(substitutedType)
                    }

                    newParameter.setParameterTypeReference(KtPsiFactory(newParameter.project).createType(renderedType))
                    shortenReferences(newParameter.typeReference!!)
                }
            }
            initializers.targetToSourceConstructors[constructorElement]!!.forEach {
                val superCall: KtCallElement? = when (it) {
                    is KtClassOrObject -> it.getDelegatorToSuperCall()
                    is KtPrimaryConstructor -> it.getContainingClassOrObject().getDelegatorToSuperCall()
                    is KtSecondaryConstructor -> {
                        if (it.hasImplicitDelegationCall()) {
                            it.convertImplicitDelegationCallToExplicit(false)
                        } else {
                            it.getDelegationCall()
                        }
                    }

                    else -> null
                }
                superCall?.valueArgumentList?.let { args ->
                    usedParameters.forEach { parameter ->
                        args.appendValueArgument(psiFactory.createArgument(psiFactory.createExpression(parameter.name ?: "_")))
                    }
                }
            }
        }

        for ((constructorElement, propertyToInitializerInfo) in initializers.targetConstructorToPropertyInitializerInfoMap.entries) {
            for (movedInitializer in orderMovedInitializers(propertyToInitializerInfo)) {
                val info = movedInitializer.info

                allowAnalysisFromWriteActionInEdt(constructorElement) {
                    addUsedParameters(constructorElement, movedInitializer.addedParameters)
                }

                info.initializer?.let {
                    val body = constructorElement.getConstructorBodyBlock()
                    if (body != null) addInitializerStatement(body, it)
                }
                info.elementsToRemove.forEach { it.delete() }
            }
        }
    }

    override fun updateUsage(element: PsiElement): Unit = Unit
}

context(session: KaSession)
internal fun isSubClassOf(
    subClass: KaDeclarationSymbol?,
    superClass: KaDeclarationSymbol?,
): Boolean = subClass is KaClassSymbol && superClass is KaClassSymbol && subClass.isSubClassOf(superClass)

context(session: KaSession)
private fun addSuperTypeEntry(
    delegator: KtSuperTypeListEntry,
    targetClass: KtClassOrObject,
    substitutor: KaSubstitutor,
) {
    val newSpecifier = createSuperTypeEntryForAddition(delegator, targetClass, substitutor) ?: return
    shortenReferences(targetClass.addSuperType(newSpecifier))
}

/**
 * The Java part of the move of a Kotlin member to a Java class: it adds the Java member to [targetClass] and does not change the Kotlin
 * source. [removeMemberMovedToJavaClass] changes the source.
 *
 * For example, `val x = 1` of `class B : A()` adds `public final int x = 1;` to the Java class `A`. A function adds an abstract method and
 * makes the class abstract.
 *
 * @return the new Java member, or null if the member does not move
 */
internal fun createJavaMember(
    member: KtNamedDeclaration,
    sourceClass: KtClassOrObject,
    targetClass: PsiClass,
    substitutor: PsiSubstitutor,
): PsiMember? {
    val javaLiteralInitializerText = (member as? KtProperty)?.let { property ->
        allowAnalysisFromWriteActionInEdt(property) { property.findJavaLiteralInitializerText() }
    }
    if (!member.canMoveMemberToJavaClass(targetClass, javaLiteralInitializerText)) return null

    val project = member.project
    val elementFactory = JavaPsiFacade.getElementFactory(project)
    val lightMethod = member.getRepresentativeLightMethod()

    val movedMember = when (member) {
        is KtProperty, is KtParameter -> {
            // A private property has no getter light method. Only a used one moves, as the legacy helper lifts only a used one.
            val privateFieldType = if (lightMethod == null) {
                if (!willBeUsedInSourceClass(member, sourceClass, emptyList())) return null
                findJavaFieldType(member) ?: return null
            } else {
                null
            }
            val newType = substitutor.substitute(privateFieldType?.type ?: lightMethod!!.returnType)
            val newField = if (privateFieldType == null) {
                createJavaField(member, targetClass)
            } else {
                createJavaFieldOfPrivateProperty(member, targetClass, privateFieldType)
            }
            newField.typeElement?.let { typeElement ->
                typeElement.replace(
                    elementFactory.createTypeElement(newType.annotate {
                        typeElement.annotations
                    })
                )
            }
            javaLiteralInitializerText?.let {
                newField.initializer = elementFactory.createExpressionFromText(it, newField)
            }
            if (member.isCompanionMemberOf(sourceClass)) {
                newField.modifierList?.setModifierProperty(PsiModifier.STATIC, true)
            }
            newField
        }

        is KtNamedFunction -> {
            lightMethod!!
            val newReturnType = substitutor.substitute(lightMethod.returnType)
            val newParameterTypes = lightMethod.parameterList
                .parameters
                .map { substitutor.substitute(it.type) }
            val objectType = PsiType.getJavaLangObject(PsiManager.getInstance(project), GlobalSearchScope.allScope(project))
            val newTypeParameterBounds = lightMethod.typeParameters.map {
                it.superTypes.map { type -> substitutor.substitute(type) as? PsiClassType ?: objectType }
            }
            val newMethod = createJavaMethod(member, targetClass)
            RefactoringUtil.makeMethodAbstract(targetClass, newMethod)
            newMethod.returnTypeElement?.let { returnTypeElement ->
                returnTypeElement.replace(
                    elementFactory.createTypeElement(newReturnType.annotate {
                        returnTypeElement.annotations
                    })
                )
            }

            newMethod.parameterList.parameters.zip(newParameterTypes) { parameter, newParameterType ->
                parameter.typeElement?.replace(
                    elementFactory.createTypeElement(newParameterType.annotate {
                        parameter.type.annotations
                    })
                )
            }
            newMethod.typeParameters.forEachIndexed { i, typeParameter ->
                typeParameter.extendsList.referenceElements.forEachIndexed { j, referenceElement ->
                    referenceElement.replace(elementFactory.createReferenceElementByType(newTypeParameterBounds[i][j]))
                }
            }
            if (!targetClass.isInterface && !targetClass.hasModifierProperty(PsiModifier.ABSTRACT)) {
                targetClass.modifierList?.setModifierProperty(PsiModifier.ABSTRACT, true)
            }
            newMethod
        }

        else -> return null
    }
    JavaCodeStyleManager.getInstance(project).shortenClassReferences(movedMember)
    return movedMember
}

/**
 * The Kotlin part of the move of a constructor property: the parameter loses `val` and its modifiers, and the call of the super
 * constructor gets the parameter as an argument.
 *
 * For example, `class B(val n: Int) : A(1)` and the target constructor `A(int a, int n)` give `class B(n: Int) : A(1, n)`.
 *
 * @param parameterIndex the place that the moved parameter has in the constructor of the target class
 */
internal fun passParameterToSuperCall(data: K2PullUpData, member: KtParameter, parameterIndex: Int) {
    val psiFactory = KtPsiFactory(member.project)
    removeConstructorPropertyKeywords(member)

    allowAnalysisFromWriteActionInEdt(data.sourceClass) {
        val superEntry: KtSuperTypeListEntry? = data.getSuperEntryForTargetClass()
        val superResolvedCall = (superEntry as? KtResolvableCall)?.tryResolveCall()?.single?.function
        if (superResolvedCall != null) {
            val superCall = if (superEntry !is KtSuperTypeCallEntry || superEntry.valueArgumentList == null) {
                superEntry.replaced(psiFactory.createSuperTypeCallEntry("${superEntry.text}()"))
            } else superEntry
            val argumentList = superCall.valueArgumentList!!

            val prevParameterSymbol = superResolvedCall.symbol.valueParameters.getOrNull(parameterIndex - 1)


            val prevArgument = prevParameterSymbol?.asSignature()?.let { prevParameterSignature ->
                superResolvedCall.valueArgumentMapping.reverse()[prevParameterSignature]
            }?.parent as? KtValueArgument
            val newArgumentName =
                if (prevArgument != null && prevArgument.isNamed()) identifier(member.name!!) else null
            val newArgument = psiFactory.createArgument(psiFactory.createExpression(member.name!!), newArgumentName)
            if (prevArgument == null) {
                argumentList.appendValueArgument(newArgument)
            } else {
                argumentList.insertValueArgumentAfter(newArgument, prevArgument)
            }
        }
    }
}

/** A constructor property becomes a plain parameter. */
internal fun removeConstructorPropertyKeywords(parameter: KtParameter) {
    parameter.valOrVarKeyword?.delete()
    CONSTRUCTOR_VAL_VAR_MODIFIERS.forEach { parameter.removeModifierKeyword(it) }
}

/**
 * The constructor of a Java target class that the call of the super constructor of the source class reaches.
 *
 * @param constructor the constructor; null if the target has none, so the default constructor is the one that the call reaches
 */
internal class JavaSuperConstructor(val constructor: PsiMethod?)

/**
 * @return null if the move of a constructor property to the Java target has no constructor to change: the source class does not call the
 * constructor of the target directly, the call does not resolve, or the constructor has only a vararg parameter (the new parameter would
 * have to go in front of the arguments of the vararg)
 */
internal fun findJavaSuperConstructor(data: K2PullUpData): JavaSuperConstructor? = allowAnalysisFromWriteActionInEdt(data.sourceClass) {
    val superEntry = data.getSuperEntryForTargetClass() ?: return@allowAnalysisFromWriteActionInEdt null
    val resolvedCall = (superEntry as? KtResolvableCall)?.tryResolveCall()?.single?.function
        ?: return@allowAnalysisFromWriteActionInEdt null
    val constructor = resolvedCall.symbol.psi as? PsiMethod
    when {
        constructor == null -> JavaSuperConstructor(null)
        !constructor.isConstructor || constructor.containingClass != data.targetClass -> null
        constructor.parameterList.parameters.singleOrNull()?.isVarArgs == true -> null
        else -> JavaSuperConstructor(constructor)
    }
}

/**
 * The change of a Java constructor for one constructor property.
 *
 * @param constructor the constructor that got the parameter; it is new if the target had none
 * @param parameterIndex the place of the new parameter in [constructor]
 */
internal class JavaConstructorChange(
    val constructor: PsiMethod,
    val parameterIndex: Int,
    val parameter: PsiParameter,
    val statement: PsiStatement,
)

/**
 * Adds a parameter for [field] to [constructor], or to a new constructor if [constructor] is null, and the statement that sets the field.
 * A vararg parameter stays the last one. The parameter gets only the nullability annotations of the field. It gets the name of the field,
 * or a free name if the constructor declares that name already.
 *
 * For example, `A(int a, String... rest)` and the field `n` give `A(int a, int n, String... rest) { this.n = n; }`, and `A(int n)` and
 * the field `n` give `A(int n, int n2) { this.n = n2; }`.
 */
internal fun addParameterToJavaConstructor(field: PsiField, targetClass: PsiClass, constructor: PsiMethod?): JavaConstructorChange {
    val factory = JavaPsiFacade.getElementFactory(field.project)
    val target = constructor ?: JavaPullUpHelper.addConstructor(targetClass)
    val declaredNames = PsiTreeUtil.findChildrenOfType(target, PsiVariable::class.java).mapNotNullTo(HashSet()) { it.name }
    val parameterName = UniqueNameGenerator.generateUniqueName(field.name, declaredNames)
    val parameter = factory.createParameter(parameterName, field.type)
    field.modifierList?.annotations?.forEach { annotation ->
        if (NullableNotNullManager.isNullabilityAnnotation(annotation)) {
            annotation.qualifiedName?.let { parameter.modifierList?.addAnnotation(it) }
        }
    }
    val parameters = target.parameterList.parameters
    val parameterIndex = if (parameters.lastOrNull()?.isVarArgs == true) {
        parameters.size - 1
    } else {
        parameters.size
    }
    val addedParameter = if (parameterIndex == parameters.size) {
        target.parameterList.add(parameter)
    } else {
        target.parameterList.addBefore(parameter, parameters[parameterIndex])
    } as PsiParameter
    JavaCodeStyleManager.getInstance(field.project).shortenClassReferences(addedParameter)
    val statement = target.body!!.add(factory.createStatementFromText("this.${field.name} = $parameterName;", target)) as PsiStatement
    return JavaConstructorChange(target, parameterIndex, addedParameter, statement)
}

/** The Java type of a property that has no getter light method, and the nullability annotation that the getter would have. */
private class JavaFieldType(val type: PsiType, val nullabilityAnnotation: String?)

/**
 * @return the Java type of the property, from the analysis of its Kotlin type, for a property that has no getter light method; null if
 * the type has no Java form
 */
private fun findJavaFieldType(member: KtNamedDeclaration): JavaFieldType? = allowAnalysisFromWriteActionInEdt(member) {
    val kotlinType = (member.symbol as? KaCallableSymbol)?.returnType ?: return@allowAnalysisFromWriteActionInEdt null
    // The annotation of the type is dropped: the field gets the annotation on its declaration, as the getter has it.
    val type = kotlinType.asPsiType(member, allowErrorTypes = false)?.annotate(TypeAnnotationProvider.EMPTY)
        ?: return@allowAnalysisFromWriteActionInEdt null
    val annotation = when {
        type is PsiPrimitiveType -> null
        kotlinType.isMarkedNullable -> AnnotationUtil.NULLABLE
        else -> AnnotationUtil.NOT_NULL
    }
    JavaFieldType(type, annotation)
}

/**
 * The field of a private property. A private property has no getter light method, so the field is `private` and `final` for a `val`, and
 * it gets the nullability annotation that the getter would have. The lift of the visibility, if the source class uses the property,
 * comes after it.
 */
private fun createJavaFieldOfPrivateProperty(member: KtNamedDeclaration, targetClass: PsiClass, fieldType: JavaFieldType): PsiField {
    val factory = JavaPsiFacade.getElementFactory(member.project)
    val field = targetClass.add(factory.createField(member.name!!, fieldType.type)) as PsiField
    val isVariable = when (member) {
        is KtProperty -> member.isVar
        is KtParameter -> member.isMutable
        else -> false
    }
    field.modifierList?.setModifierProperty(PsiModifier.PRIVATE, true)
    if (!isVariable) {
        field.modifierList?.setModifierProperty(PsiModifier.FINAL, true)
    }
    fieldType.nullabilityAnnotation?.let { field.modifierList?.addAnnotation(it) }
    return field
}

/**
 * The Kotlin part of the move of [member] to a Java class: the member goes, or the function stays as an `override`. A constructor property
 * stays a parameter, see [passParameterToSuperCall].
 */
internal fun removeMemberMovedToJavaClass(member: KtNamedDeclaration) {
    when (member) {
        is KtProperty -> member.deleteWithCompanion()
        is KtNamedFunction -> removeOriginalMemberOrAddOverride(member)
        else -> Unit
    }
}

/**
 * The super type of the source class that [member] names, as the Java target class inherits it.
 *
 * @param sourcePsiClass the light class of the source class
 * @return null if the light class of the source has no reference for it
 */
internal fun findJavaSuperTypeForTarget(
    member: KtSuperTypeEntry,
    sourcePsiClass: PsiClass,
    realMemberPsi: PsiElement,
    substitutor: PsiSubstitutor,
): PsiType? {
    val elementFactory = JavaPsiFacade.getElementFactory(member.project)

    val sourceReferenceList = if (sourcePsiClass.isInterface) sourcePsiClass.extendsList else sourcePsiClass.implementsList
    val superRef =
        sourceReferenceList?.referenceElements?.firstOrNull { it.resolve()?.unwrapped == realMemberPsi } ?: return null
    return substitutor.substitute(elementFactory.createType(superRef))
}

/** Adds [superTypeText] to the `implements` list of [targetClass], or to its `extends` list if it is an interface. */
internal fun addJavaSuperType(targetClass: PsiClass, superTypeText: String) {
    val elementFactory = JavaPsiFacade.getElementFactory(targetClass.project)
    val refList = if (targetClass.isInterface) targetClass.extendsList else targetClass.implementsList
    refList?.add(elementFactory.createReferenceFromText(superTypeText, null))
}
