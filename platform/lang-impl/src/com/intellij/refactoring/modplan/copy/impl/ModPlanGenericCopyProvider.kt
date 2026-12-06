// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.copy.impl

import com.intellij.modcommand.FutureVirtualFile
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.encoding.EncodingProjectManager
import com.intellij.psi.PsiBinaryFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLargeFile
import com.intellij.psi.impl.file.UpdateAddedFileProcessor
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanChain
import com.intellij.refactoring.modplan.ModPlanChainBuilder
import com.intellij.refactoring.modplan.ModPlanConflicts
import com.intellij.refactoring.modplan.ModPlanEdit
import com.intellij.refactoring.modplan.ModPlanFinalStep
import com.intellij.refactoring.modplan.copy.ModPlanCopyProvider
import com.intellij.refactoring.modplan.copy.ModPlanCopyProvider.Copy
import com.intellij.util.ArrayUtil

/**
 * The provider of the files that no language provider owns. It is not registered: the engine falls back to it. It copies the text as it is,
 * or the bytes of a file that [isBinaryCopy] takes, so it needs no index.
 */
internal object ModPlanGenericCopyProvider : ModPlanCopyProvider, DumbAware {
  override fun isOwner(file: PsiFile): Boolean = true

  /** The legacy copy updates a file that has an [UpdateAddedFileProcessor] with the processor of its language, such as SQL or Flex. */
  override fun isLegacyOnly(file: PsiFile): Boolean = UpdateAddedFileProcessor.forElement(file) != null

  /**
   * Whether the copy of [file] writes its bytes, as the legacy copy does, not its text: a binary file, a large file, whose PSI holds only
   * the beginning of its text, and a file whose text would get the BOM and the encoding of a new file.
   */
  fun isBinaryCopy(file: PsiFile): Boolean {
    if (file is PsiBinaryFile || file is PsiLargeFile || file.fileType.isBinary) return true
    val virtualFile = file.virtualFile ?: return false
    // Loads the file if it is not loaded yet, which also detects its BOM and its encoding
    LoadTextUtil.detectLineSeparator(virtualFile, true)
    val encodingManager = EncodingProjectManager.getInstance(file.project)
    val defaultCharset = encodingManager.defaultCharset
    // The detection of the load may replace the encoding that the user chose for the file, so the chosen one is read from the settings.
    val chosenCharset = encodingManager.getEncoding(virtualFile, true)
    return virtualFile.bom != null || virtualFile.charset != defaultCharset || chosenCharset != null && chosenCharset != defaultCharset
  }

  override fun analyze(
    chainBuilder: ModPlanChainBuilder,
    copy: Copy,
    newQualifiedNames: Map<String, String>,
  ): ModPlanChain<ModPlanFinalStep<ModPlanAnalysisResult>> {
    return chainBuilder.finish {
      val original = copy.original.element
      val edits = when {
        original == null -> null
        isBinaryCopy(original) -> findBytes(original)?.let { writeBytes(copy, it) }
        else -> copy.writeText(original.text)?.let(::listOf)
      } ?: return@finish ModPlanAnalysisResult.Refused(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE)
      ModPlanAnalysisResult.Found(edits, ModPlanConflicts.EMPTY)
    }
  }

  /**
   * The bytes that the legacy copy writes: it saves the document of the file first. A document with unsaved changes is written as the save
   * writes it, with the line separator, the encoding and the BOM of the file. Null if the file has no virtual file.
   */
  private fun findBytes(file: PsiFile): ByteArray? {
    val virtualFile = file.virtualFile ?: return null
    val documentManager = FileDocumentManager.getInstance()
    val document = documentManager.getCachedDocument(virtualFile)
    if (document == null || !documentManager.isDocumentUnsaved(document)) return virtualFile.contentsToByteArray()
    val text = StringUtil.convertLineSeparators(document.text, documentManager.getLineSeparator(virtualFile, file.project))
    val bytes = LoadTextUtil.charsetForWriting(file.project, virtualFile, text, virtualFile.charset).second
    val bom = virtualFile.bom
    return if (bom == null || ArrayUtil.startsWith(bytes, bom)) bytes else bom + bytes
  }

  /**
   * A file of the bytes; an overwritten file is deleted first, as the legacy copy deletes it, since no edit replaces the bytes of a file.
   *
   * For example, `image.png` is copied into `target`:
   * ```
   * target/image.png does not exist  -> [CreateBinary]
   * target/image.png exists          -> [Delete target/image.png, CreateBinary]
   * ```
   */
  private fun writeBytes(copy: Copy, bytes: ByteArray): List<ModPlanEdit> {
    val target = copy.target
    val create = ModPlanEdit.CreateBinary(target.parent, target.name, bytes)
    return if (target is FutureVirtualFile) listOf(create) else listOf(ModPlanEdit.Delete(target), create)
  }
}
