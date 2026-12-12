// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.inspections

import com.intellij.codeInspection.ProblemsHolder
import com.intellij.codeInspection.util.InspectionMessage
import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.scopes.scope
import org.jetbrains.kotlin.analysis.api.signatures.KaVariableSignature
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinDeclarationNameValidator
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinNameSuggestionProvider
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinApplicableInspectionBase
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinModCommandQuickFix
import org.jetbrains.kotlin.idea.codeinsight.utils.extractPrimaryParameters
import org.jetbrains.kotlin.idea.codeinsight.utils.getDestructuredClassType
import org.jetbrains.kotlin.idea.codeinsight.utils.isFullValueClassDestructuring
import org.jetbrains.kotlin.idea.codeinsights.impl.base.applicators.ApplicabilityRanges
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.extractionEngine.KotlinNameSuggester
import org.jetbrains.kotlin.idea.util.withShortDenotableSupertypes
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.render
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtVisitor
import org.jetbrains.kotlin.psi.destructuringDeclarationVisitor

internal class IncompleteDestructuringInspection :
    KotlinApplicableInspectionBase.Simple<KtDestructuringDeclaration, IncompleteDestructuringInspection.Context>() {

    data class Context(
        val additionalEntries: List<KtDestructuringDeclarationEntry>,
    )

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): KtVisitor<*, *> =
        destructuringDeclarationVisitor {
            visitTargetElement(it, holder, isOnTheFly)
        }

    override fun getProblemDescription(
        element: KtDestructuringDeclaration,
        context: Context,
    ): @InspectionMessage String = KotlinBundle.message("incomplete.destructuring.declaration.text")

    override fun getApplicableRanges(element: KtDestructuringDeclaration): List<TextRange> =
        ApplicabilityRanges.destructuringDeclarationParens(element)

    context(session: KaSession)
    override fun prepareContext(element: KtDestructuringDeclaration): Context? {
        val primaryParameters = extractPrimaryParameters(element) ?: return null
        val currentEntries = element.entries
        if (currentEntries.size == primaryParameters.size) return null

        if (element.isFullForm) {
            return prepareFullFormContext(element, primaryParameters)
        }

        val (names, types) = if (element.isNameBasedShortForm()) {
            val usedNames = currentEntries.mapTo(HashSet()) { it.nameAsName }
            val missingParameters = primaryParameters.filter { it.name !in usedNames }
            if (missingParameters.isEmpty()) return null
            val nameValidator = createNameValidator(element)
            if (missingParameters.any { !nameValidator.validate(it.name.asString()) }) return null
            missingParameters.map { it.name.render() } to generateTypesIfNeeded(element, missingParameters)
        } else {
            val missingParameters = primaryParameters.drop(currentEntries.size)
            generateNames(element, missingParameters) to generateTypesIfNeeded(element, missingParameters)
        }

        val psiFactory = KtPsiFactory(element.project)

        val additionalEntries = names
            .zip(types)
            .map { (name, type) -> "$name: $type" }
            .ifEmpty { names }
            .let { psiFactory.createDestructuringDeclaration("val (${it.joinToString(separator = ",")}) = TODO()").entries }

        return Context(additionalEntries)
    }


    /**
     * Adds a full form entry `val <property>` for each primary parameter that no entry uses.
     * An entry gets another name, as `val <name> = <property>`, when the name of the property is not available.
     * The new entries get `var` when an entry has `var`, and `val` otherwise.
     */
    context(session: KaSession)
    private fun prepareFullFormContext(
        element: KtDestructuringDeclaration,
        primaryParameters: List<KaValueParameterSymbol>,
    ): Context? {
        val currentEntries = element.entries
        val usedProperties = currentEntries.mapTo(HashSet()) { entry ->
            (entry.initializer as? KtNameReferenceExpression)?.getReferencedNameAsName() ?: entry.nameAsName
        }
        val missingParameters = primaryParameters.filter { it.name !in usedProperties }
        if (missingParameters.isEmpty()) return null

        val keyword = if (currentEntries.any { it.ownValOrVarKeyword?.node?.elementType == KtTokens.VAR_KEYWORD }) "var" else "val"
        val types = generateTypesIfNeeded(element, missingParameters)
        val names = generateNames(element, missingParameters)
        val entryTexts = missingParameters.mapIndexed { index, parameter ->
            val propertyName = parameter.name.asString()
            val name = names[index]
            buildString {
                append(keyword).append(' ').append(Name.identifier(name).render())
                types.getOrNull(index)?.let { append(": ").append(it) }
                if (name != propertyName) append(" = ").append(parameter.name.render())
            }
        }
        val template = KtPsiFactory(element.project).createDestructuringDeclaration("(${entryTexts.joinToString(", ")}) = TODO()")
        if (template.entries.size != entryTexts.size) return null
        return Context(template.entries)
    }

    override fun createQuickFix(
        element: KtDestructuringDeclaration,
        context: Context,
    ): KotlinModCommandQuickFix<KtDestructuringDeclaration> = object : KotlinModCommandQuickFix<KtDestructuringDeclaration>() {

        override fun getFamilyName(): @IntentionFamilyName String =
            KotlinBundle.message("incomplete.destructuring.fix.family.name")

        override fun applyFix(
            project: Project,
            element: KtDestructuringDeclaration,
            updater: ModPsiUpdater,
        ): Unit = addMissingEntries(element, context)

        private fun addMissingEntries(
            destructuringDeclaration: KtDestructuringDeclaration,
            context: Context,
        ) {
            val psiFactory = KtPsiFactory(destructuringDeclaration.project)
            val currentEntries = destructuringDeclaration.entries

            val rPar = destructuringDeclaration.rPar
            val hasTrailingComma = destructuringDeclaration.trailingComma != null
            val currentEntriesIsEmpty = currentEntries.isEmpty()

            context.additionalEntries.forEachIndexed { index, entry ->
                if (index != 0 || (!hasTrailingComma && !currentEntriesIsEmpty)) {
                    destructuringDeclaration.addBefore(psiFactory.createComma(), rPar)
                }
                destructuringDeclaration.addBefore(entry, rPar)
            }
        }
    }
}

