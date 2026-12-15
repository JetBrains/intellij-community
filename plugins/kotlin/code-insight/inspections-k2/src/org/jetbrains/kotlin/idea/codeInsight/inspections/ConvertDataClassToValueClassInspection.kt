// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.inspections

import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModChooseAction
import com.intellij.modcommand.ModCommand
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.PsiBasedModCommandAction
import com.intellij.modcommand.PsiUpdateModCommandAction
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.source.tree.LeafPsiElement
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulSymbol
import org.jetbrains.kotlin.analysis.api.scopes.memberScope
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.types.symbol
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.psi.addMemberDeclaration
import org.jetbrains.kotlin.idea.base.psi.deleteAnnotationEntry
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinApplicableInspectionBase
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.ApplicabilityRange
import org.jetbrains.kotlin.idea.codeinsight.utils.ValueClassMemberGenerationUtils.Parameter
import org.jetbrains.kotlin.idea.codeinsight.utils.ValueClassMemberGenerationUtils.componentFunctionText
import org.jetbrains.kotlin.idea.codeinsight.utils.ValueClassMemberGenerationUtils.copyFunctionText
import org.jetbrains.kotlin.idea.codeinsight.utils.ValueClassMemberGenerationUtils.generationParameters
import org.jetbrains.kotlin.idea.k2.codeinsight.valueClasses.WillBecomeValueConversion
import org.jetbrains.kotlin.idea.k2.codeinsight.valueClasses.WillBecomeValueConversion.Companion.findWillBecomeValueAnnotation
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtSuperTypeEntry
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtVisitor
import org.jetbrains.kotlin.psi.classVisitor
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.forEachDescendantOfType

