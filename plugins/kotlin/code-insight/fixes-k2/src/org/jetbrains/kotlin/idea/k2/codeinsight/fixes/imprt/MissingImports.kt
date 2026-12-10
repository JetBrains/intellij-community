// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.fixes.imprt

import com.intellij.lang.LanguageImportStatements
import com.intellij.modcommand.ModCommand
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.source.PostprocessReformattingAspect
import com.intellij.psi.util.parentOfType
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.analysis.api.diagnostics.KaDiagnosticCheckerKind
import org.jetbrains.kotlin.analysis.api.diagnostics.KaDiagnosticWithPsi
import org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity
import org.jetbrains.kotlin.analysis.api.diagnostics.diagnostics
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.base.psi.imports.addImport
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixService
import org.jetbrains.kotlin.idea.quickfix.AutoImportVariant
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtClassLikeDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtPackageDirective
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.analysisContext
import org.jetbrains.kotlin.util.OperatorNameConventions

/**
 * What [addMissingImports] found and did.
 *
 * [foundNames] describes the file as it came in, so every offset points into that file.
 * [remainingNames] holds the short names that still do not resolve after the change.
 */
@ApiStatus.Internal
class MissingImportsResult(val foundNames: List<MissingName>, val command: ModCommand, val remainingNames: Set<String>)

/** An error that an import can fix, with the imports that fix it. [variants] is empty when no import does. */
@ApiStatus.Internal
class MissingName(val name: String, val offset: Int, val variants: List<AutoImportVariant>)

/**
 * Finds the names of [file] that do not resolve, and builds one change that imports every name it can, as the editor
 * quick fixes do, but with no editor and no caret: a name with one candidate, or the first candidate with [takeBestCandidate].
 */
@ApiStatus.Internal
@RequiresReadLock
fun addMissingImports(file: KtFile, takeBestCandidate: Boolean, optimize: Boolean): MissingImportsResult {
    val foundNames = LinkedHashMap<String, MissingName>()
    val remainingNames = HashSet<String>()
    val command = ModCommand.psiUpdate(file) { copy ->
        importAll(copy, takeBestCandidate, foundNames)
        if (optimize) optimizeImports(copy)
        collectMissingNames(createSnapshot(copy)).mapTo(remainingNames) { it.name }
    }
    return MissingImportsResult(foundNames.values.toList(), command, remainingNames)
}

/**
 * Tells whether [file] has a name that an import could fix, with no search for the candidates:
 * an unresolved reference or a missing operator function.
 */
@ApiStatus.Internal
@RequiresReadLock
fun hasMissingNames(file: KtFile): Boolean = analyze(file) {
    file.diagnostics().withCheckers(KaDiagnosticCheckerKind.COMMON).any { diagnostic ->
        diagnostic.severity == KaSeverity.ERROR && canTakeImport(diagnostic.psi) &&
        (diagnostic is KaFirDiagnostic.UnresolvedReference || diagnostic is KaFirDiagnostic.UnresolvedReferenceWrongReceiver ||
         findMissingOperatorName(diagnostic) != null)
    }
}

private fun importAll(file: KtFile, takeBestCandidate: Boolean, foundNames: MutableMap<String, MissingName>) {
    // A pass that adds no import ends the loop, so a name that no import can fix stops it too.
    do {
        val importsBefore = collectImports(file)
        // The offsets are taken before the pass changes anything, so the first pass keeps the offsets of the file.
        val missingNames = collectMissingNames(createSnapshot(file))
        for (missing in missingNames) {
            // An error of an earlier pass can have no candidate yet, because the type of its receiver was not imported.
            foundNames.merge(missing.name, missing) { old, new ->
                if (old.variants.isEmpty()) {
                    MissingName(old.name, old.offset, new.variants)
                } else if (old.variants.size > 1 && new.variants.size == 1) {
                    MissingName(new.name, new.offset, new.variants)
                } else {
                    old
                }
            }
        }
        // A function waits for the classes: an operator imported before the class of another receiver turns the error
        // there from NO_GET_METHOD into NONE_APPLICABLE, and no import fix handles NONE_APPLICABLE on an array access.
        val (classNames, otherNames) = missingNames.partition {
            val declaration = it.variants.firstOrNull()?.declarationToImport
            declaration is KtClassLikeDeclaration || declaration is PsiClass
        }
        if (!importDecidedNames(file, classNames, takeBestCandidate)) {
            importDecidedNames(file, otherNames, takeBestCandidate)
        }
    } while (collectImports(file) != importsBefore)
}

