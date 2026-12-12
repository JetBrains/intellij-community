// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce.extractionEngine

import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.parentOfType
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.expressions.returnType
import org.jetbrains.kotlin.analysis.api.rendering.KaPiece
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.pushEmpty
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaAnonymousObjectSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.findClass
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaIntersectionType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.allSupertypes
import org.jetbrains.kotlin.analysis.api.types.builtinTypes
import org.jetbrains.kotlin.analysis.api.types.commonSupertype
import org.jetbrains.kotlin.analysis.api.types.isFunctionType
import org.jetbrains.kotlin.analysis.api.types.isSuspendFunctionType
import org.jetbrains.kotlin.analysis.api.types.semanticallyEquals
import org.jetbrains.kotlin.analysis.api.types.typeCreation.typeCreator
import org.jetbrains.kotlin.analysis.api.visibility.createUseSiteVisibilityChecker
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.Parameter
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.IExtractionData
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.IParameter
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.OutputValue
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.TypeDescriptor
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.TypeParameter
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.collectRelevantConstraints
import org.jetbrains.kotlin.idea.util.withQualifiedNames
import org.jetbrains.kotlin.idea.util.withShortDenotableSupertypes
import org.jetbrains.kotlin.idea.util.withTypeApproximation
import org.jetbrains.kotlin.idea.util.withoutFunctionTypeParameterNames
import org.jetbrains.kotlin.idea.util.withoutPrimaryConstructorPropertyDeclarations
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtDeclarationWithReturnType
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtTypeParameter
import org.jetbrains.kotlin.psi.KtTypeParameterListOwner
import org.jetbrains.kotlin.types.Variance

private val MESSAGE_RENDERER: KaRenderer = KaRenderer.withShortDenotableSupertypes.copy {
    pushEmpty(KaPiece.ClassBody)
    pushEmpty(KaPiece.PropertyInitializer)
    pushEmpty(KaPiece.ValueParameterDefaultValue)
    withoutPrimaryConstructorPropertyDeclarations()
}

class KotlinTypeDescriptor(private val data: IExtractionData) : TypeDescriptor<KaType> {
    override fun KaType.isMeaningful(): Boolean =
        analyze(data.commonParent) {
            !this@isMeaningful.semanticallyEquals(builtinTypes.unit) && !this@isMeaningful.semanticallyEquals(builtinTypes.nothing)
        }

    override fun KaType.isError(): Boolean {
        return this is KaErrorType
    }

    override val booleanType: KaType = analyze(data.commonParent) { builtinTypes.boolean }

    override val unitType: KaType = analyze(data.commonParent) { builtinTypes.unit }
    override val nothingType: KaType = analyze(data.commonParent) { builtinTypes.nothing }
    override val nullableAnyType: KaType = analyze(data.commonParent) { builtinTypes.nullableAny }

    override fun createListType(argTypes: List<KaType>): KaType {
        return analyze(data.commonParent) {
            typeCreator.classType(StandardClassIds.List) {
                invariantTypeArgument {
                    if (argTypes.isNotEmpty()) argTypes.commonSupertype else builtinTypes.nullableAny
                }
            }
        }
    }

    override fun createTuple(outputValues: List<OutputValue<KaType>>): KaType {
        analyze(data.commonParent) {
            val boxingClass = when (outputValues.size) {
                1 -> return approximateWithResolvableType(outputValues.first().valueType, data.commonParent) ?: builtinTypes.any
                2 -> findClass(ClassId(StandardClassIds.BASE_KOTLIN_PACKAGE, Name.identifier("Pair")))!!
                3 -> findClass(ClassId(StandardClassIds.BASE_KOTLIN_PACKAGE, Name.identifier("Triple")))!!
                else -> return builtinTypes.unit
            }
            return typeCreator.classType(boxingClass) {
                // All excessive type arguments are ignored, so it's safe to directly pass all elements of [outputValues]
                outputValues.forEach { value ->
                    invariantTypeArgument(value.valueType)
                }
            }
        }
    }

    override fun returnType(ktNamedDeclaration: KtNamedDeclaration): KaType =
        analyze(data.commonParent) { (ktNamedDeclaration as KtDeclarationWithReturnType).returnType }

    override fun renderForMessage(ktNamedDeclaration: KtNamedDeclaration): String {
        return analyze(data.commonParent) {
            MESSAGE_RENDERER.renderToString(ktNamedDeclaration.symbol)
        }
    }

    override fun renderForMessage(param: IParameter<KaType>): String {
        val descriptor = (param as Parameter).originalDescriptor
        return if (descriptor is KtNamedDeclaration) {
            renderForMessage(descriptor)
        } else descriptor.name ?: descriptor.text

    }

    override fun renderTypeWithoutApproximation(kotlinType: KaType): String {
        return analyze(data.commonParent) {
            KaRenderer.withQualifiedNames.renderToString(kotlinType)
        }
    }

    override fun typeArguments(ktType: KaType): List<KaType> {
        analyze(data.commonParent) {
            return (ktType as? KaClassType)?.typeArguments?.mapNotNull { it.type } ?: emptyList()
        }
    }

    override fun renderType(
        type: KaType, isReceiver: Boolean, variance: Variance
    ): String = analyze(data.commonParent) {
        val renderer = KaRenderer.withQualifiedNames.copy {
            withTypeApproximation(variance)
            withoutFunctionTypeParameterNames()
        }
        val renderType = renderer.renderToString(type)
        if ((type.isFunctionType || type.isSuspendFunctionType) && isReceiver) "($renderType)" else renderType
    }

