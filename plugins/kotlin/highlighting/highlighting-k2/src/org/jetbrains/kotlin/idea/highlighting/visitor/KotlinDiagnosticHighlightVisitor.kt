// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.highlighting.visitor

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.impl.HighlightInfoType
import com.intellij.codeInsight.daemon.impl.HighlightRangeExtension
import com.intellij.codeInsight.daemon.impl.HighlightVisitor
import com.intellij.codeInsight.daemon.impl.analysis.HighlightInfoHolder
import com.intellij.codeInsight.daemon.impl.analysis.HighlightingLevelManager
import com.intellij.codeInsight.hint.DeclarationRangeUtil
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.IntentionActionWithOptions
import com.intellij.codeInsight.quickfix.UnresolvedReferenceQuickFixProvider
import com.intellij.concurrency.JobLauncher
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Attachment
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.createSmartPointer
import com.intellij.psi.impl.IncompleteModelUtil.isIncompleteModel
import com.intellij.xml.util.XmlStringUtil
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.diagnostics.KaDiagnostic
import org.jetbrains.kotlin.analysis.api.diagnostics.KaDiagnosticWithPsi
import org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity
import org.jetbrains.kotlin.analysis.api.diagnostics.diagnostics
import org.jetbrains.kotlin.analysis.api.diagnostics.getDefaultMessageWithFactoryName
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.lifetime.KaLifetimeOwner
import org.jetbrains.kotlin.analysis.api.lifetime.KaLifetimeToken
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.session.useSiteSession
import org.jetbrains.kotlin.idea.base.analysis.injectionRequiresOnlyEssentialHighlighting
import org.jetbrains.kotlin.idea.base.analysis.isInjectedFileShouldBeAnalyzed
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixService
import org.jetbrains.kotlin.idea.highlighter.operationReferenceForBinaryExpressionOrThis
import org.jetbrains.kotlin.idea.highlighting.K2HighlightingBundle
import org.jetbrains.kotlin.idea.highlighting.analyzers.ignoreIncompleteModeDiagnostics
import org.jetbrains.kotlin.idea.inspections.suppress.CompilerWarningIntentionAction
import org.jetbrains.kotlin.idea.inspections.suppress.KotlinSuppressableWarningProblemGroup
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.statistics.compilationError.KotlinCompilationErrorFrequencyStatsCollector
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtCodeFragment
import org.jetbrains.kotlin.psi.KtDeclarationContainer
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import kotlin.coroutines.cancellation.CancellationException
import kotlin.jvm.java

/**
 * The number of declarations which the warmup collects between two checks for the cancellation.
 */
private const val DECLARATIONS_PER_CANCELLATION_CHECK = 16

internal class KotlinDiagnosticHighlightVisitor : HighlightVisitor, HighlightRangeExtension {
    /**
     * The collector of the diagnostics. It exists only while [analyze] runs.
     */
    private var visitDiagnostics: VisitDiagnostics? = null
    override fun suitableForFile(file: PsiFile): Boolean {
        return shouldHighlightDiagnostics(file)
    }

    override fun analyze(file: PsiFile, updateWholeFile: Boolean, holder: HighlightInfoHolder, action: Runnable): Boolean {
        try {
            val contextFile = holder.contextFile as? KtFile
                ?: error("${KtFile::class.simpleName} files expected but got ${holder.contextFile::class.simpleName}")

            analyzeDuringVisit(contextFile, holder, action)
        } catch (e: Throwable) {
            rethrowControlFlowException(e)
            // TODO: Port KotlinHighlightingSuspender to K2 to avoid the issue with infinite highlighting loop restart
            throw e
        } finally {
            // do not leak Editor, since KotlinDiagnosticHighlightVisitor is a project-level extension
            this.visitDiagnostics = null
        }

        return true
    }

    /**
     * Runs the visit of the platform, the [action], while [VisitDiagnostics] collects the diagnostics.
     */
    private fun analyzeDuringVisit(file: KtFile, holder: HighlightInfoHolder, action: Runnable) {
        analyze(file) {
            val diagnostics = VisitDiagnostics(file, holder, useSiteSession)
            visitDiagnostics = diagnostics

            // Trigger additional resolution under `analyze` block to have the session on the stack
            // to avoid stop-the-world and GC optimizations
            if (Registry.`is`(key = "kotlin.highlighting.warmup", defaultValue = true)) {
                triggerCollectingDiagnosticsAndThen(file) {
                    action.run()
                }
            } else {
                action.run()
            }

            diagnostics.recordCompilationErrors()
        }
    }

