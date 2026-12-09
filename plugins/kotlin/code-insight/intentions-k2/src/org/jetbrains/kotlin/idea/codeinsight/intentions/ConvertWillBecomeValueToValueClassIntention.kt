// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeinsight.intentions

import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.Presentation
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.TextRange
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.evaluation.evaluateAsAnnotationValue
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.psi.KotlinPsiHeuristics
import org.jetbrains.kotlin.idea.base.psi.addModifierKeyword
import org.jetbrains.kotlin.idea.base.psi.deleteValueArgument
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.intentions.KotlinApplicableModCommandAction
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
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.endOffset
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.startOffset
import org.jetbrains.kotlin.resolve.checkers.OptInNames

/**
 * Converts a `@WillBecomeValue` class to a `value class`, together with its `@WillBecomeValue` superclasses and subclasses.
 * Thus no value class extends an identity class, and no identity class extends a value class.
 * The intention also removes `ExperimentalValueClassesApi` from the `@OptIn` of a converted class, when only `@WillBecomeValue` needs it.
 */
internal class ConvertWillBecomeValueToValueClassIntention :
    KotlinApplicableModCommandAction<KtClass, ConvertWillBecomeValueToValueClassIntention.Context>(KtClass::class) {

    /**
     * @property classes the classes in the original files, not in the copy of [invoke].
     * @property redundantOptInArguments the `ExperimentalValueClassesApi::class` arguments of the `@OptIn` entries of [classes]
     * that the conversion makes redundant.
     */
    class Context(
        val classes: List<KtClass>,
        val redundantOptInArguments: List<KtValueArgument>,
    )

    override fun getFamilyName(): @IntentionFamilyName String =
        KotlinBundle.message("intention.convert.will.become.value.to.value.class")

    override fun getActionPresentation(context: ActionContext, element: KtClass): Presentation? {
        val elementContext = getElementContext(context, element) ?: return null
        val text = if (elementContext.classes.size == 1) {
            familyName
        } else {
            KotlinBundle.message("intention.convert.will.become.value.to.value.class.hierarchy")
        }
        return Presentation.of(text)
    }

    override fun isApplicableByPsi(element: KtClass): Boolean {
        if (element.nameIdentifier == null || element.isInterface() || element.isEnum() || element.isAnnotation()) return false
        if (element.isValue() || element.isInline()) return false
        if (element.willBecomeValueAnnotation() == null) return false
        return element.languageVersionSettings.supportsFeature(LanguageFeature.FullValueClasses)
    }

    /**
     * The range starts at the modifiers and the annotations of the class, and ends at its name.
     */
    override fun getApplicableRanges(element: KtClass): List<TextRange> {
        val nameIdentifier = element.nameIdentifier ?: return emptyList()
        val start = element.modifierList ?: element.getClassOrInterfaceKeyword() ?: nameIdentifier
        return listOf(TextRange(start.startOffset, nameIdentifier.endOffset).shiftLeft(element.startOffset))
    }

    /**
     * [invoke] calls this function again for the copy of the file.
     * The inheritor search does not find the subclasses of a class in the copy, so the function works with the original class.
     */
    context(session: KaSession)
    override fun prepareContext(element: KtClass): Context? {
        val file = element.containingFile
        if (file.originalFile == file) return collectClasses(element)
        val original = PsiTreeUtil.findSameElementInCopy(element, file.originalFile)
        return analyze(original) { collectClasses(original) }
    }

    context(_: KaSession)
    private fun collectClasses(element: KtClass): Context? {
        val superclasses = collectSuperclasses(element) ?: return null
        val classes = LinkedHashSet<KtClass>(superclasses)
        classes += element
        val queue = ArrayDeque(classes)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!current.hasModifier(KtTokens.ABSTRACT_KEYWORD) && !current.isSealed()) continue
            for (inheritor in DirectKotlinClassInheritorsSearch.search(current).findAll()) {
                ProgressManager.checkCanceled()
                val subclass = inheritor as? KtClass ?: return null
                if (subclass.isInterface()) continue
                if (!subclass.canConvert()) return null
                if (classes.add(subclass)) queue += subclass
            }
        }
        val allClasses = classes
            .flatMap { declaration -> declaration.collectAllExpectAndActualDeclaration(withSelf = true).filterIsInstance<KtClass>() }
            .distinct()
        if (allClasses.any { !it.canConvert() }) return null
        return Context(allClasses, allClasses.mapNotNull { findRedundantOptInArgument(it) })
    }

    /**
     * Gives the `ExperimentalValueClassesApi::class` argument of the `@OptIn` of [declaration],
     * when no code of [declaration] except `@WillBecomeValue` uses an API with this marker.
     */
    private fun findRedundantOptInArgument(declaration: KtClass): KtValueArgument? {
        val willBecomeValue = declaration.willBecomeValueAnnotation() ?: return null
        return analyze(declaration) {
            val argument = declaration.annotationEntries
                .filter { it.typeReference?.type?.classId == OptInNames.OPT_IN_CLASS_ID }
                .flatMap { it.valueArguments.filterIsInstance<KtValueArgument>() }
                .firstOrNull { argument ->
                    val literal = argument.getArgumentExpression() as? KtClassLiteralExpression ?: return@firstOrNull false
                    (literal.evaluateAsAnnotationValue() as? KaAnnotationValue.ClassLiteralValue)?.classId == experimentalValueClassesApiClassId
                } ?: return@analyze null
            val usedMarkers = collectUsedOptInMarkers(declaration, excludedEntries = setOf(willBecomeValue))
            argument.takeIf { experimentalValueClassesApiClassId !in usedMarkers }
        }
    }

    /**
     * Gives the `@WillBecomeValue` superclasses up to the first value class.
     * Gives `null` when a superclass is an identity class, because a value class cannot extend it.
     */
    context(_: KaSession)
    private fun collectSuperclasses(element: KtClass): List<KtClass>? {
        val superclasses = mutableListOf<KtClass>()
        var current = (element.symbol as? KaNamedClassSymbol)?.superclass()
        while (current != null && current.classId != StandardClassIds.Any && !(current.isValue && !current.isInline)) {
            val declaration = current.psi as? KtClass ?: return null
            if (!declaration.canConvert() || declaration in superclasses) return null
            superclasses += declaration
            current = current.superclass()
        }
        return superclasses
    }

    private fun KaNamedClassSymbol.superclass(): KaNamedClassSymbol? =
        superTypes.firstNotNullOfOrNull { superType ->
            ((superType as? KaClassType)?.symbol as? KaNamedClassSymbol)?.takeIf { it.classKind == KaClassKind.CLASS }
        }

    private fun KtClass.canConvert(): Boolean =
        willBecomeValueAnnotation() != null && !isValue() && !isInline() && canRefactorElement()

    private fun KtClass.willBecomeValueAnnotation() =
        KotlinPsiHeuristics.findAnnotation(this, StandardClassIds.Annotations.WillBecomeValue.asSingleFqName())

    override fun invoke(
        actionContext: ActionContext,
        element: KtClass,
        elementContext: Context,
        updater: ModPsiUpdater,
    ) {
        // The updater gives a writable copy only before the first change
        val classes = elementContext.classes.map(updater::getWritable)
        val optInArguments = elementContext.redundantOptInArguments.map(updater::getWritable)
        for (declaration in classes) {
            declaration.willBecomeValueAnnotation()?.delete()
            declaration.addModifierKeyword(KtTokens.VALUE_KEYWORD)
        }
        for (argument in optInArguments) {
            val entry = argument.getStrictParentOfType<KtAnnotationEntry>() ?: continue
            if (entry.valueArguments.size == 1) {
                entry.delete()
            } else {
                entry.valueArgumentList?.deleteValueArgument(argument)
            }
        }
    }

    private val experimentalValueClassesApiClassId: ClassId =
        ClassId(StandardClassIds.BASE_KOTLIN_PACKAGE, Name.identifier("ExperimentalValueClassesApi"))
}
