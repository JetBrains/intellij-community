// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.kotlin.idea.search.ideaExtensions

import com.intellij.openapi.application.QueryExecutorBase
import com.intellij.openapi.application.ReadActionProcessor
import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiReference
import com.intellij.psi.search.searches.MethodReferencesSearch
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiUtil
import com.intellij.util.Processor
import org.jetbrains.kotlin.idea.base.util.restrictToKotlinSources
import org.jetbrains.kotlin.idea.references.KtDefaultAnnotationArgumentReference
import org.jetbrains.kotlin.idea.references.KtSimpleNameReference
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.containingClass
import org.jetbrains.kotlin.psi.psiUtil.getParentOfTypeAndBranch

class DefaultAnnotationParameterKotlinImplicitReferenceSearcher :
    QueryExecutorBase<PsiReference, ReferencesSearch.SearchParameters>() {
    override fun processQuery(queryParameters: ReferencesSearch.SearchParameters, consumer: Processor<in PsiReference>) {
        runReadAction {
            val originalParameter = queryParameters.elementToSearch as? KtParameter ?: return@runReadAction null
            if (!originalParameter.hasValOrVar()) return@runReadAction null
            if (originalParameter.name != PsiAnnotation.DEFAULT_REFERENCED_METHOD_NAME) return@runReadAction null
            val annotationClass = originalParameter.containingClass()?.takeIf { it.isAnnotation() } ?: return@runReadAction null
            val kotlinOptions = (queryParameters as? KotlinAwareReferencesSearchParameters)?.kotlinOptions
                ?: KotlinReferencesSearchOptions.Empty
            ReferencesSearch.search(
                KotlinReferencesSearchParameters(
                    annotationClass,
                    queryParameters.effectiveSearchScope.restrictToKotlinSources(),
                    queryParameters.isIgnoreAccessScope,
                    kotlinOptions = kotlinOptions
                )
            )
        }?.forEach(createReferenceProcessor(consumer))
    }
}

class DefaultAnnotationMethodKotlinImplicitReferenceSearcher :
    QueryExecutorBase<PsiReference, MethodReferencesSearch.SearchParameters>(true) {
    private val PsiMethod.isDefaultAnnotationMethod: Boolean
        get() = PsiUtil.isAnnotationMethod(this) && name == PsiAnnotation.DEFAULT_REFERENCED_METHOD_NAME && parameterList.parametersCount == 0

    override fun processQuery(queryParameters: MethodReferencesSearch.SearchParameters, consumer: Processor<in PsiReference>) {
        if (queryParameters is KotlinMethodReferencesSearchParameters && !queryParameters.searchInKotlinFiles) return

        runReadAction {
            val method = queryParameters.method
            if (!method.isDefaultAnnotationMethod) return@runReadAction null
            val annotationClass = method.containingClass ?: return@runReadAction null
            val searchScope = queryParameters.effectiveSearchScope.restrictToKotlinSources()
            ReferencesSearch.search(annotationClass, searchScope)
        }?.forEach(createReferenceProcessor(consumer))
    }
}

private fun createReferenceProcessor(consumer: Processor<in PsiReference>) = object : ReadActionProcessor<PsiReference>() {
    override fun processInReadAction(reference: PsiReference): Boolean {
        if (reference !is KtSimpleNameReference) return true
        val annotationEntry = reference.expression.getParentOfTypeAndBranch<KtAnnotationEntry> { typeReference } ?: return true
        val argument = annotationEntry.valueArguments.singleOrNull() as? KtValueArgument ?: return true
        val implicitRef = argument.references.firstNotNullOfOrNull { it as? KtDefaultAnnotationArgumentReference } ?: return true
        return consumer.process(implicitRef)
    }
}
