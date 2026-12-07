// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("FunctionName")

package com.intellij.java.mcp.safeDelete

import com.intellij.mcpserver.McpToolset
import com.intellij.mcpserver.annotations.McpDescription
import com.intellij.mcpserver.annotations.McpTool
import com.intellij.mcpserver.annotations.McpToolHintValue.FALSE
import com.intellij.mcpserver.annotations.McpToolHintValue.TRUE
import com.intellij.mcpserver.annotations.McpToolHints
import com.intellij.mcpserver.mcpFail
import com.intellij.mcpserver.project
import com.intellij.mcpserver.toolsets.Constants
import com.intellij.mcpserver.toolsets.general.RenameTargetRequest
import com.intellij.mcpserver.toolsets.general.RenameTargetResolution
import com.intellij.mcpserver.toolsets.general.resolveRenameTarget
import com.intellij.mcpserver.util.SymbolInfo
import com.intellij.mcpserver.util.awaitExternalChangesAndIndexing
import com.intellij.mcpserver.util.getElementSymbolInfo
import com.intellij.mcpserver.util.isProjectIndexing
import com.intellij.mcpserver.util.projectDirectory
import com.intellij.mcpserver.util.relativizeIfPossible
import com.intellij.mcpserver.util.resolveInProject
import com.intellij.modcommand.ModDeleteFile
import com.intellij.model.SymbolPointer
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.RefreshQueue
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanConflictKind
import com.intellij.refactoring.modplan.ModPlanExecutionResult
import com.intellij.refactoring.modplan.ModPlanExecutor
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.modplan.safeDelete.ModPlanSafeDeleteOptions
import com.intellij.refactoring.modplan.safeDelete.ModPlanSafeDeleteRefactoring
import com.intellij.usageView.UsageViewUtil
import com.intellij.util.concurrency.annotations.RequiresReadLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable

/**
 * The safe delete on the ModPlan engine for JVM languages. It never falls
 * back to the legacy safe delete, which can stop on a dialog.
 */
