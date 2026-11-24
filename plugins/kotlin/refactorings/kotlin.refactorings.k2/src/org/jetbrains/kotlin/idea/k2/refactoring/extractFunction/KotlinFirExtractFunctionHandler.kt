// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.refactoring.extractFunction

import com.intellij.codeInsight.template.impl.TemplateState
import com.intellij.ide.util.PropertiesComponent
import com.intellij.java.refactoring.JavaRefactoringBundle
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.concurrency.annotations.RequiresWriteLock
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.resolution.isSuccessful
import org.jetbrains.kotlin.analysis.api.resolution.tryResolveCall
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.base.analysis.api.utils.analyzeInModalWindow
import org.jetbrains.kotlin.idea.base.psi.unifier.toRange
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ui.KotlinFirExtractFunctionDialog
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.extractionEngine.ExtractionDataAnalyzer
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.extractionEngine.ExtractionEngineHelper
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.extractionEngine.Generator
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.extractionEngine.createExtractionEngine
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.extractionEngine.validate
import org.jetbrains.kotlin.idea.refactoring.findElementsToExtract
import org.jetbrains.kotlin.idea.refactoring.findSingleElementToExtract
import org.jetbrains.kotlin.idea.refactoring.getExtractionContainers
import org.jetbrains.kotlin.idea.refactoring.introduce.extractFunction.AbstractExtractKotlinFunctionHandler
import org.jetbrains.kotlin.idea.refactoring.introduce.extractFunction.AbstractInplaceExtractionHelper
import org.jetbrains.kotlin.idea.refactoring.introduce.extractFunction.EXTRACT_FUNCTION
import org.jetbrains.kotlin.idea.refactoring.introduce.extractFunction.EXTRACT_FUNCTION_SHOULD_COLLAPSE_BODY
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.AnalysisResult
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.ExtractionGeneratorOptions
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.IExtractableCodeDescriptor
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.processDuplicates
import org.jetbrains.kotlin.idea.refactoring.introduce.getPhysicalTextRange
import org.jetbrains.kotlin.idea.refactoring.introduce.substringContextOrThis
import org.jetbrains.kotlin.idea.refactoring.introduce.targetSiblingInContainer
import org.jetbrains.kotlin.idea.refactoring.introduce.validateExpressionElements
import org.jetbrains.kotlin.idea.util.ElementKind
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.psiUtil.isIdentifier

