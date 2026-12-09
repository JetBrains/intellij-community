// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeinsights.impl.base

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulSymbols
import org.jetbrains.kotlin.analysis.api.resolution.simple
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPackageSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.containingDeclaration
import org.jetbrains.kotlin.analysis.api.symbols.containingSymbol
import org.jetbrains.kotlin.analysis.api.symbols.directlyOverriddenSymbols
import org.jetbrains.kotlin.analysis.api.symbols.findClass
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaAnnotatedSymbol
import org.jetbrains.kotlin.analysis.api.symbols.receiverType
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.analysis.api.types.varargArrayType
import org.jetbrains.kotlin.config.ApiVersion
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.util.names.FqNames
import org.jetbrains.kotlin.idea.codeinsights.impl.base.inspection.WasExperimentalOptInsNecessityChecker
import org.jetbrains.kotlin.idea.references.readWriteAccess
import org.jetbrains.kotlin.idea.util.resolveSuccessfulExpressionCall
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructorDelegationCall
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyDelegate
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.jetbrains.kotlin.psi.KtTreeVisitor
import org.jetbrains.kotlin.resolve.checkers.OptInNames

private val OLD_EXPERIMENTAL_CLASS_ID = ClassId.topLevel(FqNames.OptInFqNames.OLD_EXPERIMENTAL_FQ_NAME)

/**
 * Gives the opt-in markers that the code of [owner] uses: the markers of the declarations that it refers to, overrides or extends.
 * An `@OptIn` of [owner] with another marker is not necessary.
 *
 * @param excludedEntries the annotation entries of [owner] whose code is not examined, for example, an entry that a change removes.
 */
fun collectUsedOptInMarkers(owner: KtElement, excludedEntries: Set<KtAnnotationEntry> = emptySet()): Set<ClassId> {
    val markerCollector = MarkerCollector(owner.languageVersionSettings.apiVersion)
    owner.accept(OptInMarkerVisitor(excludedEntries), markerCollector)
    return markerCollector.foundMarkers
}

private class MarkerCollector(private val moduleApiVersion: ApiVersion) {
    val foundMarkers: MutableSet<ClassId> = mutableSetOf()

    context(_: KaSession)
    fun collectMarkers(declaration: KtClassOrObject) {
        for (superTypeEntry in declaration.superTypeListEntries) {
            val superClassSymbol = superTypeEntry.typeReference?.type?.expandedSymbol ?: continue
            val annotation =
                superClassSymbol.annotations[OptInNames.SUBCLASS_OPT_IN_REQUIRED_CLASS_ID].firstOrNull() ?: continue
            val argument = annotation.arguments.firstOrNull { it.name == OptInNames.OPT_IN_ANNOTATION_CLASS } ?: continue
            val classIds = when (val expr = argument.expression) {
                is KaAnnotationValue.ClassLiteralValue -> listOfNotNull((expr.type as? KaClassType)?.classId)
                is KaAnnotationValue.ArrayValue -> expr.values.mapNotNull {
                    ((it as? KaAnnotationValue.ClassLiteralValue)?.type as? KaClassType)?.classId
                }
                else -> emptyList()
            }
            foundMarkers.addAll(classIds)
        }
    }

    context(_: KaSession)
    fun collectMarkers(declaration: KtDeclaration) {
        if (declaration !is KtFunction && declaration !is KtProperty && declaration !is KtParameter) return

        if (declaration is KtParameter && declaration.isVarArg) {
            // effective type of vararg parameter is corresponding array:
            // e.g. IntArray for `varargs values: Int`, `ULongArray` for `vararg values: ULong`
            // hence, corresponding array types are present in declaration implicitly.

            val parameterSymbol =
                declaration.symbol as? KaValueParameterSymbol
            val annotatedSymbol =
                parameterSymbol?.varargArrayType?.expandedSymbol as? KaAnnotatedSymbol
            annotatedSymbol?.collectMarkers()
        }

        if (!declaration.hasModifier(KtTokens.OVERRIDE_KEYWORD)) return
        val symbol = declaration.symbol as? KaCallableSymbol ?: return

        symbol.directlyOverriddenSymbols.forEach { overriddenSymbol ->
            (overriddenSymbol as? KaAnnotatedSymbol)?.collectMarkers()
        }
    }

