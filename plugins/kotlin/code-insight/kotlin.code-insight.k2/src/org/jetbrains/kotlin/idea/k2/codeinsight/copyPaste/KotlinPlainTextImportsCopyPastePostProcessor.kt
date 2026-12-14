// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.copyPaste

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.codeInsight.editorActions.CopyPastePostProcessor
import com.intellij.codeInsight.editorActions.TextBlockTransferableData
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.idea.base.codeInsight.copyPaste.ReviewAddedImports.reviewAddedImports
import org.jetbrains.kotlin.idea.base.psi.imports.addImport
import org.jetbrains.kotlin.psi.KtCodeFragment
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.resolve.ImportPath
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.IOException

internal object KotlinPlainTextImportsTransferableData : TextBlockTransferableData {
    override fun getFlavor(): DataFlavor = dataFlavor

    val dataFlavor: DataFlavor by lazy {
        val dataClass = KotlinPlainTextImportsTransferableData::class.java

        DataFlavor(
            DataFlavor.javaJVMLocalObjectMimeType + ";class=" + dataClass.name,
            dataClass.simpleName,
            dataClass.classLoader,
        )
    }
}

/**
 * Moves a leading import block from pasted plain text to the file import list.
 */
internal class KotlinPlainTextImportsCopyPastePostProcessor : CopyPastePostProcessor<KotlinPlainTextImportsTransferableData>() {
    override fun collectTransferableData(
        file: PsiFile,
        editor: Editor,
        startOffsets: IntArray,
        endOffsets: IntArray
    ): List<KotlinPlainTextImportsTransferableData> = emptyList()

    override fun extractTransferableData(content: Transferable): List<KotlinPlainTextImportsTransferableData> {
        if (CodeInsightSettings.getInstance().ADD_IMPORTS_ON_PASTE == CodeInsightSettings.NO) return emptyList()
        if (content.hasIdeSourceData()) return emptyList()
        if (!content.isDataFlavorSupported(DataFlavor.stringFlavor)) return emptyList()

        val pastedText = try {
            content.getTransferData(DataFlavor.stringFlavor) as? String
        } catch (_: UnsupportedFlavorException) {
            null
        } catch (_: IOException) {
            null
        }

        return if (pastedText == null || !pastedText.mayStartWithImportBlock()) {
            emptyList()
        } else {
            listOf(KotlinPlainTextImportsTransferableData)
        }
    }

    override fun processTransferableData(
        project: Project,
        editor: Editor,
        bounds: RangeMarker,
        caretOffset: Int,
        indented: Ref<in Boolean>,
        values: List<KotlinPlainTextImportsTransferableData>
    ) {
        if (values.singleOrNull() == null) return

        val document = editor.document
        val targetFile = PsiDocumentManager.getInstance(project).getPsiFile(document) as? KtFile ?: return
        if (targetFile is KtCodeFragment) return

        PsiDocumentManager.getInstance(project).commitDocument(document)
        if (targetFile.isInsideCommentOrString(bounds.startOffset)) return

        val pastedText = document.getText(bounds.textRange)
        val importBlock = parseLeadingImportBlock(project, pastedText) ?: return

        runWriteAction {
            val importedBefore = targetFile.importDirectives.mapNotNull { it.importPath }.toSet()
            document.replaceString(bounds.startOffset, bounds.endOffset, importBlock.textWithoutImports)
            PsiDocumentManager.getInstance(project).commitDocument(document)

            val addedDirectives = importBlock.imports.map { (importPath, trailingComments) ->
                targetFile.addImport(importPath.fqName, importPath.isAllUnder, importPath.alias) to trailingComments
            }
            for ((directive, trailingComments) in addedDirectives) {
                if (trailingComments.isNotEmpty() && directive.trailingComments().isEmpty()) {
                    val importList = directive.parent
                    for (comment in trailingComments.asReversed()) {
                        importList.addAfter(comment, directive)
                        importList.addAfter(KtPsiFactory(project).createWhiteSpace(" "), directive)
                    }
                }
            }

            val addedImports = importBlock.imports
                .map { it.path }
                .filterNot { it in importedBefore }
                .map { it.fqName.asString() }
                .toSortedSet()

            reviewAddedImports(project, editor, targetFile, addedImports)
        }
    }

    /**
     * Whether the text at [offset] continues a comment or a string that starts before [offset].
     */
    private fun KtFile.isInsideCommentOrString(offset: Int): Boolean {
        val leaf = findElementAt(offset) ?: return false
        val container = PsiTreeUtil.getNonStrictParentOfType(
            leaf,
            PsiComment::class.java,
            KtStringTemplateExpression::class.java,
        ) ?: return false
        return container.textRange.startOffset < offset
    }

    private fun String.mayStartWithImportBlock(): Boolean = scanLeadingImportBlock(this) != null

    private fun Transferable.hasIdeSourceData(): Boolean =
        transferDataFlavors.any { flavor ->
            val flavorClassName = flavor.representationClass?.name ?: return@any false
            flavorClassName == "org.jetbrains.kotlin.j2k.copyPaste.ConvertJavaCopyPasteProcessor" ||
                    flavorClassName == "org.jetbrains.kotlin.j2k.copyPaste.CopiedKotlinCode" ||
                    flavor == KotlinReferenceTransferableData.dataFlavor
        }