// new feature support
// requires -XXLanguage:+FullValueClasses and -Xname-based-destructuring
@ApiStatus.Internal
class ConvertDataClassToValueClassInspection :
    KotlinApplicableInspectionBase<KtClass, ConvertDataClassToValueClassInspection.Context>() {

    /**
     * @property skippedComponentIndices the indices of the properties that get no `componentN`:
     * a private or protected property whose `componentN` the file does not use,
     * and a non-public property whose `componentN` would override an inherited function with a body.
     * An override of an abstract function is never skipped.
     * @property redundantOptInArgument the `ExperimentalValueClassesApi::class` argument of the `@OptIn` of the class,
     * when only `@WillBecomeValue` needs it. The conversion removes `@WillBecomeValue`, so it also removes this argument.
     */
    class Context(
        val properties: List<Parameter>,
        val skippedComponentIndices: Set<Int>,
        val redundantOptInArgument: KtValueArgument?,
    )

    override fun isAvailableForFile(file: PsiFile): Boolean =
        super.isAvailableForFile(file) &&
                file.languageVersionSettings.supportsFeature(LanguageFeature.FullValueClasses) &&
                file.languageVersionSettings.supportsFeature(LanguageFeature.NameBasedDestructuring)

    override fun buildVisitor(
        holder: ProblemsHolder,
        isOnTheFly: Boolean,
    ): KtVisitor<*, *> = classVisitor { klass ->
        visitTargetElement(klass, holder, isOnTheFly)
    }

    override fun isApplicableByPsi(element: KtClass): Boolean {
        if (!element.isData() || element.nameIdentifier == null) return false
        if (element.isInner() || element.isLocal) return false

        val parameters = element.primaryConstructorParameters
        if (parameters.isEmpty()) return false
        if (parameters.any { !it.hasValOrVar() || it.isMutable }) return false
        if (parameters.any { it.nameIdentifier == null || it.typeReference == null }) return false

        return element.body?.properties?.none { it.hasBackingField() } != false
    }

    override fun getApplicableRanges(element: KtClass): List<TextRange> =
        ApplicabilityRange.union(element) { listOfNotNull(it.nameIdentifier, it.dataKeyword()) }

    context(session: KaSession)
    override fun prepareContext(element: KtClass): Context? {

        val inheritedNames = element.superTypeListEntries.map { entry ->
            val typeReference = (entry as? KtSuperTypeEntry)?.typeReference ?: return null
            val classSymbol = typeReference.type.symbol as? KaClassSymbol ?: return null
            classSymbol
        }
            .flatMap { it.memberScope.callables }
            .filterIsInstance<KaNamedFunctionSymbol>()
            .filter { it.valueParameters.isEmpty() }
            .groupBy({ it.name.asString() }, { it.modality == KaSymbolModality.ABSTRACT })
            .mapValues { (_, isAbstract) -> isAbstract.any { it } }

        val properties = element.generationParameters { index -> "component${index + 1}" in inheritedNames } ?: return null
        val privateComponentNames = properties.indices
            .filter { properties[it].visibilityModifier == KtTokens.PRIVATE_KEYWORD.value && "component${it + 1}" !in inheritedNames }
            .mapTo(mutableSetOf()) { "component${it + 1}" }
        val usedComponentNames = element.usedComponentNames(privateComponentNames)
        val skippedComponentIndices = properties.indices.filterTo(mutableSetOf()) { index ->
            val componentName = "component${index + 1}"
            properties[index].visibilityModifier != null && when (inheritedNames[componentName]) {
                true -> false
                false -> true
                null -> componentName in privateComponentNames && componentName !in usedComponentNames
            }
        }
        return Context(properties, skippedComponentIndices, WillBecomeValueConversion.findRedundantOptInArgument(element))
    }

    override fun InspectionManager.createProblemDescriptor(
        element: KtClass,
        context: Context,
        rangeInElement: TextRange?,
        onTheFly: Boolean,
    ): ProblemDescriptor {
        val fix = LocalQuickFix.from(ChooseGeneratedMembersFix(element, context))
        return createProblemDescriptor(
            element,
            rangeInElement,
            KotlinBundle.message("inspection.convert.to.value.class.display.name"),
            ProblemHighlightType.INFORMATION,
            onTheFly,
            *listOfNotNull(fix).toTypedArray(),
        )
    }

    private class ChooseGeneratedMembersFix(
        element: KtClass,
        private val elementContext: Context,
    ) : PsiBasedModCommandAction<KtClass>(element, KtClass::class.java) {

        override fun getFamilyName(): @IntentionFamilyName String =
            KotlinBundle.message("inspection.convert.to.value.class.fix.text")

        override fun perform(context: ActionContext, element: KtClass): ModCommand = ModChooseAction(
            KotlinBundle.message("inspection.convert.to.value.class.chooser.title"),
            GeneratedMembers.entries.map {
                ConvertToValueClassFix(element, elementContext, it)
            },
        )
    }

    private class ConvertToValueClassFix(
        element: KtClass,
        private val elementContext: Context,
        private val members: GeneratedMembers,
    ) : PsiUpdateModCommandAction<KtClass>(element) {

        override fun getFamilyName(): @IntentionFamilyName String = members.text

        override fun invoke(context: ActionContext, element: KtClass, updater: ModPsiUpdater) {
            val redundantOptInArgument = elementContext.redundantOptInArgument?.let { updater.getWritable(it) }
            val dataKeyword = element.dataKeyword() as? LeafPsiElement ?: return
            dataKeyword.replaceWithText(KtTokens.VALUE_KEYWORD.value)
            element.findWillBecomeValueAnnotation()?.deleteAnnotationEntry()
            WillBecomeValueConversion.removeRedundantOptInArguments(listOfNotNull(redundantOptInArgument))

            val psiFactory = KtPsiFactory(context.project, markGenerated = true)
            val properties = elementContext.properties
            val hasInheritedMethod = hasInheritedComponentNFunction(properties)
            when (members) {
                GeneratedMembers.NONE -> {
                    if (!hasInheritedMethod) return
                    else generateComponentNFunctions(element, psiFactory) { it.overrideComponentN }
                }

                GeneratedMembers.COMPONENTS -> generateComponentNFunctions(element, psiFactory) { true }

                GeneratedMembers.COPY -> {
                    element.addMemberDeclaration(psiFactory.createFunction(element.copyFunctionText(properties) ?: return))
                    if (hasInheritedMethod) generateComponentNFunctions(element, psiFactory) { it.overrideComponentN }
                }

                GeneratedMembers.COPY_AND_COMPONENTS -> {
                    generateComponentNFunctions(element, psiFactory) { true }
                    element.addMemberDeclaration(psiFactory.createFunction(element.copyFunctionText(properties) ?: return))
                }
            }
        }

        private fun generateComponentNFunctions(element: KtClass, psiFactory: KtPsiFactory, filter: (Parameter) -> Boolean) {
            elementContext.properties.forEachIndexed { index, parameter ->
                if (index !in elementContext.skippedComponentIndices && filter(parameter)) {
                    element.addMemberDeclaration(psiFactory.createFunction(componentFunctionText(index + 1, parameter)))
                }
            }
        }

        private fun hasInheritedComponentNFunction(properties: List<Parameter>): Boolean {
            return properties.any { it.overrideComponentN }
        }
    }

    private enum class GeneratedMembers(private val messageKey: String) {
        NONE("inspection.convert.to.value.class.option.none"),
        COPY("inspection.convert.to.value.class.option.copy"),
        COMPONENTS("inspection.convert.to.value.class.option.components"),
        COPY_AND_COMPONENTS("inspection.convert.to.value.class.option.copy.and.components");

        val text: @IntentionFamilyName String
            get() = KotlinBundle.message(messageKey)
    }

    private fun KtProperty.hasBackingField(): Boolean {
        if (hasInitializer() || hasDelegate()) return true
        if (getter?.hasBody() != true) return true
        if (isVar && setter?.hasBody() != true) return true
        return accessors.any { accessor ->
            accessor.anyDescendantOfType<KtSimpleNameExpression> { it.getReferencedName() == KtTokens.FIELD_KEYWORD.value }
        }
    }

}

/**
 * Returns the names from [componentNames] of the `componentN` functions of this class that the file uses.
 * A destructuring declaration and an explicit call use such a function.
 */
context(_: KaSession)
private fun KtClass.usedComponentNames(componentNames: Set<String>): Set<String> {
    if (componentNames.isEmpty()) return emptySet()
    val classId = getClassId() ?: return emptySet()
    val symbols = mutableListOf<KaSymbol?>()
    containingKtFile.forEachDescendantOfType<KtDestructuringDeclarationEntry> { entry ->
        val index = (entry.parent as? KtDestructuringDeclaration)?.entries?.indexOf(entry) ?: return@forEachDescendantOfType
        if ("component${index + 1}" in componentNames) symbols += entry.resolveSuccessfulSymbol()
    }
    containingKtFile.forEachDescendantOfType<KtNameReferenceExpression> { expression ->
        if (expression.getReferencedName() in componentNames) symbols += expression.resolveSuccessfulSymbol()
    }
    return symbols.asSequence()
        .filterIsInstance<KaNamedFunctionSymbol>()
        .filter { it.callableId?.classId == classId }
        .map { it.name.asString() }
        .filterTo(mutableSetOf()) { it in componentNames }
}

private fun KtClass.dataKeyword() = modifierList?.getModifier(KtTokens.DATA_KEYWORD)