    /**
     * Collects the diagnostics of the [file] and reports them while the platform visits its elements.
     *
     * The platform visits the elements in the post-order, and the elements of the [priorityRange] come first.
     * The platform also replaces the highlighting of each element when it visits the element.
     * So the diagnostics of an element must be known when the platform visits it.
     *
     * Inside the [priorityRange], the collector reports the direct diagnostics of each element.
     * These are the diagnostics reported on the element itself.
     * The first element outside the [priorityRange] switches the collector to the diagnostics of the whole [file].
     * The warmup analyzes the declarations of the file in parallel, so this query can read cached results.
     * The platform does not visit an element twice, so no diagnostic is reported twice.
     *
     * The registry key `kotlin.highlighting.diagnostics.mode` can select another [DiagnosticsMode].
     */
    private inner class VisitDiagnostics(
        private val file: KtFile,
        private val holder: HighlightInfoHolder,
        private val session: KaSession,
    ) : KaLifetimeOwner {
        override val token: KaLifetimeToken
            get() = session.token

        /**
         * The range which the platform visits first, usually the visible part of the editor.
         */
        private val priorityRange: TextRange = holder.annotationSession.priorityRange

        private val mode: DiagnosticsMode = DiagnosticsMode.current()

        /**
         * The highlighting builders of all diagnostics of the [file], grouped by their PSI elements.
         * They exist only after the visit leaves the [priorityRange].
         */
        private var fileDiagnostics: Map<PsiElement, List<HighlightInfo.Builder>>? = null

        /**
         * The factory names of the errors which [convertDiagnostics] saw, including the errors that the highlighting does not show.
         */
        private val errorFactoryNames = mutableListOf<String>()

        context(session: KaSession)
        private fun collectFileDiagnostics(): Map<PsiElement, List<HighlightInfo.Builder>> {
            // The diagnostics of the whole file include the diagnostics of the priority range again.
            errorFactoryNames.clear()

            // psi elements in the list can duplicate, but infrequently
            val destination = HashMap<PsiElement, List<HighlightInfo.Builder>>()
            convertDiagnostics(file.diagnostics()) { psiElement, builders ->
                destination.compute(psiElement) { _, oldList -> if (oldList == null) builders else oldList + builders }
            }

            return destination
        }

        fun recordCompilationErrors() {
            KotlinCompilationErrorFrequencyStatsCollector.recordCompilationErrorsHappened(errorFactoryNames.asSequence(), file)
        }

        fun visit(element: PsiElement) {
            context(session) {
                reportDiagnostics(element)
            }
        }

        context(session: KaSession)
        private fun reportDiagnostics(element: PsiElement) {
            val fileDiagnostics = fileDiagnostics
            if (fileDiagnostics == null && usesDirectDiagnostics(element)) {
                convertDiagnostics(element.diagnostics().directOnly(true)) { _, builders -> report(builders) }
                return
            }

            val diagnostics = fileDiagnostics ?: collectFileDiagnostics().also { this.fileDiagnostics = it }
            diagnostics[element]?.let(::report)
        }

        /**
         * Converts the [diagnostics] to highlighting builders and passes the builders of each diagnostic to the [consumer].
         */
        context(session: KaSession)
        private fun convertDiagnostics(
            diagnostics: Sequence<KaDiagnosticWithPsi<*>>,
            consumer: (PsiElement, List<HighlightInfo.Builder>) -> Unit,
        ) {
            val filteredDiagnostics = diagnostics
                .onEach { diagnostic ->
                    if (diagnostic.severity == KaSeverity.ERROR) {
                        errorFactoryNames += diagnostic.factoryName
                    }
                }
                .filterOutCodeFragmentVisibilityErrors(file)
                .filterOutUnusedExpressionWarnings()

            for (diagnostic in filteredDiagnostics) {
                val builders = try {
                    getDiagnosticTextRanges(diagnostic).map { range ->
                        convertToBuilder(file, range, diagnostic)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Logger.getInstance(KotlinDiagnosticHighlightVisitor::class.java)
                        .error("Broken diagnostic", e,
                            Attachment("diagnostics", diagnostic::class.java.simpleName),
                            Attachment("diagnosticText", diagnostic.psi.text))
                    emptyList()
                }

                consumer(diagnostic.psi, builders)
            }
        }

        private fun usesDirectDiagnostics(element: PsiElement): Boolean = when (mode) {
            DiagnosticsMode.FILE -> false
            DiagnosticsMode.HYBRID -> priorityRange.contains(element.textRange)
            DiagnosticsMode.DIRECT -> true
        }

        private fun report(builders: List<HighlightInfo.Builder>) {
            for (builder in builders) {
                val info = builder.create() ?: continue
                holder.add(info)
            }
        }
    }

    /**
     * The way [VisitDiagnostics] collects the diagnostics. The registry key `kotlin.highlighting.diagnostics.mode` selects it.
     */
    private enum class DiagnosticsMode {
        /**
         * The diagnostics of the whole file for all elements.
         */
        FILE,

        /**
         * The direct diagnostics of each element inside the priority range, and the diagnostics of the whole file for the rest.
         */
        HYBRID,

        /**
         * The direct diagnostics of each element.
         */
        DIRECT;

        companion object {
            fun current(): DiagnosticsMode {
                val option = Registry.get("kotlin.highlighting.diagnostics.mode").selectedOption ?: return HYBRID
                return entries.firstOrNull { it.name.equals(option, ignoreCase = true) } ?: HYBRID
            }
        }
    }

    /**
     * This is required to not miss reported elements from [VisitDiagnostics] during [visit].
     *
     * Example:
     * ```kotlin
     * class MyClass {
     *   fun member() {}
     * }
     * ```
     * Let's imagine [KtClass] `MyClass` has a diagnostic.
     * If [KtNamedFunction] `member` has a diagnostic as well, without [isForceHighlightParents]
     * the class diagnostic won't be reported as whole first-child hierarchy above `member` function
     * ([KtClassBody], [KtClass]) will be marked as broken.
     */
    override fun isForceHighlightParents(file: PsiFile): Boolean = file is KtFile

    /**
     * This is a hack to force the Analysis API to calculate and cache the result of diagnostic collectors.
     *
     * [org.jetbrains.kotlin.analysis.api.diagnostics.diagnostics] will resolve the corresponding
     * non-local declaration and calculate diagnostics.
     *
     * The following [org.jetbrains.kotlin.analysis.api.diagnostics.diagnostics] call
     * may see already cached results.
     *
     * In the ideal scenario, most of the declarations should be resolved here on other threads
     * while the initial thread just get information from caches.
     */
    private fun triggerCollectingDiagnosticsAndThen(element: KtElement, furtherAnalysis: ()->Unit) {
        val pointers = collectDeclarations(element).map { it.createSmartPointer() }
        /** call `.diagnostics()` for each declaration of the [pointers] concurrently, while continuing with [furtherAnalysis]*/
        JobLauncher.getInstance().processConcurrentlyAsync(pointers, { pointer ->
            ProgressManager.checkCanceled()
            val declaration = pointer.element
            if (declaration != null) {
                analyze(declaration) {
                    // The query is lazy, so it has to be iterated to force the analysis.
                    declaration.diagnostics().directOnly(true).any()
                }
            }
            true
        }, furtherAnalysis)
    }

    /**
     * Returns the [element] and the declarations of its declaration containers, recursively, in the breadth-first order.
     * The declarations of a class also include the declarations of its companion blocks.
     */
    private fun collectDeclarations(element: KtElement): List<KtElement> {
        val elements = mutableListOf<KtElement>().apply { add(element) }
        var i = 0
        while (i < elements.size) {
            if (i % DECLARATIONS_PER_CANCELLATION_CHECK == 0) ProgressManager.checkCanceled()
            val current = elements[i++] as? KtDeclarationContainer ?: continue
            elements += current.declarations
            if (current is KtClassOrObject) {
                current.companionBlocks.flatMapTo(elements) { it.declarations }
            }
        }

        return elements
    }

    private fun <PSI : PsiElement> Sequence<KaDiagnosticWithPsi<PSI>>.filterOutCodeFragmentVisibilityErrors(file: KtFile): Sequence<KaDiagnosticWithPsi<PSI>> {
        if (file !is KtCodeFragment) return this
        return filterNot { diagnostic ->
            diagnostic.diagnosticClass == KaFirDiagnostic.InvisibleReference::class
                    || diagnostic.diagnosticClass == KaFirDiagnostic.InvisibleSetter::class
        }
    }

    private fun <PSI : PsiElement> Sequence<KaDiagnosticWithPsi<PSI>>.filterOutUnusedExpressionWarnings(): Sequence<KaDiagnosticWithPsi<PSI>> {
        // Remove unused expression diagnostics as they already exist as inspections.
        // TODO(KTIJ-38323): remove this filter entirely once inspection is converted to quickfix.
        return filterNot { diagnostic ->
            diagnostic.diagnosticClass == KaFirDiagnostic.UnusedExpression::class
                    || diagnostic.diagnosticClass == KaFirDiagnostic.UnusedLambdaExpression::class
        }
    }

    private fun getDiagnosticTextRanges(diagnostic: KaDiagnosticWithPsi<*>): Collection<TextRange> {
        val declaration = when (diagnostic) {
            is KaFirDiagnostic.AbstractMemberNotImplemented -> diagnostic.psi
            is KaFirDiagnostic.AbstractClassMemberNotImplemented -> diagnostic.psi
            is KaFirDiagnostic.ManyInterfacesMemberNotImplemented -> diagnostic.psi
            is KaFirDiagnostic.ManyImplMemberNotImplemented -> diagnostic.psi
            else -> return diagnostic.textRanges
        }
        val declarationRange = DeclarationRangeUtil.getDeclarationRange(declaration)
        val startOffset = declaration.modifierList?.textRange?.startOffset
            ?: declaration.getDeclarationKeyword()?.textRange?.startOffset
            ?: declarationRange.startOffset
        return listOf(TextRange(startOffset, declarationRange.endOffset))
    }

    context(session: KaSession)
    private fun convertToBuilder(file: KtFile, range: TextRange, diagnostic: KaDiagnosticWithPsi<*>): HighlightInfo.Builder {
        val isWarning = diagnostic.severity == KaSeverity.WARNING
        val psiElement = diagnostic.psi
        val factoryName = diagnostic.factoryName
        val quickFixService = KotlinQuickFixService.getInstance()
        val quickFixesForDiagnostic = with(quickFixService) { getQuickFixesFor(diagnostic) }
        val fixes = quickFixesForDiagnostic.takeIf { it.isNotEmpty() }
            ?: if (isWarning) listOf(CompilerWarningIntentionAction(factoryName)) else emptyList()
        val problemGroup = if (isWarning) {
            KotlinSuppressableWarningProblemGroup(factoryName)
        } else null

        val builder = createHighlightInfo(diagnostic, range)

        if (problemGroup != null) {
            builder.problemGroup(problemGroup)
        }
        for (quickFixInfo in fixes) {
            // to trigger modCommand.getPresentation() to get `Fix all` and other options
            if (quickFixInfo.asModCommandAction() != null && !quickFixInfo.isAvailable(file.project, null, file)) continue

            val options = mutableListOf<IntentionAction>()
            if (quickFixInfo is IntentionActionWithOptions) {
                options += quickFixInfo.options
            }
            if (problemGroup != null) {
                options += problemGroup.getSuppressActions(psiElement)
            }
            builder.registerFix(quickFixInfo, options, null, null, null)
        }

        registerLazyFixes(builder, quickFixService, diagnostic)

        if (
            diagnostic is KaFirDiagnostic.UnresolvedImport ||
            diagnostic is KaFirDiagnostic.UnresolvedReference ||
            diagnostic is KaFirDiagnostic.UnresolvedReferenceWrongReceiver ||
            diagnostic is KaFirDiagnostic.InvisibleReference
        ) {
            /*
            Two points here:
            1. It's enough to register only the main reference here, because later on we rely on the underlying PSI element anyway.
            2. If the diagnostic points to a binary expression, we use the operation expression to get the reference (see KT-75331).
            */
            val mainReference = (psiElement.operationReferenceForBinaryExpressionOrThis as? KtElement)?.mainReference

            mainReference?.let { ref ->
                UnresolvedReferenceQuickFixProvider.registerUnresolvedReferenceLazyQuickFixes(ref, builder)
            }
        }

        return builder
    }

    context(session: KaSession)
    private fun registerLazyFixes(
        builder: HighlightInfo.Builder,
        quickFixService: KotlinQuickFixService,
        originalDiagnostic: KaDiagnosticWithPsi<*>,
    ) {
        if (!with(quickFixService) { canProduceLazyQuickFixesFor(originalDiagnostic) }) return

        val diagnosticPsiPointer = originalDiagnostic.psi.createSmartPointer()
        val diagnosticFactoryName = originalDiagnostic.factoryName

        builder.registerLazyFixes { registrar ->
            val restoredPsi = diagnosticPsiPointer.element as? KtElement ?: return@registerLazyFixes

            analyze(restoredPsi) {
                val restoredDiagnostics = restoredPsi
                    .diagnostics()
                    .directOnly(true)
                    .filter { it.factoryName == diagnosticFactoryName }

                for (diagnostic in restoredDiagnostics) {
                    for (quickFix in with(quickFixService) { getLazyQuickFixesFor(diagnostic) }) {
                        registrar.register(quickFix)
                    }
                }
            }
        }
    }

    private fun createHighlightInfo(
        diagnostic: KaDiagnosticWithPsi<*>,
        range: TextRange
    ): HighlightInfo.Builder {
        return if (diagnostic.diagnosticClass !in ignoreIncompleteModeDiagnostics
            && isIncompleteModel(diagnostic.psi)
            && diagnostic.severity == KaSeverity.ERROR
        ) {
            val message = K2HighlightingBundle.message("incomplete.project.state.pending.reference")

            HighlightInfo.newHighlightInfo(HighlightInfoType.PENDING_REFERENCE)
                .descriptionAndTooltip(message)
                .range(range)
        } else {
            val message = diagnostic.getMessageToRender()
            val htmlMessage = XmlStringUtil.wrapInHtml(XmlStringUtil.escapeString(message).replace("\n", "<br>"))
            HighlightInfo.newHighlightInfo(getHighlightInfoType(diagnostic))
                .escapedToolTip(htmlMessage)
                .description(message)
                .range(range)
        }
    }

    @NlsSafe
    private fun KaDiagnostic.getMessageToRender(): String {
        if (ApplicationManager.getApplication().isUnitTestMode) {
            return "[$factoryName]"
        }
        return if (isInternalOrUnitTestMode())
            getDefaultMessageWithFactoryName()
        else defaultMessage
    }

    private fun isInternalOrUnitTestMode(): Boolean {
        val application = ApplicationManager.getApplication()
        return (application.isInternal || application.isUnitTestMode) &&
                Registry.`is`("kotlin.highlighting.internal.show.diagnostic.names", true)
    }

    private fun getHighlightInfoType(psi: KaDiagnosticWithPsi<*>): HighlightInfoType = when {
        isUnresolvedDiagnostic(psi) -> HighlightInfoType.WRONG_REF
        isDeprecatedDiagnostic(psi) -> HighlightInfoType.DEPRECATED
        isUnusedElementDiagnostic(psi) -> HighlightInfoType.UNUSED_SYMBOL
        else -> when (psi.severity) {
            KaSeverity.INFO -> HighlightInfoType.INFORMATION
            KaSeverity.ERROR -> HighlightInfoType.ERROR
            KaSeverity.WARNING -> HighlightInfoType.WARNING
        }
    }

    private fun isUnresolvedDiagnostic(psi: KaDiagnosticWithPsi<*>): Boolean = when (psi) {
        is KaFirDiagnostic.UnresolvedReference -> true
        is KaFirDiagnostic.UnresolvedLabel -> true
        is KaFirDiagnostic.UnresolvedReferenceWrongReceiver -> true
        is KaFirDiagnostic.UnresolvedImport -> true
        is KaFirDiagnostic.MissingStdlibClass -> true
        else -> false
    }

    private fun isDeprecatedDiagnostic(psi: KaDiagnosticWithPsi<*>): Boolean = when (psi) {
        is KaFirDiagnostic.Deprecation -> true
        else -> false
    }

    private fun isUnusedElementDiagnostic(psi: KaDiagnosticWithPsi<*>): Boolean = when (psi) {
        is KaFirDiagnostic.UselessCast -> true
        is KaFirDiagnostic.UselessElvis -> true
        is KaFirDiagnostic.UselessIsCheck -> true
        is KaFirDiagnostic.RedundantOpenInInterface -> true
        else -> false
    }

    override fun visit(element: PsiElement) {
        visitDiagnostics?.visit(element)
    }


    override fun clone(): HighlightVisitor {
        return KotlinDiagnosticHighlightVisitor()
    }

    private fun shouldHighlightDiagnostics(file: PsiFile): Boolean {
        if (file !is KtFile || file.isCompiled) return false

        val viewProvider = file.viewProvider
        val isInjection = InjectedLanguageManager.getInstance(file.project).isInjectedViewProvider(viewProvider)
        if (isInjection && (!viewProvider.isInjectedFileShouldBeAnalyzed || file.injectionRequiresOnlyEssentialHighlighting)) {
            // do not highlight errors in injected code
            return false
        }

        val highlightingManager = HighlightingLevelManager.getInstance(file.project)
        return highlightingManager.shouldHighlight(file) && !highlightingManager.runEssentialHighlightingOnly(file)
    }
}