/** Imports every name that has one candidate, or the first one with [takeBestCandidate]. Returns true when it added any. */
private fun importDecidedNames(file: KtFile, missingNames: List<MissingName>, takeBestCandidate: Boolean): Boolean {
    val undecidedNames = HashSet<String>()
    var imported = false
    for (missing in missingNames) {
        if (missing.name in undecidedNames) {
            if (missing.variants.size == 1) {
                undecidedNames.remove(missing.name)
            } else {
                continue
            }
        }
        if (missing.variants.isEmpty() || missing.variants.size > 1 && !takeBestCandidate) {
            undecidedNames.add(missing.name)
            continue
        }
        file.addImport(missing.variants.first().fqName)
        imported = true
    }
    return imported
}

private fun optimizeImports(file: PsiFile) {
    for (optimizer in LanguageImportStatements.INSTANCE.forFile(file)) {
        optimizer.processFile(file).run()
    }
}

private fun collectImports(file: KtFile): List<String> = file.importDirectives.mapNotNull { it.importPath?.pathStr }

/**
 * Returns a new copy of [file] to analyze one pass in.
 *
 * An import fix caches its own copy of the analyzed file for the whole read action. The imports of all passes are added
 * in one read action, so a fix on [file] itself would compare against the file of the first pass.
 */
private fun createSnapshot(file: KtFile): KtFile {
    // An added import gets its line break from the postponed formatting; without it the text glues two imports into one.
    PostprocessReformattingAspect.getInstance(file.project).doPostponedFormatting(file.viewProvider)
    return KtPsiFactory(file.project).createFile(file.name, file.text).apply {
        analysisContext = file.analysisContext ?: file.originalFile.takeIf { it !== file }
    }
}

private fun collectMissingNames(file: KtFile): List<MissingName> = analyze(file) {
    val quickFixService = KotlinQuickFixService.getInstance()
    val diagnostics = file.diagnostics()
        .withCheckers(KaDiagnosticCheckerKind.COMMON, KaDiagnosticCheckerKind.EXTENDED)
        .filter { it.severity == KaSeverity.ERROR && canTakeImport(it.psi) }

    val missingNames = ArrayList<MissingName>()
    for (diagnostic in diagnostics) {
        val variants = with(quickFixService) { getLazyQuickFixesFor(diagnostic) }
            .filterIsInstance<ImportLikeQuickFix>()
            .filter { it.isAvailable(file.project, file) }
            .map { it.importVariants }
            .firstOrNull { it.isNotEmpty() }
            ?: emptyList()
        val operatorName = findMissingOperatorName(diagnostic)
        val isUnresolvedName = diagnostic is KaFirDiagnostic.UnresolvedReference || diagnostic is KaFirDiagnostic.UnresolvedReferenceWrongReceiver
        if (variants.isEmpty() && !isUnresolvedName && operatorName == null) continue

        val nameExpression = diagnostic.psi as? KtSimpleNameExpression ?: (diagnostic.psi as? KtBinaryExpression)?.operationReference
        val name = operatorName ?: nameExpression?.getReferencedName()
                   ?: variants.firstOrNull()?.fqName?.shortName()?.asString() ?: diagnostic.psi.text
        missingNames.add(MissingName(name, diagnostic.psi.textRange.startOffset, variants))
    }
    missingNames
}

/** The operator function that the error says is missing, or null when the error is not about an operator. */
private fun findMissingOperatorName(diagnostic: KaDiagnosticWithPsi<*>): String? = when (diagnostic) {
    is KaFirDiagnostic.NoGetMethod -> OperatorNameConventions.GET.asString()
    is KaFirDiagnostic.NoSetMethod -> OperatorNameConventions.SET.asString()
    is KaFirDiagnostic.ComponentFunctionMissing -> diagnostic.missingFunctionName.asString()
    is KaFirDiagnostic.IteratorMissing -> OperatorNameConventions.ITERATOR.asString()
    is KaFirDiagnostic.HasNextMissing -> OperatorNameConventions.HAS_NEXT.asString()
    is KaFirDiagnostic.NextMissing -> OperatorNameConventions.NEXT.asString()
    is KaFirDiagnostic.DelegateSpecialFunctionMissing -> diagnostic.expectedFunctionSignature.substringBefore('(')
    else -> null
}

private fun canTakeImport(element: PsiElement): Boolean {
    return element.parentOfType<KtImportDirective>(withSelf = true) == null &&
            element.parentOfType<KtPackageDirective>(withSelf = true) == null
}
