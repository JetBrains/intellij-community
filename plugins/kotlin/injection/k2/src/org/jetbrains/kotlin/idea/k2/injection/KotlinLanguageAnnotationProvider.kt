// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.injection

import com.intellij.codeInsight.AnnotationUtil
import com.intellij.codeInsight.InferredAnnotationProvider
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifierListOwner
import org.jetbrains.kotlin.analysis.api.javaInterop.KaElementJavaView
import org.jetbrains.kotlin.analysis.api.rendering.KaPiece
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderingOutput
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtParameter

private val LANGUAGE_CLASS_ID = ClassId.topLevel(FqName(AnnotationUtil.LANGUAGE))
internal class KotlinLanguageAnnotationProvider : InferredAnnotationProvider {
    override fun findInferredAnnotation(listOwner: PsiModifierListOwner, annotationFQN: String): PsiAnnotation? {
        if (annotationFQN != AnnotationUtil.LANGUAGE) return null
        if (listOwner !is PsiMethod || listOwner !is KaElementJavaView || listOwner.containingClass?.isAnnotationType != true) return null
        val parameter = listOwner.kotlinOrigin as? KtParameter ?: return null
        if (parameter.annotationEntries.isEmpty()) return null

        return analyze(parameter) {
            val annotation = parameter.symbol.annotations[LANGUAGE_CLASS_ID].firstOrNull() ?: return null
            val args = KaRenderingOutput.plainString()
            KaRenderer.default.render(annotation, KaPiece.AnnotationValues, args)
            JavaPsiFacade.getElementFactory(listOwner.project).createAnnotationFromText(
                "@$annotationFQN$args", listOwner
            )
        }
    }

    override fun findInferredAnnotations(listOwner: PsiModifierListOwner): List<PsiAnnotation> =
        listOfNotNull(findInferredAnnotation(listOwner, AnnotationUtil.LANGUAGE))
}