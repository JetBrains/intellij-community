// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.fixes

import com.intellij.codeInsight.intention.PriorityAction
import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.codeInspection.util.IntentionName
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModCommandAction
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.Presentation
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.fakeOverrideOriginal
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.idea.base.analysis.api.utils.shortenReferences
import org.jetbrains.kotlin.idea.base.psi.addMemberDeclaration
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.intentions.KotlinPsiUpdateModCommandAction
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixFactory
import org.jetbrains.kotlin.idea.codeinsight.utils.KotlinEqualsHashCodeToStringSymbolUtils.findEqualsMethodForClass
import org.jetbrains.kotlin.idea.codeinsight.utils.KotlinEqualsHashCodeToStringSymbolUtils.findHashCodeMethodForClass
import org.jetbrains.kotlin.idea.codeinsight.utils.KotlinEqualsHashCodeToStringSymbolUtils.findToStringMethodForClass
import org.jetbrains.kotlin.idea.codeinsight.utils.KotlinEqualsHashCodeToStringSymbolUtils.getPropertiesToUseInGeneratedMember
import org.jetbrains.kotlin.idea.k2.codeinsight.generate.GenerateEqualsAndHashCodeUtils
import org.jetbrains.kotlin.idea.k2.codeinsight.generate.KotlinToStringTemplatesManager
import org.jetbrains.kotlin.idea.quickfix.AddModifierFix
import org.jetbrains.kotlin.idea.refactoring.canRefactorElement
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.util.OperatorNameConventions.EQUALS
import org.jetbrains.kotlin.util.OperatorNameConventions.HASH_CODE
import org.jetbrains.kotlin.util.OperatorNameConventions.TO_STRING

/**
 * Quick fixes for a class annotated with `@WillBecomeValue`.
 */
internal object WillBecomeValueFixFactories {