/**
 * True when the entries of this destructuring declaration are matched to properties by name, not by position.
 */
context(_: KaSession)
private fun KtDestructuringDeclaration.isNameBasedShortForm(): Boolean {
    if (hasSquareBrackets() || isFullForm()) return false
    if (isFullValueClassDestructuring()) return true
    val settings = languageVersionSettings
    return settings.supportsFeature(LanguageFeature.NameBasedDestructuring) &&
            settings.supportsFeature(LanguageFeature.EnableNameBasedDestructuringShortForm)
}

private fun createNameValidator(element: KtDestructuringDeclaration): KotlinDeclarationNameValidator =
    KotlinDeclarationNameValidator(
        visibleDeclarationsContext = element,
        checkVisibleDeclarationsContext = true,
        target = KotlinNameSuggestionProvider.ValidatorTarget.VARIABLE
    )

/**
 * Gives a name for each of [parameters] that no visible declaration and no other given name has.
 * A parameter keeps its own name when that name is available, so another parameter cannot take it.
 */
context(_: KaSession)
private fun generateNames(
    element: KtDestructuringDeclaration,
    parameters: List<KaValueParameterSymbol>,
): List<String> {
    val nameValidator = createNameValidator(element)
    val usedNames = parameters.mapNotNullTo(HashSet()) { parameter ->
        parameter.name.asString().takeIf { nameValidator.validate(it) }
    }

    return parameters.map { parameter ->
        val baseName = parameter.name.asString()
        if (baseName in usedNames) return@map baseName
        KotlinNameSuggester.suggestNameByName(baseName) { candidate ->
            candidate !in usedNames && nameValidator.validate(candidate)
        }.also { usedNames += it }
    }
}

context(session: KaSession)
private fun generateTypesIfNeeded(
    element: KtDestructuringDeclaration,
    primaryParameters: List<KaValueParameterSymbol>,
): List<String> {
    if (element.entries.none { it.typeReference != null }) return emptyList()

    val typeScope = element.getDestructuredClassType()?.scope
    return primaryParameters.map { parameter ->
        val propertyType = typeScope
            ?.getCallableSignatures { it == parameter.name }
            ?.firstNotNullOfOrNull { (it as? KaVariableSignature<*>)?.returnType }
        KaRenderer.withShortDenotableSupertypes.renderToString(propertyType ?: parameter.returnType)
    }
}
