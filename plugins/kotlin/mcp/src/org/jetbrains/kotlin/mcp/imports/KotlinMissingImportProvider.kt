// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.mcp.imports

import com.intellij.mcpserver.imports.McpImportCandidate
import com.intellij.mcpserver.imports.McpImportChange
import com.intellij.mcpserver.imports.McpMissingImport
import com.intellij.mcpserver.imports.McpMissingImportProvider
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiUtilCore
import org.jetbrains.kotlin.idea.quickfix.AutoImportVariant
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.idea.k2.codeinsight.fixes.imprt.addMissingImports as addMissingKotlinImports

/**
 * Adds a missing Kotlin import.
 */
internal class KotlinMissingImportProvider : McpMissingImportProvider {

    override fun addMissingImports(file: PsiFile, takeBestCandidate: Boolean, optimize: Boolean): McpImportChange? {
        if (file !is KtFile) return null
        val result = addMissingKotlinImports(file, takeBestCandidate, optimize)
        val missingImports = result.foundNames.map { McpMissingImport(it.name, it.offset, it.variants.map(::createCandidate)) }
        return McpImportChange(missingImports, result.command, result.remainingNames)
    }
}

private fun createCandidate(variant: AutoImportVariant): McpImportCandidate =
    McpImportCandidate(variant.fqName.asString(), variant.declarationToImport?.let { findSource(it) }, variant.deprecated)

/** Returns the module or the library that holds [element], or null when neither is known. */
private fun findSource(element: PsiElement): String? {
    ModuleUtilCore.findModuleForPsiElement(element)?.let { return it.name }

    val virtualFile = PsiUtilCore.getVirtualFile(element) ?: return null
    return ProjectFileIndex.getInstance(element.project).getOrderEntriesForFile(virtualFile).firstOrNull()?.presentableName
}
