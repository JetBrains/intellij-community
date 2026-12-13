package com.intellij.driver.sdk

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.client.service
import com.intellij.driver.client.utility
import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.sdk.ui.components.common.isMissingRemoteMethod
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

@Remote(
  serviceInterface = "com.intellij.codeInsight.daemon.DaemonCodeAnalyzer",
  value = "com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerImpl"
)
interface DaemonCodeAnalyzer {
  fun isRunningOrPending(): Boolean

  fun isAllAnalysisFinished(psiFile: PsiFile): Boolean
  fun getHighlights(document: Document, severity: HighlightSeverity?, project: Project): List<HighlightInfo>

  @Deprecated("Removed from DaemonCodeAnalyzerImpl in 263 (IJPL-256395), works only with older IDEs. Use LineMarkersPass.getDisplayedLineMarkers instead.")
  fun getLineMarkers(document: Document, project: Project): List<LineMarkerInfo>
  fun restart(reason: String)
}

@Remote("com.intellij.codeInsight.daemon.impl.HighlightInfo")
interface HighlightInfo {
  fun getDescription(): String?
  fun getSeverity(): HighlightSeverity
  fun getText(): String
  fun getHighlighter(): RangeHighlighterEx?
  fun fromRangeHighlighter(rangeHighlighter: RangeHighlighter): HighlightInfo?
  fun getType(): HighlightInfoType
}

@Remote("com.intellij.lang.annotation.HighlightSeverity")
interface HighlightSeverity {
  fun getName(): String
}

@Remote("com.intellij.openapi.editor.ex.RangeHighlighterEx")
interface RangeHighlighterEx {
  fun getTextAttributesKey(): TextAttributesKey
  fun getStartOffset(): Int
  fun getEndOffset(): Int
}

@Remote("com.intellij.codeInsight.daemon.impl.HighlightInfoType")
interface HighlightInfoType {
  fun getSeverity(psiElement: PsiElement): HighlightSeverity
  fun getAttributesKey(): TextAttributesKey
}

@Remote("com.intellij.openapi.editor.colors.TextAttributesKey")
interface TextAttributesKey {
  fun compareTo(key: TextAttributesKey): Int
  fun getExternalName(): String
}

@Remote("com.intellij.codeInsight.daemon.impl.LineMarkersPass")
interface LineMarkersPass {
  fun getDisplayedLineMarkers(document: Document, project: Project): List<LineMarkerInfo>
}

@Remote("com.intellij.codeInsight.daemon.LineMarkerInfo")
interface LineMarkerInfo {
  fun getElement(): PsiElement
}

fun Driver.isCodeAnalysisRunning(project: Project? = null): Boolean {
  return withContext(OnDispatcher.EDT) {
    service<DaemonCodeAnalyzer>(project ?: singleProject()).isRunningOrPending()
  }
}

@Remote("com.intellij.codeInsight.multiverse.CodeInsightContext")
private interface CodeInsightContext

@Remote("com.intellij.codeInsight.multiverse.EditorContextManager")
private interface EditorContextManager {
  fun getEditorContext(editor: Editor, project: Project): CodeInsightContext
}

@Remote("com.intellij.psi.PsiDocumentManager")
private interface PsiDocumentManager {
  fun getPsiFile(document: Document, context: CodeInsightContext): PsiFile?
}

fun Driver.isCodeAnalysisFinished(project: Project? = null, file: VirtualFile): Boolean {
  return withReadAction {
    val forProject = project ?: singleProject()
    val psiFile = findPsiFileOfSelectedEditor(forProject, file) ?: service<PsiManager>(forProject).findFile(file)
    service<DaemonCodeAnalyzer>(forProject).isAllAnalysisFinished(psiFile!!)
  }
}

/**
 * Returns the PSI file that the selected editor highlights, or `null` if the selected editor does not show [file].
 *
 * A file in several code insight contexts has a PSI file for each context, and `PsiManager.findFile` returns any of them.
 * The daemon highlights only the context of the editor, see `DaemonCodeAnalyzerImpl.isAnalysisFinishedFor`.
 * An IDE without code insight contexts gives `null`.
 */
private fun Driver.findPsiFileOfSelectedEditor(project: Project, file: VirtualFile): PsiFile? {
  val editor = service<FileEditorManager>(project).getSelectedTextEditor() ?: return null
  if (editor.getVirtualFile().getPath() != file.getPath()) return null
  try {
    val context = utility(EditorContextManager::class).getEditorContext(editor, project)
    return service<PsiDocumentManager>(project).getPsiFile(editor.getDocument(), context)
  }
  catch (e: Exception) {
    if (isMissingRemoteMethod(e)) return null
    throw e
  }
}

fun Driver.waitForCodeAnalysis(project: Project? = null, file: VirtualFile, timeout: Duration = 1.minutes) {
  withContext {
    waitFor("No Code analysis", timeout) {
      isCodeAnalysisFinished(project, file)
    }
  }
}

fun Driver.getHighlights(document: Document, project: Project? = null): List<HighlightInfo> {
  val project = project ?: singleProject()
  return withReadAction {
    service<DaemonCodeAnalyzer>(project).getHighlights(document, null, project)
  }
}

fun Driver.restartDaemonCodeAnalyzer(reason: String, project: Project? = null) {
  withContext(OnDispatcher.EDT) {
    service<DaemonCodeAnalyzer>(project ?: singleProject()).restart(reason)
  }
}