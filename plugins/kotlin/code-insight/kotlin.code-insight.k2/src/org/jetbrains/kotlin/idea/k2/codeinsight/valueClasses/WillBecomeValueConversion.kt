// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.valueClasses

import com.intellij.openapi.progress.ProgressManager
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.evaluation.evaluateAsAnnotationValue
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.idea.base.psi.KotlinPsiHeuristics
import org.jetbrains.kotlin.idea.base.psi.addModifierKeyword
import org.jetbrains.kotlin.idea.base.psi.deleteAnnotationEntry
import org.jetbrains.kotlin.idea.base.psi.deleteValueArgument
import org.jetbrains.kotlin.idea.codeinsights.impl.base.collectUsedOptInMarkers
import org.jetbrains.kotlin.idea.refactoring.canRefactorElement
import org.jetbrains.kotlin.idea.search.ExpectActualUtils.collectAllExpectAndActualDeclaration
import org.jetbrains.kotlin.idea.searching.inheritors.DirectKotlinClassInheritorsSearch
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassLiteralExpression
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.resolve.checkers.OptInNames

/**
 * The conversion of a `@WillBecomeValue` class to a `value class`, together with its `@WillBecomeValue` superclasses and subclasses.
 * Thus no value class extends an identity class, and no identity class extends a value class.
 * The conversion also removes `ExperimentalValueClassesApi` from the `@OptIn` of a converted class, when only `@WillBecomeValue` needs it.
 *
 * @property classes the classes to convert, in the original files.
 * @property redundantOptInArguments the `ExperimentalValueClassesApi::class` arguments of the `@OptIn` entries of [classes]
 * that the conversion makes redundant.
 */