class KotlinFirExtractFunctionHandler(
    private val acceptAllScopes: Boolean = false,
    private val helper: ExtractionEngineHelper = InplaceExtractionHelper(acceptAllScopes)
) :
    AbstractExtractKotlinFunctionHandler(acceptAllScopes, true) {

    object InteractiveExtractionHelper : ExtractionEngineHelper(EXTRACT_FUNCTION) {
        @OptIn(KaAllowAnalysisOnEdt::class)
        override fun configureAndRun(
            project: Project,
            editor: Editor,
            descriptorWithConflicts: ExtractableCodeDescriptorWithConflicts,
            onFinish: (ExtractionResult) -> Unit
        ) {
            fun afterFinish(extraction: ExtractionResult) {
                processDuplicates(extraction.duplicateReplacers, project, editor)
                onFinish(extraction)
            }
            allowAnalysisOnEdt {
                KotlinFirExtractFunctionDialog(descriptorWithConflicts.descriptor.extractionData.project, descriptorWithConflicts) {
                    doRefactor(ExtractionGeneratorConfiguration(it, withCollapseOption(project)), ::afterFinish)
                }.show()
            }
        }
    }

    class InplaceExtractionHelper(private val acceptAllScopes: Boolean) : ExtractionEngineHelper(EXTRACT_FUNCTION),
                                                                          AbstractInplaceExtractionHelper<KaType, ExtractionResult, ExtractableCodeDescriptorWithConflicts> {
        override fun createRestartHandler(): AbstractExtractKotlinFunctionHandler =
            KotlinFirExtractFunctionHandler(acceptAllScopes, InteractiveExtractionHelper)

        override fun createInplaceRestartHandler(): AbstractExtractKotlinFunctionHandler =
            KotlinFirExtractFunctionHandler(acceptAllScopes, this)

        override fun doRefactor(
            descriptor: IExtractableCodeDescriptor<KaType>, onFinish: (ExtractionResult) -> Unit
        ) {
            val configuration =
                ExtractionGeneratorConfiguration(descriptor as ExtractableCodeDescriptor, withCollapseOption(descriptor.context.project))
            doRefactor(configuration, onFinish)
        }

        override fun configureAndRun(
            project: Project,
            editor: Editor,
            descriptorWithConflicts: ExtractableCodeDescriptorWithConflicts,
            onFinish: (ExtractionResult) -> Unit
        ) {
            super.configureAndRun(project, editor, descriptorWithConflicts, onFinish)
        }

        @Nls
        override fun getIdentifierError(file: KtFile, variableRange: TextRange): String? {
            val call = PsiTreeUtil.findElementOfClassAtOffset(file, variableRange.startOffset, KtCallExpression::class.java, false) ?: return null
            val name = file.viewProvider.document.getText(variableRange)
            return if (!name.isIdentifier()) {
                JavaRefactoringBundle.message("template.error.invalid.identifier.name")
            } else if (analyzeInModalWindow(file, KotlinBundle.message("fix.change.signature.prepare")) {
                call.tryResolveCall()?.isSuccessful == false
            }) {
                JavaRefactoringBundle.message("extract.method.error.method.conflict")
            } else {
                null
            }
        }
    }

    override fun doInvoke(
        editor: Editor,
        file: KtFile,
        elements: List<PsiElement>,
        targetSibling: PsiElement
    ) {

        val data = ActionUtil.underModalProgress(file.project, KotlinBundle.message("fix.change.signature.prepare")) {
            createExtractFunctionData(file, elements, targetSibling)
        } ?: return

        createExtractionEngine(helper).run(editor, data)
    }

    override fun restart(
        templateState: TemplateState,
        file: KtFile,
        restartInplace: Boolean
    ): Boolean {
        if (helper is InplaceExtractionHelper) {
            helper.restart(templateState, file, restartInplace)
            return true
        }
        return false
    }

    companion object {
        private val EXPRESSION_ONLY = listOf(ElementKind.EXPRESSION)

        @ApiStatus.Experimental
        @RequiresReadLock
        fun prepareExtractedResult(file: KtFile, selection: TextRange): ExtractedResult? {
            val elements = findSingleElementToExtract(file, selection, EXPRESSION_ONLY)?.let(::listOf)
                ?: findElementsToExtract(file, selection, EXPRESSION_ONLY)
            if (elements.isEmpty() || validateExpressionElements(elements) != null) return null
            val parent = PsiTreeUtil.findCommonParent(elements.map { it.substringContextOrThis }) ?: return null
            val container = parent.getExtractionContainers(elements.size == 1, includeAll = false, acceptScript = true).firstOrNull()
                ?: return null
            val targetSibling = targetSiblingInContainer(elements, container) ?: return null
            val data = createExtractFunctionData(file, elements, targetSibling) ?: return null
            return try {
                val analysis = ExtractionDataAnalyzer(data).performAnalysis()
                val descriptor = analysis.descriptor as? ExtractableCodeDescriptor
                val errors = when (analysis.status) {
                    AnalysisResult.Status.CRITICAL_ERROR,
                    AnalysisResult.Status.NON_CRITICAL_ERROR ->
                        analysis.messages.map { it.renderMessage() }
                    AnalysisResult.Status.SUCCESS -> {
                        checkNotNull(descriptor)
                        descriptor.validate().conflicts.values().takeIf { it.isNotEmpty() }?.toList()
                    }
                }
                ExtractedResult(data, descriptor, errors, analysis.status)
            } catch (e: Throwable) {
                Disposer.dispose(data)
                throw e
            }
        }
    }

    @ApiStatus.Experimental
    class ExtractedResult internal constructor(
        private val data: ExtractionData,
        private val descriptor: ExtractableCodeDescriptor?,
        val errorMessages: List<@Nls String>?,
        val status: AnalysisResult.Status,
    ) : AutoCloseable {
        val selection: TextRange = data.originalRange.getPhysicalTextRange()

        @RequiresWriteLock
        fun extract(): KtNamedDeclaration {
            check(errorMessages == null) { "The extraction has conflicts" }
            val config = ExtractionGeneratorConfiguration(checkNotNull(descriptor), withCollapseOption(data.project))
            val result = Generator.generateDeclaration(config, null)
            try {
                return result.declaration
            } finally {
                Disposer.dispose(result)
            }
        }

        override fun close() {
            Disposer.dispose(data)
        }
    }
}

private fun createExtractFunctionData(file: KtFile, elements: List<PsiElement>, targetSibling: PsiElement): ExtractionData? {
    val adjustedElements = (elements.singleOrNull() as? KtBlockExpression)?.statements ?: elements
    if (adjustedElements.isEmpty()) return null
    return ExtractionData(file, adjustedElements.toRange(false), targetSibling)
}

private fun withCollapseOption(project: Project): ExtractionGeneratorOptions =
    ExtractionGeneratorOptions.DEFAULT.copy(
        allowExpressionBody = PropertiesComponent.getInstance(project)
            .getBoolean(EXTRACT_FUNCTION_SHOULD_COLLAPSE_BODY, true)
    )