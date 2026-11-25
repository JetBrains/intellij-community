// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.move.processor

import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.util.NlsSafe
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.refactoring.util.MoveRenameUsageInfo
import com.intellij.util.containers.MultiMap
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.rendering.KaPiece
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.pushEmpty
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPackageSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.types.defaultType
import org.jetbrains.kotlin.descriptors.Visibilities
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModuleContainingElement
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.base.util.module
import org.jetbrains.kotlin.idea.codeinsight.utils.toCompilerVisibility
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveTargetDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.checkCallableReferenceConflictForCompanionTargets
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.checkExistingTargetFilePackageConflict
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.checkFunctionOverriddenInSubclassConflict
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.checkImplicitPackagePrefixConflict
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.checkInternalMemberUsages
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.checkModuleDependencyConflictsForInternalUsages
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.checkModuleDependencyConflictsForNonMovedUsages
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.checkMoveActualDeclarationIntoCommonModule
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.checkMoveExpectedDeclarationIntoPlatformCode
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.checkNameClashConflicts
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.checkRequiresClassInstanceConflict
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.checkSealedClassesConflict
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.checkSuperReferenceConflict
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.checkUsedTypeParameterFromParentClassConflict
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.checkVisibilityConflictForNonMovedUsages
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict.checkVisibilityConflictsForInternalUsages
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.usages.K2MoveRenameUsageInfo
import org.jetbrains.kotlin.idea.refactoring.pullUp.willBeMoved
import org.jetbrains.kotlin.idea.util.withQualifiedNames
import org.jetbrains.kotlin.idea.util.withShortNames
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.psiUtil.visibilityModifierTypeOrDefault

/**
 * Find all conflicts when moving elements for a multi-file move.
 */
internal fun findAllMoveConflicts(
    filesToMove: Iterable<KtFile>,
    targetPkg: FqName,
    usages: List<MoveRenameUsageInfo>
): MultiMap<PsiElement, String> {
    val filesByDir = filesToMove.groupBy { it.containingDirectory }
    return MultiMap<PsiElement, String>().apply {
        filesByDir.forEach { (dir, files) ->
            if (dir == null) return@forEach
            putAllValues(findAllMoveConflicts(files.toSet(), dir, targetPkg, usages))
        }
    }
}

/**
 * Find all conflicts when moving elements for a multi-file move.
 */
internal fun findAllMoveConflicts(
    filesToMove: Iterable<KtFile>,
    targetDir: PsiDirectory,
    targetPkg: FqName,
    usages: List<MoveRenameUsageInfo>
): MultiMap<PsiElement, String> {
    val allDeclarationsToMove = filesToMove.flatMap { it.declarations }.filterIsInstance<KtNamedDeclaration>().toSet()
    return MultiMap<PsiElement, String>().apply {
        filesToMove.forEach { file ->
            val declarations = file.declarations.filterIsInstance<KtNamedDeclaration>()
            if (declarations.isEmpty()) return@forEach
            val externalUsages = usages.filter { usage -> usage.referencedElement in declarations }
            putAllValues(findAllMoveConflicts(declarations.toSet(), allDeclarationsToMove, targetDir, targetPkg, externalUsages))
        }
    }
}

/**
 * Find all conflicts when moving elements.
 * @param topLevelDeclarationsToMove the set of declarations to move, they must all be moved from the same containing file.
 * @param allDeclarationsToMove all declarations that will be moved.
 */