class JVMRefactoringToolSet : McpToolset {
  @McpToolHints(readOnlyHint = FALSE, destructiveHint = TRUE, idempotentHint = FALSE, openWorldHint = FALSE)
  @McpTool
  @McpDescription("""
    |Delete a symbol that nothing uses, and every edit the deletion needs, as the Safe Delete of the IDE does. Set preview=true
    |to analyze the deletion and write nothing. Always prefer this tool over deleting the code by hand.
    |
    |Point at the symbol with ONE of these, in order of preference: contextSnippet, then line and column.
    |With neither of them, the file must declare one symbol with this name. symbolName is always required.
    |targetIndex picks from a candidates list an earlier call returned, so repeat that call with every argument it had, and add targetIndex.
    |
    |Read `applied`. It is the only success signal. Nothing is written in part, except after error.kind=write_failed.
    |ok=false with conflicts lists the usages that stop the deletion: remove them first, or set force=true to delete anyway and
    |leave them broken. ok=false with error tells you in `hint` what to correct.
    |
    |The deletion also takes what the IDE deletes with the symbol, such as the getter and setter of a deleted field. A class
    |that is alone in its file deletes the file. `files` lists every file that changes or is deleted.
    |A language without this safe delete answers error.kind=language_not_supported.
  """)
  suspend fun safe_delete(
    @McpDescription(Constants.RELATIVE_PATH_IN_PROJECT_DESCRIPTION)
    pathInProject: String,
    @McpDescription("Exact, case-sensitive name of the symbol to delete.")
    symbolName: String,
    @McpDescription("Optional. Exact fragment of the file that shows the symbol. It must match the file once, and contain symbolName.")
    contextSnippet: String? = null,
    @McpDescription("Optional. 1-based line of the symbol. Copy it from search_symbol output. Needs column too.")
    line: Int? = null,
    @McpDescription("Optional. 1-based column of the symbol. Copy it from search_symbol output. Needs line too.")
    column: Int? = null,
    @McpDescription("Optional. 1-based pick from the candidates list an earlier call returned. Repeat every other argument of that call.")
    targetIndex: Int? = null,
    @McpDescription("Optional. Analyze only: report files and conflicts, and write nothing. The default is false.")
    preview: Boolean = false,
    @McpDescription("Optional. Delete even if a usage stops the deletion; the usage stays broken. The default is false.")
    force: Boolean = false,
    @McpDescription("Optional. Also report the name in comments and string literals. They are never edited. The default is false.")
    searchInComments: Boolean = false,
    @McpDescription("Optional. Also report the name in plain-text occurrences, such as non-code files. They are never edited. The default is false.")
    searchInNonCode: Boolean = false,
  ): SafeDeleteResult {
    if (pathInProject.isBlank()) mcpFail("pathInProject is empty")
    if (symbolName.isBlank()) mcpFail("symbolName is empty")
    if ((line == null) != (column == null)) mcpFail("line and column must be given together")

    val project = currentCoroutineContext().project
    val resolvedPath = project.resolveInProject(pathInProject)
    val virtualFile = VirtualFileManager.getInstance().findFileByNioPath(resolvedPath)
                      ?: VirtualFileManager.getInstance().refreshAndFindFileByNioPath(resolvedPath)
                      ?: mcpFail("File not found: $pathInProject")
    RefreshQueue.getInstance().refresh(recursive = false, files = listOf(virtualFile))
    awaitExternalChangesAndIndexing(project)
    // A safe delete on a partial index misses a usage and breaks the code.
    if (isProjectIndexing(project)) {
      return failed("index_not_ready", "The indexes were not ready, so the usage set would be incomplete. Retry when indexing finishes.")
    }

    val request = RenameTargetRequest(symbolName, contextSnippet, line, column, targetIndex)
    val [pointer, resolvedSymbol] = when (val resolution = readAction { resolveTarget(project, virtualFile, pathInProject, request) }) {
      is RenameTargetResolution.Resolved -> readAction {
        SmartPointerManager.createPointer(resolution.element) to getElementSymbolInfo(resolution.element)
      }
      is RenameTargetResolution.Ambiguous -> return SafeDeleteResult(
        ok = false,
        applied = false,
        candidates = readAction { candidatesOf(resolution.candidates) },
        error = SafeDeleteError("ambiguous_symbol",
                                "'$symbolName' matches ${resolution.candidates.size} symbols here. Nothing changed. " +
                                "Call again with every argument of this call plus targetIndex, or narrow the call with a contextSnippet " +
                                "that shows the one you mean."),
      )
      is RenameTargetResolution.Unresolved -> return failed(resolution.kind.name.lowercase(), resolution.hint)
    }
    val options = ModPlanOptionValues.EMPTY
      .with(ModPlanSafeDeleteOptions.SEARCH_IN_COMMENTS, searchInComments)
      .with(ModPlanSafeDeleteOptions.SEARCH_IN_NON_CODE, searchInNonCode)
    return safeDelete(project, pointer, options, preview, force).copy(resolvedSymbol = resolvedSymbol)
  }

