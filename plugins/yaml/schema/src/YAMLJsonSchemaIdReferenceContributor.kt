// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml

import com.intellij.codeInsight.completion.CodeCompletionHandlerBase
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons.FileTypes.JsonSchema
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.text.StringUtil
import com.intellij.patterns.PatternCondition
import com.intellij.patterns.PlatformPatterns
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.PsiReferenceContributor
import com.intellij.psi.PsiReferenceProvider
import com.intellij.psi.PsiReferenceRegistrar
import com.intellij.util.ProcessingContext
import com.intellij.util.asSafely
import com.jetbrains.jsonSchema.ide.JsonSchemaService
import com.jetbrains.jsonSchema.impl.JsonSchemaByCommentProvider
import com.jetbrains.jsonSchema.impl.JsonSchemaServiceImpl
import org.jetbrains.yaml.psi.YAMLDocument
import org.jetbrains.yaml.psi.YAMLMapping

class YAMLJsonSchemaIdReferenceContributor : PsiReferenceContributor() {
  override fun registerReferenceProviders(registrar: PsiReferenceRegistrar) {
    registrar.registerReferenceProvider(
      PlatformPatterns.psiComment().with(TopDocumentComment), object : PsiReferenceProvider() {
      override fun getReferencesByElement(element: PsiElement, context: ProcessingContext): Array<PsiReference> {
        val charSequence = StringUtil.newBombedCharSequence(element.node.chars, 300)
        val inComment = JsonSchemaByCommentProvider.detectInComment(charSequence) ?: return emptyArray()
        return arrayOf(JsonSchemaIdReference(element, inComment))
      }
    }
    )
  }
}

private object TopDocumentComment : PatternCondition<PsiComment?>("inTopOfDocument") {
  override fun accepts(t: PsiComment, context: ProcessingContext?): Boolean {
    var element: PsiElement = t
    element = element.parent.takeIf { it is YAMLMapping } ?: element
    element = element.parent.takeIf { it is YAMLDocument } ?: element
    return element.parent is PsiFile
  }
}

class JsonSchemaIdReference(element: PsiElement,
                            rangeInElement: TextRange) : PsiReferenceBase.Immediate<PsiElement>(element, rangeInElement, true, element) {

  override fun getVariants(): Array<Any> {
    val project = this.element.project
    val schemaService = JsonSchemaService.Impl.get(project)
    val virtualFile = this.element.containingFile?.originalFile?.virtualFile
    val restrictRemote = virtualFile != null && schemaService.shouldRestrictSchemaReferences(virtualFile)
    val schemas = if (restrictRemote) {
      (schemaService as? JsonSchemaServiceImpl)?.getAllUserVisibleSchemas(false).orEmpty()
    }
    else {
      schemaService.allUserVisibleSchemas
    }
    return schemas
      .filter { it.provider == null || it.provider?.remoteSource != null }
      .map { jsonSchemaInfo ->
        val url = jsonSchemaInfo.getUrl(project)
        LookupElementBuilder.create(url).withIcon(JsonSchema)
      }.toTypedArray()

  }
}

class YAMLJsonSchemaInCommentCompletionContributor : CompletionContributor(), DumbAware {
  init {
    extend(CompletionType.BASIC, PlatformPatterns.psiComment().with(TopDocumentComment),
           object : CompletionProvider<CompletionParameters?>() {
             override fun addCompletions(parameters: CompletionParameters, context: ProcessingContext, result: CompletionResultSet) {

               val psiComment = parameters.originalPosition?.asSafely<PsiComment>() ?: return
               val trimmedBody = psiComment.text.removePrefix("#").trimStart()

               for (schemaComment in JsonSchemaByCommentProvider.schemaCommentsForCompletion) {
                 if (trimmedBody.isBlank() ||
                     trimmedBody.length != schemaComment.length && schemaComment.startsWith(trimmedBody, true)) {
                   result.addElement(
                     LookupElementBuilder.create(schemaComment)
                       .withIcon(JsonSchema)
                       .withTypeText("JSON Schema specifying comment", true)
                       .withInsertHandler(
                         InsertHandler { context: InsertionContext, item: LookupElement? ->
                           context.laterRunnable = Runnable {
                             CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(context.project, context.editor)
                           }
                         })
                   )
                 }

               }

             }
           })
  }
}