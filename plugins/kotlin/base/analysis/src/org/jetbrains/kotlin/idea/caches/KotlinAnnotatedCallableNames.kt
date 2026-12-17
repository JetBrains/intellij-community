// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.caches

import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.search.GlobalSearchScope
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.analysis.api.evaluation.evaluate
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.base.facet.stableName
import org.jetbrains.kotlin.idea.base.projectStructure.scope.KotlinSourceFilterScope
import org.jetbrains.kotlin.idea.base.psi.KotlinPsiHeuristics
import org.jetbrains.kotlin.idea.stubindex.KotlinAnnotationsIndex
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.load.java.JvmAbi
import org.jetbrains.kotlin.name.NameUtils
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtEscapeStringTemplateEntry
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtModifierListOwner
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

@ApiStatus.Internal
object KotlinAnnotatedCallableNames {
    fun collect(
        project: Project,
        annotationFqn: String,
        scope: GlobalSearchScope,
        callableNames: MutableSet<String>,
        annotationNames: MutableSet<String>
    ) {
        val kotlinScope = KotlinSourceFilterScope.everything(
            GlobalSearchScope.getScopeRestrictedByFileTypes(scope, KotlinFileType.INSTANCE), project
        )
        for (annotation in KotlinAnnotationsIndex[StringUtil.getShortName(annotationFqn), project, kotlinScope]) {
            ProgressManager.checkCanceled()
            val declaration = annotation.getStrictParentOfType<KtDeclaration>() ?: continue
            collectDeclaration(declaration, callableNames, annotationNames)
        }
    }

    private fun collectDeclaration(
        declaration: KtDeclaration,
        callableNames: MutableSet<String>,
        annotationNames: MutableSet<String>
    ) {
        when (declaration) {
            is KtClassOrObject -> {
                if (declaration is KtClass && declaration.isAnnotation()) declaration.fqName?.asString()?.let(annotationNames::add)
            }
            is KtConstructor<*> -> declaration.getStrictParentOfType<KtClassOrObject>()?.name?.let(callableNames::add)
            is KtNamedFunction -> collectCallableNames(declaration, callableNames)
            is KtProperty -> collectCallableNames(declaration, callableNames)
            is KtPropertyAccessor -> collectCallableNames(declaration.property, callableNames)
            is KtParameter -> {
                declaration.getStrictParentOfType<KtDeclaration>()?.let { collectDeclaration(it, callableNames, annotationNames) }
                if (declaration.hasValOrVar()) collectCallableNames(declaration, callableNames)
            }
        }
    }

    private fun collectCallableNames(declaration: KtCallableDeclaration, names: MutableSet<String>) {
        val name = declaration.name ?: return
        val possibleNames = mutableSetOf(name)
        if (declaration is KtProperty || declaration is KtParameter) {
            possibleNames.add(JvmAbi.getterName(name))
            possibleNames.add(JvmAbi.setterName(name))
        }
        names.addAll(possibleNames)
        if (declaration.hasModifier(KtTokens.INTERNAL_KEYWORD) && declaration.getStrictParentOfType<KtClassOrObject>() != null) {
            val module = ModuleUtilCore.findModuleForPsiElement(declaration)
            if (module != null) {
                val moduleName = NameUtils.sanitizeAsJavaIdentifier(module.stableName.asString().removeSurrounding("<", ">"))
                possibleNames.mapTo(names) { "$it\$$moduleName" }
            }
        }
        collectJvmNames(declaration, names)
        if (declaration is KtProperty) {
            for (accessor in declaration.accessors) {
                collectJvmNames(accessor, names)
            }
        }
    }

    private fun collectJvmNames(declaration: KtModifierListOwner, names: MutableSet<String>) {
        for (annotation in declaration.annotationEntries) {
            val name = annotation.shortName?.asString() ?: continue
            if (name != "JvmName" && "JvmName" !in KotlinPsiHeuristics.unwrapImportAlias(annotation.containingKtFile, name)) continue
            val expression = annotation.valueArguments.singleOrNull()?.getArgumentExpression() ?: continue
            if (expression !is KtStringTemplateExpression ||
                expression.entries.any { it !is KtLiteralStringTemplateEntry && it !is KtEscapeStringTemplateEntry }
            ) {
                analyze(expression) { (expression.evaluate()?.value as? String)?.let(names::add) }
                continue
            }
            val value = StringBuilder()
            for (entry in expression.entries) {
                when (entry) {
                    is KtLiteralStringTemplateEntry -> value.append(entry.text)
                    is KtEscapeStringTemplateEntry -> value.append(entry.unescapedValue)
                }
            }
            names.add(value.toString())
        }
    }
}
