// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.lang.completion.modcommand

import com.intellij.codeInsight.completion.CompletionUtilCore
import com.intellij.codeInsight.lookup.EqTailType
import com.intellij.modcompletion.CommonCompletionItem
import com.intellij.modcompletion.ModCompletionItemPresentation
import com.intellij.modcompletion.ModCompletionItemProvider
import com.intellij.modcompletion.ModCompletionResult
import com.intellij.openapi.util.text.MarkupText
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiPackage
import com.intellij.psi.PsiSubstitutor
import com.intellij.psi.PsiType
import com.intellij.psi.impl.light.LightElement
import com.intellij.util.ThreeState
import org.jetbrains.plugins.groovy.lang.completion.AnnotationAttributeCompletionResultProcessor
import org.jetbrains.plugins.groovy.lang.completion.CompleteReferenceExpression
import org.jetbrains.plugins.groovy.lang.completion.GrPropertyForCompletion
import org.jetbrains.plugins.groovy.lang.completion.GroovyCompletionUtil
import org.jetbrains.plugins.groovy.lang.lexer.GroovyTokenTypes
import org.jetbrains.plugins.groovy.lang.psi.api.GroovyResolveResult
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrField
import org.jetbrains.plugins.groovy.lang.psi.api.toplevel.imports.GrImportStatement
import org.jetbrains.plugins.groovy.lang.psi.impl.statements.expressions.GrReferenceExpressionImpl

/**
 * Fields, methods, properties and variables a Groovy reference expression can refer to, and the attribute names of an annotation, for
 * ModCompletion. The variants are found by [CompleteReferenceExpression], the same search the classic completion uses, including the
 * star imports and the default imports, and an element imported under another name is completed under that name.
 * A method gets the parentheses of a call, see [GroovyMethodCallCompletionItem].
 * An item shows what the classic completion shows: the parameters of a method after its name, and the type of a variable or the return
 * type of a method on the right.
 */
internal class GroovyReferenceItemProvider : ModCompletionItemProvider {

  override fun provideItems(context: ModCompletionItemProvider.CompletionContext, sink: ModCompletionResult) {
    val ref = context.position.parent as? GrReferenceExpressionImpl ?: return
    CompleteReferenceExpression.findAnnotationWhoseAttributeIsCompleted(ref)?.let { annotation ->
      AnnotationAttributeCompletionResultProcessor(annotation).processAttributes { sink.accept(attributeItem(it)) }
    }
    val acceptProperty = object : CompleteReferenceExpression.PropertyConsumer {
      override fun consumeProperty(property: GrPropertyForCompletion, type: PsiType?) {
        sink.accept(CommonCompletionItem(property.name)
                      .withObject(property)
                      .withPresentation(presentation(property.name, null, type?.presentableText)))
      }

      // under the name of the import and with the declared type, as in the classic completion
      override fun consumeFieldProperty(field: GrField, resolveResult: GroovyResolveResult) {
        val name = GroovyCompletionUtil.getImportedLookupString(resolveResult) ?: field.name
        if (!context.matcher().prefixMatches(name)) return
        sink.accept(CommonCompletionItem(name)
                      .withObject(field)
                      .withPresentation(presentation(name, null, GroovyCompletionUtil.getTypeText(field, resolveResult.substitutor, null))))
      }
    }
    val candidates = CompleteReferenceExpression.collectCandidates(context.matcher(), ref, context, acceptProperty)
    val found = candidates.mapNotNullTo(HashSet()) { it.element }
    // `BigDecimal`, `import a.*`, `import static a.B.*`
    val fromComplexImports = CompleteReferenceExpression.collectComplexImportCandidates(context.matcher(), ref, context, acceptProperty)
      .filter { it.element !in found }
    // `foo.&bar` is a method pointer, not a call
    val methodPointer = ref.dotTokenType == GroovyTokenTypes.mMEMBER_POINTER
    val variants = (candidates.asList() + fromComplexImports).mapNotNull { candidate ->
      val element = candidate.element as? PsiNamedElement ?: return@mapNotNull null
      // a package of an import is no variant, as in the classic completion
      if (element is PsiPackage && candidate.currentFileResolveContext is GrImportStatement) return@mapNotNull null
      if (isDeclaredDuringCompletion(element)) return@mapNotNull null
      val name = GroovyCompletionUtil.getImportedLookupString(candidate) ?: element.name ?: return@mapNotNull null
      Variant(candidate, element, name)
    }
    val overloads = variants.filter { it.element is PsiMethod }.groupBy({ it.name }, { it.element as PsiMethod })
    for ((candidate, element, name) in variants) {
      val presentation = presentation(name, GroovyCompletionUtil.getTailText(element, candidate.substitutor),
                                      GroovyCompletionUtil.getTypeText(element, candidate.substitutor, ref))
      if (element is PsiMethod && !methodPointer) {
        sink.accept(GroovyMethodCallCompletionItem(element, hasParameters(overloads[name].orEmpty()), presentation, name))
      }
      else {
        sink.accept(CommonCompletionItem(name).withObject(element).withPresentation(presentation))
      }
    }
  }

  /**
   * A variant of the reference and the name it is completed under: the name of an import for an element imported under another name
   * (`import a.B as C`), its own name otherwise.
   */
  private data class Variant(val candidate: GroovyResolveResult, val element: PsiNamedElement, val name: String)

  /** An attribute name in an annotation (`@Anno(va)`) gets ` = ` after it, as in the classic completion. */
  private fun attributeItem(attribute: PsiMethod): CommonCompletionItem =
    CommonCompletionItem(attribute.name)
      .withObject(attribute)
      .withPresentation(presentation(attribute.name, null, GroovyCompletionUtil.getTypeText(attribute, PsiSubstitutor.EMPTY, null)))
      .withTail(EqTailType())

  private fun presentation(name: String, tailText: String?, typeText: String?): ModCompletionItemPresentation {
    val mainText = MarkupText.plainText(name).let { if (tailText.isNullOrEmpty()) it else it.concat(tailText, MarkupText.Kind.NORMAL) }
    val presentation = ModCompletionItemPresentation(mainText)
    return if (typeText.isNullOrEmpty()) presentation else presentation.withDetailText(MarkupText.plainText(typeText))
  }

  private fun hasParameters(overloads: List<PsiMethod>): ThreeState {
    val withParameters = overloads.any { it.hasParameters() }
    val withoutParameters = overloads.any { !it.hasParameters() }
    return when {
      withParameters && withoutParameters -> ThreeState.UNSURE
      withParameters -> ThreeState.YES
      else -> ThreeState.NO
    }
  }

  private fun isDeclaredDuringCompletion(element: PsiNamedElement): Boolean =
    element is LightElement && element.name?.contains(CompletionUtilCore.DUMMY_IDENTIFIER_TRIMMED) == true
}