    private fun parseLeadingImportBlock(
        project: Project,
        pastedText: String
    ): ImportBlock? {
        val (importLines, textWithoutImports) = scanLeadingImportBlock(pastedText) ?: return null

        val imports = KtPsiFactory(project)
            .createFile(importLines.joinToString(separator = "\n", postfix = "\nfun __pasteImportBlockSentinel() {}"))
            .importDirectives
            .mapNotNull { directive -> directive.importPath?.let { PastedImport(it, directive.trailingComments()) } }

        if (imports.size != importLines.size) return null

        return ImportBlock(imports, textWithoutImports)
    }

    /**
     * Finds the import lines at the start of [pastedText].
     * Blank lines and comments can go before, between and after the imports.
     * The comments stay in the remaining text, in the same order.
     */
    private fun scanLeadingImportBlock(pastedText: String): ScannedImportBlock? {
        val importLines = mutableListOf<String>()
        val keptLines = mutableListOf<String>()
        var blockEndOffset = 0
        var keptLineCountAtBlockEnd = 0
        var importLineCountAtBlockEnd = 0
        var offset = 0
        var blockCommentDepth = 0
        var isCommentAfterImport = false

        while (offset < pastedText.length) {
            val nextLineStart = pastedText.indexOf('\n', offset).let {
                if (it == -1) pastedText.length else it + 1
            }
            val line = pastedText.substring(offset, nextLineStart)
            val trimmedLine = line.trim()

            when {
                blockCommentDepth > 0 && isCommentAfterImport -> {
                    blockCommentDepth = blockCommentDepthAfter(trimmedLine, blockCommentDepth)
                    if (blockCommentDepth < 0) break
                    importLines[importLines.lastIndex] += "\n" + trimmedLine
                }
                blockCommentDepth > 0 || trimmedLine.startsWith("/*") -> {
                    blockCommentDepth = blockCommentDepthAfter(trimmedLine, blockCommentDepth)
                    if (blockCommentDepth < 0) break
                    keptLines += line
                }
                trimmedLine.isEmpty() -> keptLines += line
                trimmedLine.startsWith("import ") -> {
                    blockCommentDepth = blockCommentDepthAfter(trimmedLine.importLineComments(), 0)
                    if (blockCommentDepth < 0) break
                    isCommentAfterImport = blockCommentDepth > 0
                    importLines += trimmedLine
                }
                trimmedLine.startsWith("//") -> keptLines += line
                else -> break
            }

            if (blockCommentDepth == 0) {
                isCommentAfterImport = false
                blockEndOffset = nextLineStart
                keptLineCountAtBlockEnd = keptLines.size
                importLineCountAtBlockEnd = importLines.size
            }
            offset = nextLineStart
        }

        if (importLineCountAtBlockEnd == 0) return null

        val blockKeptLines = keptLines.subList(0, keptLineCountAtBlockEnd)
        val keptText = blockKeptLines
            .filterIndexed { index, line -> line.isNotBlank() || index > 0 && blockKeptLines[index - 1].isNotBlank() }
            .joinToString(separator = "")

        return ScannedImportBlock(importLines.subList(0, importLineCountAtBlockEnd), keptText + pastedText.substring(blockEndOffset))
    }

    /**
     * Returns the comments of this import line, from the first line comment or block comment to the line end.
     */
    private fun String.importLineComments(): String {
        val commentStart = listOf(indexOf("//"), indexOf("/*")).filter { it >= 0 }.minOrNull() ?: return ""
        return substring(commentStart)
    }

    /**
     * Returns the depth of nested block comments at the end of [line], which starts at [depth].
     * Outside a block comment, [line] can have only blanks, block comments and a line comment at the end.
     * Returns -1 when other code is outside the block comments.
     */
    private fun blockCommentDepthAfter(line: String, depth: Int): Int {
        var currentDepth = depth
        var index = 0
        while (true) {
            if (currentDepth == 0) {
                val rest = line.substring(index).trimStart()
                if (rest.isEmpty() || rest.startsWith("//")) return 0
                if (!rest.startsWith("/*")) return -1
                index = line.length - rest.length
            }
            if (index >= line.length - 1) return currentDepth
            when {
                line.startsWith("/*", index) -> {
                    currentDepth++
                    index += 2
                }
                line.startsWith("*/", index) -> {
                    currentDepth--
                    index += 2
                }
                else -> index++
            }
        }
    }

    private data class ScannedImportBlock(
        val importLines: List<String>,
        val textWithoutImports: String,
    )

    /**
     * Returns the comments that follow this import on the same line.
     * The parser can put such a comment inside the directive or after it.
     */
    private fun KtImportDirective.trailingComments(): List<PsiComment> {
        val comments = mutableListOf<PsiComment>()
        var leaf = PsiTreeUtil.firstChild(this).takeIf { it !== this } ?: return comments
        while (true) {
            if (leaf is PsiComment) comments += leaf
            else if (leaf is PsiWhiteSpace && leaf.textContains('\n')) return comments
            leaf = PsiTreeUtil.nextLeaf(leaf) ?: return comments
        }
    }

    private data class PastedImport(
        val path: ImportPath,
        val trailingComments: List<PsiComment>,
    )

    private data class ImportBlock(
        val imports: List<PastedImport>,
        val textWithoutImports: String,
    )
}