  private suspend fun safeDelete(
    project: Project,
    pointer: SmartPsiElementPointer<PsiElement>,
    options: ModPlanOptionValues,
    preview: Boolean,
    force: Boolean,
  ): SafeDeleteResult {
    // The plan needs a read action off the EDT: the Kotlin Analysis API refuses to resolve there.
    val planned = withBackgroundProgress(project, RefactoringBundle.message("safe.delete.title"), cancellable = true) {
      readAction {
        val element = pointer.element ?: return@readAction null
        val request = ModPlanRequest(project, listOf(SymbolPointer.of(element)), options)
        val refactoring = ModPlanSafeDeleteRefactoring.getInstance()
        // For an element that no language supports, the plan falls back to the generic provider, which reports every usage as broken.
        if (!refactoring.isSupported(request)) return@readAction Planned.Refused(LANGUAGE_NOT_SUPPORTED)
        when (val plan = refactoring.plan(request)) {
          is ModPlan.RefusedPlan -> Planned.Refused(refusalKind(plan.reason))
          is ModPlan.AcceptedPlan -> Planned.Accepted(plan, conflictsOf(project, plan), fileChangesOf(project, plan),
                                                      plan.conflicts.nonCodeUsages().size)
        }
      }
    } ?: return failed(PLAN_STALE, PLAN_STALE_HINT)
    val accepted = when (planned) {
      is Planned.Refused -> return failed(planned.kind, refusalHint(planned.kind))
      is Planned.Accepted -> planned
    }
    val conflicts = accepted.conflicts.takeIf { it.isNotEmpty() }
    val note = accepted.nonCodeUsages.takeIf { it > 0 }?.let {
      "The name also occurs $it time(s) in comments, strings or non-code files. They are not edited."
    }
    if (accepted.plan.conflicts.needsConfirmation() && !force) {
      return SafeDeleteResult(
        ok = false, applied = false, files = accepted.files, conflicts = conflicts, note = note,
        error = SafeDeleteError("conflicts_found",
                                "A usage stops the deletion and nothing changed. Remove the usages first, or set force=true to delete anyway."),
      )
    }
    if (preview) {
      return SafeDeleteResult(ok = true, applied = false, files = accepted.files, conflicts = conflicts, note = note)
    }

    val plan = accepted.plan
    val error = when (val outcome = withContext(Dispatchers.EDT) { ModPlanExecutor.execute(plan.execution, true, plan.writeEvents) }) {
      is ModPlanExecutionResult.Applied -> {
        return SafeDeleteResult(ok = true, applied = true, files = accepted.files, conflicts = conflicts, note = note)
      }
      is ModPlanExecutionResult.Stale -> SafeDeleteError(PLAN_STALE, PLAN_STALE_HINT)
      is ModPlanExecutionResult.ReadOnly -> SafeDeleteError(
        "read_only_files",
        "These files cannot be written: ${outcome.files.joinToString(", ") { project.projectDirectory.relativizeIfPossible(it) }}. " +
        "Nothing was deleted. Make them writable.")
      is ModPlanExecutionResult.Failed -> SafeDeleteError(
        "write_failed", "The deletion stopped while it wrote. ${outcome.message} Read the files again before you retry.")
    }
    return SafeDeleteResult(ok = false, applied = false, files = accepted.files, error = error)
  }

  @RequiresReadLock
  private fun resolveTarget(
    project: Project,
    virtualFile: VirtualFile,
    pathInProject: String,
    request: RenameTargetRequest,
  ): RenameTargetResolution {
    val document = FileDocumentManager.getInstance().getDocument(virtualFile) ?: mcpFail("Cannot read file: $pathInProject")
    val psiFile = PsiDocumentManager.getInstance(project).getPsiFile(document)
                  ?: mcpFail("Cannot build a syntax tree for file: $pathInProject")
    return resolveRenameTarget(psiFile, document, request)
  }

  /** Never drop a candidate and never reorder one: resolveRenameTarget resolves targetIndex against this list. */
  @RequiresReadLock
  private fun candidatesOf(candidates: List<PsiElement>): List<SafeDeleteCandidate> {
    return candidates.mapIndexed { index, element ->
      SafeDeleteCandidate(targetIndex = index + 1, kind = UsageViewUtil.getType(element), symbol = getElementSymbolInfo(element))
    }
  }

  /** The conflicts that stop the deletion, read in the read action of the plan: their places are smart ranges. */
  @RequiresReadLock
  private fun conflictsOf(project: Project, plan: ModPlan.AcceptedPlan): List<SafeDeleteConflict> {
    return plan.conflicts.conflicts.filter { it.kind != ModPlanConflictKind.NON_CODE_USAGE }.map { conflict ->
      SafeDeleteConflict(
        description = conflict.messages.joinToString(" ") { StringUtil.removeHtmlTags(it, true) },
        filePath = conflict.location?.virtualFile?.let { project.projectDirectory.relativizeIfPossible(it) },
        fixable = conflict.kind == ModPlanConflictKind.FIXABLE,
      )
    }
  }