    context(_: KaSession)
    fun collectMarkers(expression: KtReferenceExpression) {
        val symbols = expression.resolveSuccessfulExpressionCall()?.simple?.symbol?.let { listOf(it) }
            ?: expression.resolveSuccessfulSymbols()
        for (symbol in symbols) {
            (symbol as? KaAnnotatedSymbol)?.collectMarkers()

            if (symbol is KaConstructorSymbol) {
                val containingClassId = symbol.containingClassId
                if (containingClassId != null) {
                    (findClass(containingClassId) as? KaAnnotatedSymbol)?.collectMarkers()
                }
            }

            if (symbol is KaTypeAliasSymbol) {
                (symbol.expandedType.expandedSymbol as? KaAnnotatedSymbol)?.collectMarkers()
            }

            if (symbol is KaConstructorSymbol) {
                val callExpression = expression.parent as? KtCallExpression
                val callType = callExpression?.expressionType
                if (callType is KaClassType) {
                    // If `typealias B = A`, resolveToSymbols() for `B()` returns the constructor of A, not the type alias B.
                    // ensure abbreviation is used
                    callType.abbreviation?.symbol?.collectMarkers()
                }
            }

            if (symbol is KaPropertySymbol) {
                val setter = symbol.setter
                if (setter != null && expression.readWriteAccess(useResolveForReadWrite = false).isWrite) {
                    setter.collectMarkers()
                }
            }

            if (symbol is KaCallableSymbol) {
                if (symbol is KaFunctionSymbol) {
                    symbol.valueParameters.forEach { it.returnType.collectTypeMarkers() }
                }
                symbol.returnType.collectTypeMarkers()
                symbol.receiverType?.collectTypeMarkers()
            }

            generateSequence(symbol) { s ->
                val containingSymbol = s.containingSymbol as? KaNamedClassSymbol
                if (containingSymbol?.classKind?.isObject == true || containingSymbol?.containingSymbol is KaPackageSymbol) containingSymbol else null
            }.forEach { (it as? KaNamedClassSymbol)?.collectMarkers() }
        }
    }

    context(_: KaSession)
    fun collectMarkers(delegate: KtPropertyDelegate) {
        delegate.resolveSuccessfulSymbols().forEach { (it as? KaAnnotatedSymbol)?.collectMarkers() }
    }

    context(_: KaSession)
    private fun KaType.collectTypeMarkers() {
        if (this is KaClassType) {
            typeArguments.forEach { arg ->
                arg.type?.collectTypeMarkers()
            }
            abbreviation?.symbol?.collectMarkers()
        }
        expandedSymbol?.collectMarkers()
    }

    context(_: KaSession)
    private fun KaAnnotatedSymbol.collectMarkers() {
        for (annotation in annotations) {
            val annotationClassId = annotation.classId ?: continue
            val annotationClassSymbol = findClass(annotationClassId) ?: continue

            if (annotationClassSymbol.annotations.contains(OptInNames.REQUIRES_OPT_IN_CLASS_ID) ||
                annotationClassSymbol.annotations.contains(OLD_EXPERIMENTAL_CLASS_ID)
            ) {
                foundMarkers += annotationClassId
            }
        }
        WasExperimentalOptInsNecessityChecker
            .getNecessaryOptInsFromWasExperimental(annotations, moduleApiVersion)
            .forEach { foundMarkers += it }

        if (this is KaClassSymbol) {
            (containingDeclaration as? KaAnnotatedSymbol)?.collectMarkers()
        }
    }
}

private class OptInMarkerVisitor(private val excludedEntries: Set<KtAnnotationEntry>) : KtTreeVisitor<MarkerCollector>() {
    override fun visitAnnotationEntry(annotationEntry: KtAnnotationEntry, markerCollector: MarkerCollector): Void? {
        if (annotationEntry in excludedEntries) return null
        return super.visitAnnotationEntry(annotationEntry, markerCollector)
    }

    override fun visitNamedDeclaration(declaration: KtNamedDeclaration, markerCollector: MarkerCollector): Void? {
        analyze(declaration) {
            markerCollector.collectMarkers(declaration)
        }
        return super.visitNamedDeclaration(declaration, markerCollector)
    }

    override fun visitParameter(parameter: KtParameter, markerCollector: MarkerCollector): Void? {
        analyze(parameter) {
            markerCollector.collectMarkers(parameter)
        }
        return super.visitParameter(parameter, markerCollector)
    }

    override fun visitReferenceExpression(expression: KtReferenceExpression, markerCollector: MarkerCollector): Void? {
        analyze(expression) {
            markerCollector.collectMarkers(expression)
        }
        return super.visitReferenceExpression(expression, markerCollector)
    }

    override fun visitConstructorDelegationCall(call: KtConstructorDelegationCall, markerCollector: MarkerCollector): Void? {
        analyze(call) {
            call.calleeExpression?.let { markerCollector.collectMarkers(it) }
        }
        return super.visitConstructorDelegationCall(call, markerCollector)
    }

    override fun visitClassOrObject(expression: KtClassOrObject, markerCollector: MarkerCollector): Void? {
        analyze(expression) {
            markerCollector.collectMarkers(expression)
        }
        return super.visitClassOrObject(expression, markerCollector)
    }

    override fun visitPropertyDelegate(delegate: KtPropertyDelegate, markerCollector: MarkerCollector): Void? {
        analyze(delegate) {
            markerCollector.collectMarkers(delegate)
        }
        return super.visitPropertyDelegate(delegate, markerCollector)
    }
}