    val identityBasedMemberFactory =
        KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.IdentityBasedMemberInWillBecomeValueClass ->
            val declaration = diagnostic.psi as? KtClassOrObject ?: return@ModCommandBased emptyList()
            createIdentityBasedMemberFixes(declaration, Name.identifier(diagnostic.memberName))
        }

    private val identityBasedMemberNames: List<Name> = listOf(EQUALS, HASH_CODE, TO_STRING)

    /**
     * The compiler reports one diagnostic for each member that the class inherits from `Any`.
     * For an object, it reports only `toString`.
     * Each fix goes to one of these diagnostics only, so that the list of fixes has no copies.
     */
    context(_: KaSession)
    private fun createIdentityBasedMemberFixes(declaration: KtClassOrObject, memberName: Name): List<ModCommandAction> {
        if (!declaration.canRefactorElement()) return emptyList()
        val classSymbol = declaration.symbol as? KaNamedClassSymbol ?: return emptyList()
        val inheritedMembers = identityBasedMemberNames.filter { classSymbol.inheritsFromAny(it) }
        val reportedMembers = if (declaration is KtObjectDeclaration) inheritedMembers.filter { it == TO_STRING } else inheritedMembers
        if (memberName != reportedMembers.firstOrNull() && memberName != TO_STRING) return emptyList()
        if (memberName !in reportedMembers) return emptyList()
        return buildList {
            if (memberName == reportedMembers.first() && canAddDataModifier(declaration, inheritedMembers)) {
                add(AddModifierFix(declaration, KtTokens.DATA_KEYWORD))
            }
            if (memberName == reportedMembers.first() && declaration is KtClass && inheritedMembers == identityBasedMemberNames) {
                createGenerateAllMembersFix(declaration)?.let(::add)
            }
            if (memberName == TO_STRING) {
                createGenerateToStringFix(declaration)?.let(::add)
            } else if (declaration is KtClass) {
                createGenerateEqualsAndHashCodeFix(declaration, inheritedMembers)?.let(::add)
            }
        }
    }

    context(_: KaSession)
    private fun KaClassSymbol.inheritsFromAny(name: Name): Boolean {
        val member = when (name) {
            EQUALS -> findEqualsMethodForClass(this, searchInSuper = false)
            HASH_CODE -> findHashCodeMethodForClass(this, searchInSuper = false)
            else -> findToStringMethodForClass(this, searchInSuper = false)
        }
        return member?.fakeOverrideOriginal?.callableId == CallableId(StandardClassIds.Any, name)
    }

    /**
     * A data class needs a primary constructor with only property parameters.
     * A data object cannot declare `equals` or `hashCode`.
     */
    private fun canAddDataModifier(declaration: KtClassOrObject, inheritedMembers: List<Name>): Boolean {
        if (declaration.hasModifier(KtTokens.EXPECT_KEYWORD) || declaration.hasModifier(KtTokens.ACTUAL_KEYWORD)) return false
        return when (declaration) {
            is KtObjectDeclaration -> !declaration.isCompanion() && EQUALS in inheritedMembers && HASH_CODE in inheritedMembers
            is KtClass -> {
                val parameters = declaration.primaryConstructorParameters
                parameters.isNotEmpty() && parameters.all { it.hasValOrVar() && !it.isVarArg }
            }

            else -> false
        }
    }

    private fun createGenerateEqualsAndHashCodeFix(declaration: KtClass, inheritedMembers: List<Name>): GenerateMembersFix? {
        val generateEquals = EQUALS in inheritedMembers
        val generateHashCode = HASH_CODE in inheritedMembers
        val functions = buildList {
            if (generateEquals) addAll(GenerateEqualsAndHashCodeUtils.generateEquals(declaration))
            if (generateHashCode) add(GenerateEqualsAndHashCodeUtils.generateHashCode(declaration))
        }
        if (functions.isEmpty()) return null
        val text = when {
            generateEquals && generateHashCode -> KotlinBundle.message("generate.equals.and.hashcode.fix.text")
            generateEquals -> KotlinBundle.message("equals.text")
            else -> KotlinBundle.message("hash.code.text")
        }
        return GenerateMembersFix(declaration, functions, text)
    }

    /**
     * Generates `equals`, `hashCode` and `toString` in one step, when the class inherits all of them from `Any`.
     */
    context(_: KaSession)
    private fun createGenerateAllMembersFix(declaration: KtClass): GenerateMembersFix? {
        val toString = generateToString(declaration) ?: return null
        val functions = GenerateEqualsAndHashCodeUtils.generateEquals(declaration) +
                GenerateEqualsAndHashCodeUtils.generateHashCode(declaration) +
                toString
        val text = KotlinBundle.message("generate.equals.hashcode.and.tostring.fix.text")
        return GenerateMembersFix(declaration, functions, text, PriorityAction.Priority.HIGH)
    }

    context(_: KaSession)
    private fun createGenerateToStringFix(declaration: KtClassOrObject): GenerateMembersFix? {
        val function = generateToString(declaration) ?: return null
        return GenerateMembersFix(declaration, listOf(function), KotlinBundle.message("action.generate.tostring.name"))
    }

    context(_: KaSession)
    private fun generateToString(declaration: KtClassOrObject): String? {
        val template = KotlinToStringTemplatesManager.getInstance().defaultTemplate.template ?: return null
        val properties = getPropertiesToUseInGeneratedMember(declaration)
        return GenerateEqualsAndHashCodeUtils.generateToString(declaration, properties, template)?.text
    }

    private class GenerateMembersFix(
        element: KtClassOrObject,
        private val functionTexts: List<String>,
        private val text: @IntentionName String,
        private val priority: PriorityAction.Priority = PriorityAction.Priority.NORMAL,
    ) : KotlinPsiUpdateModCommandAction.ElementContextless<KtClassOrObject>(element) {

        override fun getFamilyName(): @IntentionFamilyName String = text

        override fun getActionPresentation(context: ActionContext, element: KtClassOrObject): Presentation =
            Presentation.of(text).withPriority(priority)

        /**
         * The fixes of one class have different texts, so the text of Fix All names only a part of the change.
         */
        override fun addFixAllOption(context: ActionContext, element: KtClassOrObject): Boolean = false

        override fun invoke(context: ActionContext, element: KtClassOrObject, updater: ModPsiUpdater) {
            val psiFactory = KtPsiFactory.contextual(element)
            for (functionText in functionTexts) {
                shortenReferences(element.addMemberDeclaration(psiFactory.createFunction(functionText)))
            }
        }
    }
}