    override fun isResolvableInScope(
        typeToCheck: KaType,
        typeParameters: MutableSet<TypeParameter>,
    ): Boolean {
        return analyze(data.commonParent) {
            val scope = data.targetSibling

            fun collectTypeParametersOutOfScope(type: KaType) {
                when (type) {
                    is KaTypeParameterType -> {
                        val typeParameter = type.symbol.psi as? KtTypeParameter ?: return
                        val typeParameterListOwner = typeParameter.parentOfType<KtTypeParameterListOwner>()
                        if (typeParameterListOwner == null || !PsiTreeUtil.isAncestor(typeParameterListOwner, scope, true)) {
                            typeParameters.add(TypeParameter(typeParameter, typeParameter.collectRelevantConstraints()))
                        }
                    }

                    is KaClassType -> {
                        (type.symbol as? KaAnonymousObjectSymbol)?.superTypes?.forEach(::collectTypeParametersOutOfScope)
                        type.typeArguments.forEach { argument -> argument.type?.let(::collectTypeParametersOutOfScope) }
                    }

                    is KaDefinitelyNotNullType -> collectTypeParametersOutOfScope(type.original)
                    else -> {}
                }
            }

            if (!isResolvableInScope(typeToCheck, scope)) return@analyze false
            collectTypeParametersOutOfScope(typeToCheck)
            true
        }
    }
}

/**
 * Checks whether a given type is resolvable within a scope.
 *
 * @return true if [typeToCheck] doesn't contain unresolved components in the scope of [scope] and is "denotable"
 */
context(_: KaSession)
fun isResolvableInScope(
    typeToCheck: KaType,
    scope: PsiElement,
): Boolean {
   return getUnResolvableInScope(typeToCheck, scope) == null
}

/**
 * Checks whether [typeToCheck] contains a type parameter whose owner does not contain [scope].
 * The owner itself is in the scope of its type parameters, so [scope] can be the owner.
 */
context(_: KaSession)
fun hasTypeParametersOutOfScope(
    typeToCheck: KaType,
    scope: PsiElement,
): Boolean = when (typeToCheck) {
    is KaTypeParameterType -> {
        val typeParameter = typeToCheck.symbol.psi as? KtTypeParameter
        val typeParameterListOwner = typeParameter?.parentOfType<KtTypeParameterListOwner>()
        typeParameter != null && (typeParameterListOwner == null || !PsiTreeUtil.isAncestor(typeParameterListOwner, scope, false))
    }

    is KaClassType ->
        (typeToCheck.symbol as? KaAnonymousObjectSymbol)?.superTypes?.any { hasTypeParametersOutOfScope(it, scope) } == true ||
                typeToCheck.typeArguments.any { argument -> argument.type?.let { hasTypeParametersOutOfScope(it, scope) } == true }

    is KaDefinitelyNotNullType -> hasTypeParametersOutOfScope(typeToCheck.original, scope)
    else -> false
}

context(_: KaSession)
fun getUnResolvableInScope(
    typeToCheck: KaType,
    scope: PsiElement,
    classAccessibilityChecker: (KaClassLikeSymbol) -> Boolean = { true }
): KaType? {
    require(scope.containingFile is KtFile)
    if (typeToCheck is KaTypeParameterType) return null
    if (typeToCheck is KaClassType) {

        val classSymbol = typeToCheck.symbol
        val unresolvedInSuperType = (classSymbol as? KaAnonymousObjectSymbol)?.superTypes?.firstNotNullOfOrNull {
            getUnResolvableInScope(
                it,
                scope,
                classAccessibilityChecker
            )
        }
        if (unresolvedInSuperType != null) {
            return unresolvedInSuperType
        }

        if (classSymbol.classId == null) {
            //because org.jetbrains.kotlin.fir.FirVisibilityChecker.Default always return true for local classes,
            //let's be pessimistic here and prohibit local classes completely
            return typeToCheck
        }

        if (!classAccessibilityChecker(classSymbol)) {
            return typeToCheck
        }

        val fileSymbol = (scope.containingFile as KtFile).symbol
        if (!createUseSiteVisibilityChecker(fileSymbol, receiverExpression = null, scope).isVisible(classSymbol)) {
            return typeToCheck
        }

        val unresolvedInTypeArguments = typeToCheck.typeArguments.mapNotNull { it.type }.firstNotNullOfOrNull {
            getUnResolvableInScope(it, scope, classAccessibilityChecker)
        }
        if (unresolvedInTypeArguments != null) {
            return unresolvedInTypeArguments
        }
    }
    if (typeToCheck is KaErrorType) {
        return typeToCheck
    }
    if (typeToCheck is KaIntersectionType) {
        return typeToCheck
    }
    if (typeToCheck is KaDefinitelyNotNullType) {
        val unresolvedOriginal = getUnResolvableInScope(typeToCheck.original, scope, classAccessibilityChecker)
        if (unresolvedOriginal != null) {
            return unresolvedOriginal
        }
    }
    return null
}


context(_: KaSession)
fun approximateWithResolvableType(type: KaType?, scope: PsiElement): KaType? {
    if (type == null) return null
    if (!(type is KaClassType && type.symbol is KaAnonymousObjectSymbol)
        && isResolvableInScope(type, scope)
    ) return type
    return type.allSupertypes.firstOrNull {
        isResolvableInScope(it, scope)
    }
}