class WillBecomeValueConversion(
    val classes: List<KtClass>,
    val redundantOptInArguments: List<KtValueArgument>,
) {
    companion object {
        val EXPERIMENTAL_VALUE_CLASSES_API_CLASS_ID: ClassId =
            ClassId(StandardClassIds.BASE_KOTLIN_PACKAGE, Name.identifier("ExperimentalValueClassesApi"))

        /**
         * Gives the conversion of [element], or `null` when a class of the hierarchy cannot become a value class.
         *
         * @param convertIdentitySuperclasses also converts the abstract and sealed superclasses without `@WillBecomeValue`.
         * Their subclasses must still have `@WillBecomeValue`.
         */
        context(_: KaSession)
        fun collect(element: KtClass, convertIdentitySuperclasses: Boolean = false): WillBecomeValueConversion? {
            val superclasses = collectSuperclasses(element, convertIdentitySuperclasses) ?: return null
            val classes = LinkedHashSet<KtClass>(superclasses)
            classes += element
            val queue = ArrayDeque(classes)
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                for (counterpart in current.collectAllExpectAndActualDeclaration(withSelf = false)) {
                    val counterpartClasses = when (counterpart) {
                        is KtClass -> listOf(counterpart)
                        is KtTypeAlias -> collectAliasedClasses(counterpart, convertIdentitySuperclasses) ?: return null
                        else -> emptyList()
                    }
                    for (counterpartClass in counterpartClasses) {
                        if (classes.add(counterpartClass)) queue += counterpartClass
                    }
                }
                if (!current.hasModifier(KtTokens.ABSTRACT_KEYWORD) && !current.isSealed()) continue
                for (inheritor in DirectKotlinClassInheritorsSearch.search(current).findAll()) {
                    ProgressManager.checkCanceled()
                    val subclass = inheritor as? KtClass ?: return null
                    if (subclass.isInterface()) continue
                    if (!subclass.canConvert()) return null
                    if (classes.add(subclass)) queue += subclass
                }
            }
            val allClasses = classes.toList()
            if (allClasses.any { !it.canConvert() && !(convertIdentitySuperclasses && it.canConvertIdentitySuperclass()) }) return null
            return WillBecomeValueConversion(allClasses, allClasses.mapNotNull { findRedundantOptInArgument(it) })
        }

        /**
         * Converts [classes] and removes [redundantOptInArguments].
         * The arguments are writable copies of the elements of a [WillBecomeValueConversion].
         */
        fun apply(classes: List<KtClass>, redundantOptInArguments: List<KtValueArgument>) {
            for (declaration in classes) {
                declaration.findWillBecomeValueAnnotation()?.deleteAnnotationEntry()
                declaration.addModifierKeyword(KtTokens.VALUE_KEYWORD)
            }
            removeRedundantOptInArguments(redundantOptInArguments)
        }

        /**
         * Removes [redundantOptInArguments] from their `@OptIn` entries, and removes an entry that has no other argument.
         * The arguments are writable copies of the results of [findRedundantOptInArgument].
         */
        fun removeRedundantOptInArguments(redundantOptInArguments: List<KtValueArgument>) {
            for (argument in redundantOptInArguments) {
                val entry = argument.getStrictParentOfType<KtAnnotationEntry>() ?: continue
                if (entry.valueArguments.size == 1) {
                    entry.deleteAnnotationEntry()
                } else {
                    entry.valueArgumentList?.deleteValueArgument(argument)
                }
            }
        }

        fun KtClass.findWillBecomeValueAnnotation(): KtAnnotationEntry? =
            KotlinPsiHeuristics.findAnnotation(this, StandardClassIds.Annotations.WillBecomeValue.asSingleFqName())

        /**
         * Gives the `ExperimentalValueClassesApi::class` argument of the `@OptIn` of [declaration],
         * when no code of [declaration] except `@WillBecomeValue` uses an API with this marker.
         */
        fun findRedundantOptInArgument(declaration: KtClass): KtValueArgument? {
            val willBecomeValue = declaration.findWillBecomeValueAnnotation() ?: return null
            return analyze(declaration) {
                val argument = declaration.annotationEntries
                    .filter { it.typeReference?.type?.classId == OptInNames.OPT_IN_CLASS_ID }
                    .flatMap { it.valueArguments.filterIsInstance<KtValueArgument>() }
                    .firstOrNull { argument ->
                        val literal = argument.getArgumentExpression() as? KtClassLiteralExpression ?: return@firstOrNull false
                        (literal.evaluateAsAnnotationValue() as? KaAnnotationValue.ClassLiteralValue)?.classId ==
                                EXPERIMENTAL_VALUE_CLASSES_API_CLASS_ID
                    } ?: return@analyze null
                val usedMarkers = collectUsedOptInMarkers(declaration, excludedEntries = setOf(willBecomeValue))
                argument.takeIf { EXPERIMENTAL_VALUE_CLASSES_API_CLASS_ID !in usedMarkers }
            }
        }

        /**
         * Gives the `@WillBecomeValue` superclasses up to the first value class.
         * Gives `null` when a superclass is an identity class, because a value class cannot extend it.
         * With [convertIdentitySuperclasses], an abstract or sealed identity superclass in the project sources is also converted.
         */
        context(_: KaSession)
        private fun collectSuperclasses(element: KtClass, convertIdentitySuperclasses: Boolean): List<KtClass>? {
            val superclasses = mutableListOf<KtClass>()
            var current = (element.symbol as? KaNamedClassSymbol)?.superclass()
            while (current != null && current.classId != StandardClassIds.Any && !(current.isValue && !current.isInline)) {
                val declaration = current.psi as? KtClass ?: return null
                val canConvert = declaration.canConvert() || convertIdentitySuperclasses && declaration.canConvertIdentitySuperclass()
                if (!canConvert || declaration in superclasses) return null
                superclasses += declaration
                current = current.superclass()
            }
            return superclasses
        }

        /**
         * Gives the class behind an `actual typealias` with its superclasses, because the platform compilation checks them.
         * Gives an empty list when that class is already a value class.
         * Gives `null` when it is not a class in the project sources.
         */
        private fun collectAliasedClasses(typeAlias: KtTypeAlias, convertIdentitySuperclasses: Boolean): List<KtClass>? =
            analyze(typeAlias) {
                val aliasedClass = typeAlias.symbol.expandedType.expandedSymbol as? KaNamedClassSymbol ?: return@analyze null
                if (aliasedClass.isValue && !aliasedClass.isInline) return@analyze emptyList()
                val declaration = aliasedClass.psi as? KtClass ?: return@analyze null
                listOf(declaration) + (collectSuperclasses(declaration, convertIdentitySuperclasses) ?: return@analyze null)
            }

        private fun KaNamedClassSymbol.superclass(): KaNamedClassSymbol? =
            superTypes.firstNotNullOfOrNull { superType ->
                ((superType as? KaClassType)?.symbol as? KaNamedClassSymbol)?.takeIf { it.classKind == KaClassKind.CLASS }
            }

        /**
         * A `data` class cannot become a value class, because the `value` and `data` modifiers are incompatible.
         */
        private fun KtClass.canConvert(): Boolean =
            findWillBecomeValueAnnotation() != null && !isValue() && !isInline() && !isData() && canRefactorElement()

        private fun KtClass.canConvertIdentitySuperclass(): Boolean =
            (hasModifier(KtTokens.ABSTRACT_KEYWORD) || isSealed()) && !isInterface() && !isValue() && !isInline() && canRefactorElement()
    }
}