  /** Every file that the execution writes, with how it changes; a deleted file is not also reported as modified. */
  @RequiresReadLock
  private fun fileChangesOf(project: Project, plan: ModPlan.AcceptedPlan): List<SafeDeleteFileChange> {
    val changes = LinkedHashMap<String, String>()
    for (write in plan.execution.command.unpack()) {
      if (write is ModDeleteFile) {
        changes[project.projectDirectory.relativizeIfPossible(write.file())] = "delete"
      }
      else {
        write.modifiedFiles().forEach { changes.putIfAbsent(project.projectDirectory.relativizeIfPossible(it), "modify") }
      }
    }
    return changes.map { [path, change] -> SafeDeleteFileChange(path, change) }
  }

  /** Every reason is mapped by hand on purpose: a new reason must break this build, and not the contract of the tool in silence. */
  private fun refusalKind(reason: ModPlanAnalysisResult.RefusedReason): String = when (reason) {
    ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE -> "not_deletable"
    ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED -> LANGUAGE_NOT_SUPPORTED
    ModPlanAnalysisResult.RefusedReason.EDIT_FAILED -> "analysis_failed"
  }

  private fun refusalHint(kind: String): String = when (kind) {
    LANGUAGE_NOT_SUPPORTED -> "The language of this symbol has no headless safe delete, so nothing was deleted."
    "not_deletable" -> "This symbol cannot be safe deleted, such as a library or compiled symbol, so nothing was deleted."
    else -> "The IDE could not build the edits of the deletion, so nothing was deleted."
  }

  private fun failed(kind: String, hint: String): SafeDeleteResult =
    SafeDeleteResult(ok = false, applied = false, error = SafeDeleteError(kind, hint))

  private sealed interface Planned {
    class Refused(val kind: String) : Planned

    class Accepted(
      val plan: ModPlan.AcceptedPlan,
      val conflicts: List<SafeDeleteConflict>,
      val files: List<SafeDeleteFileChange>,
      val nonCodeUsages: Int,
    ) : Planned
  }

  private companion object {
    private const val LANGUAGE_NOT_SUPPORTED: String = "language_not_supported"

    private const val PLAN_STALE: String = "plan_stale"

    private const val PLAN_STALE_HINT: String =
      "The safe delete did not start from the current code, so nothing changed. Read the file again and retry."
  }

  @Serializable
  data class SafeDeleteResult(
    /** False when nothing was deleted. Read [applied] to learn whether a write happened. */
    val ok: Boolean,
    /** True only when the deletion was written. */
    val applied: Boolean,
    @EncodeDefault(mode = EncodeDefault.Mode.NEVER)
    val resolvedSymbol: SymbolInfo? = null,
    @EncodeDefault(mode = EncodeDefault.Mode.NEVER)
    val files: List<SafeDeleteFileChange>? = null,
    @EncodeDefault(mode = EncodeDefault.Mode.NEVER)
    val candidates: List<SafeDeleteCandidate>? = null,
    @EncodeDefault(mode = EncodeDefault.Mode.NEVER)
    val conflicts: List<SafeDeleteConflict>? = null,
    @EncodeDefault(mode = EncodeDefault.Mode.NEVER)
    val error: SafeDeleteError? = null,
    @EncodeDefault(mode = EncodeDefault.Mode.NEVER)
    val note: String? = null,
  )

  /** @property change `delete` or `modify` */
  @Serializable
  data class SafeDeleteFileChange(val path: String, val change: String)

  @Serializable
  data class SafeDeleteCandidate(
    val targetIndex: Int,
    val kind: String,
    @EncodeDefault(mode = EncodeDefault.Mode.NEVER)
    val symbol: SymbolInfo? = null,
  )

  /** @property fixable true if the deletion itself edits the usage, so it does not stay broken */
  @Serializable
  data class SafeDeleteConflict(
    val description: String,
    @EncodeDefault(mode = EncodeDefault.Mode.NEVER)
    val filePath: String? = null,
    val fixable: Boolean,
  )

  @Serializable
  data class SafeDeleteError(val kind: String, val hint: String)
}