internal fun findAllMoveConflicts(
    topLevelDeclarationsToMove: Collection<KtNamedDeclaration>,
    allDeclarationsToMove: Collection<KtNamedDeclaration>,
    targetDir: PsiDirectory,
    targetPkg: FqName,
    usages: List<MoveRenameUsageInfo>,
    target: K2MoveTargetDescriptor.Declaration<*>? = null
): MultiMap<PsiElement, String> = MultiMap<PsiElement, String>().apply {
    if (target is K2MoveTargetDescriptor.File) putAllValues(checkExistingTargetFilePackageConflict(target))
    val targetIdeaModule = targetDir.module ?: return@apply
    val targetKaModule = targetIdeaModule.toKaSourceModuleContainingElement(targetDir) ?: return@apply
    putAllValues(checkMoveExpectedDeclarationIntoPlatformCode(topLevelDeclarationsToMove, targetKaModule))
    putAllValues(checkMoveActualDeclarationIntoCommonModule(topLevelDeclarationsToMove, targetKaModule))
    putAllValues(checkVisibilityConflictsForInternalUsages(topLevelDeclarationsToMove, allDeclarationsToMove, targetPkg, targetDir, target))
    putAllValues(checkVisibilityConflictForNonMovedUsages(allDeclarationsToMove, usages, targetDir, target))
    putAllValues(checkInternalMemberUsages(allDeclarationsToMove, targetDir))
    putAllValues(checkModuleDependencyConflictsForInternalUsages(topLevelDeclarationsToMove, allDeclarationsToMove, targetDir))
    putAllValues(checkModuleDependencyConflictsForNonMovedUsages(allDeclarationsToMove, usages, targetDir))
    putAllValues(checkSealedClassesConflict(allDeclarationsToMove, targetPkg, targetKaModule, targetIdeaModule))
    putAllValues(checkNameClashConflicts(allDeclarationsToMove, targetPkg, targetKaModule, target?.getTarget() as? KtClassOrObject))
    putAllValues(checkUsedTypeParameterFromParentClassConflict(allDeclarationsToMove, target))
    putAllValues(checkSuperReferenceConflict(allDeclarationsToMove, target))
    putAllValues(checkCallableReferenceConflictForCompanionTargets(topLevelDeclarationsToMove, usages, target))
    putAllValues(checkFunctionOverriddenInSubclassConflict(allDeclarationsToMove))
    putAllValues(checkRequiresClassInstanceConflict(usages, allDeclarationsToMove, target))
    putAllValues(checkImplicitPackagePrefixConflict(targetDir, targetPkg))
}

/** Renders a declaration named in a conflict message: its header alone, without the constant a `const` property is initialized with. */
private val CONFLICT_DECLARATION_RENDERER: KaRenderer = KaRenderer.withShortNames.copy {
    pushEmpty(KaPiece.PropertyInitializer)
}

@NlsSafe
@ApiStatus.Internal
context(_: KaSession)
fun KaSymbol.renderForConflict(declarationRenderer: KaRenderer = CONFLICT_DECLARATION_RENDERER): String {
    return when (this) {
        is KaClassSymbol -> {
            val keywords = when (classKind) {
                KaClassKind.CLASS -> listOf(KtTokens.CLASS_KEYWORD)
                KaClassKind.ENUM_CLASS -> listOf(KtTokens.ENUM_KEYWORD, KtTokens.CLASS_KEYWORD)
                KaClassKind.ANNOTATION_CLASS -> listOf(KtTokens.ANNOTATION_KEYWORD, KtTokens.CLASS_KEYWORD)
                KaClassKind.OBJECT -> listOf(KtTokens.OBJECT_KEYWORD)
                KaClassKind.COMPANION_OBJECT -> listOf(KtTokens.COMPANION_KEYWORD, KtTokens.OBJECT_KEYWORD)
                KaClassKind.INTERFACE -> listOf(KtTokens.INTERFACE_KEYWORD)
                KaClassKind.ANONYMOUS_OBJECT -> emptyList()
            }
            @NlsSafe val text = keywords.joinToString(" ", postfix = " ") + KaRenderer.withQualifiedNames.renderToString(defaultType)
            text
        }
        is KaFunctionSymbol -> {
            KotlinBundle.message("text.function.in.ticks.0", declarationRenderer.renderToString(this))
        }
        is KaPropertySymbol -> {
            KotlinBundle.message("text.property.in.ticks.0", declarationRenderer.renderToString(this))
        }
        is KaPackageSymbol -> {
            @NlsSafe val text = fqName.asString()
            text
        }
        else -> {
            ""
        }
    }
}

internal fun MoveRenameUsageInfo.willNotBeMoved(declarationsToMove: Iterable<KtNamedDeclaration>): Boolean {
    return this !is K2MoveRenameUsageInfo || !element.willBeMoved(declarationsToMove)
}

internal val KtNamedDeclaration.isInternal get() = visibilityModifierTypeOrDefault().toCompilerVisibility() == Visibilities.Internal

internal fun tryFindConflict(findConflict: () -> Pair<PsiElement, String>?): Pair<PsiElement, String>? {
    return try {
        findConflict()
    } catch (e: Exception) {
        rethrowControlFlowException(e)
        fileLogger().error(e)
        null
    }
}
