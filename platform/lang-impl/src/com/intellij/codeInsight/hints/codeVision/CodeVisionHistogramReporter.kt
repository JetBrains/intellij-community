// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints.codeVision

import com.intellij.codeInsight.hints.codeVision.CodeVisionFusCollector.HISTOGRAM_BUCKETS
import com.intellij.internal.statistic.eventLog.events.EventFields
import com.intellij.internal.statistic.eventLog.events.EventPair
import com.intellij.internal.statistic.eventLog.events.FusHistogram
import com.intellij.internal.statistic.eventLog.events.FusHistogramBuilder
import com.intellij.internal.statistic.utils.StatisticsUploadAssistant
import com.intellij.internal.statistic.utils.StatisticsUtil
import com.intellij.lang.Language
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.getOrCreateUserDataUnsafe
import com.intellij.openapi.util.removeUserData
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus.Internal
import java.util.concurrent.ConcurrentHashMap

@Internal
@Service(Service.Level.PROJECT)
class CodeVisionHistogramReporter internal constructor(private val project: Project, private val scope: CoroutineScope) {
  // Keep these record* functions below as instance functions.
  // They force service initialization on the first recorded duration.
  // Editor release needs the service but must not initialize it (CodeVisionFusEditorListener).

  private fun recordProviderDuration(editor: Editor, language: Language, durationMs: Long, providerClass: Class<*>) {
    val fusProviderStorage = getProviderStorage(editor, language)
    fusProviderStorage.logProviderCollectionDuration(providerClass, durationMs)
  }

  private fun recordVcsAnnotationDuration(psiFile: PsiFile, durationMs: Long) {
    val histogramBuilder = getHistogramBuilder(psiFile)
    histogramBuilder.addValue(durationMs)
  }

  private fun getProviderStorage(editor: Editor, language: Language): CodeVisionFusProviderStorage {
    // not race free - but it is not a problem. We are OK if we lose data in this case
    return editor.getOrCreateUserDataUnsafe(PROVIDER_STORAGE_KEY) { CodeVisionFusProviderStorage(language) }
  }

  private fun getHistogramBuilder(psiFile: PsiFile): FusHistogramBuilder {
    // not race free - but it is not a problem. We are OK if we lose data in this case
    return psiFile.getOrCreateUserDataUnsafe(VCS_ANNOTATION_HISTOGRAM_KEY) { FusHistogramBuilder(HISTOGRAM_BUCKETS) }
  }

  private suspend fun reportToFus(document: Document,
                                  textLength: Int,
                                  fusData: CodeVisionFusData) {
    class Result(val psiFile: PsiFile, val vcsAnnotationHistogram: FusHistogram)

    val vcsAnnotationHistResult = readAction {
      if (project.isDisposed) return@readAction null
      val psiFile = PsiDocumentManager.getInstance(project).getPsiFile(document) ?: return@readAction null
      val vcsAnnotationHistogram = psiFile.getUserData(VCS_ANNOTATION_HISTOGRAM_KEY)?.build()
                                   ?: return@readAction null
      Result(psiFile, vcsAnnotationHistogram)
    }
    // we remove it because editor may be closed, but the file remains. In order not to report its data several times, we need to remove e
    if (vcsAnnotationHistResult != null) {
      val file = vcsAnnotationHistResult.psiFile
      file.putUserData(VCS_ANNOTATION_HISTOGRAM_KEY, null)
      val vcsAnnotationHistogram = vcsAnnotationHistResult.vcsAnnotationHistogram
      CodeVisionFusCollector.VCS_ANNOTATION_CALCULATION_DURATION_HISTOGRAM.log(project, vcsAnnotationHistogram.buckets.toList(),
                                                                               file.language,
                                                                               textLength)
    }

    val language = fusData.language
    for ([providerClass, histogram] in fusData.providerClassToHistogram) {
      CodeVisionFusCollector.CODE_VISION_DURATION_HISTOGRAM.log(project, listOf(
        EventPair(CodeVisionFusCollector.HISTOGRAM_FIELD, histogram.toList()),
        EventPair(EventFields.Language, language),
        EventPair(EventFields.Size, textLength),
        EventPair(CodeVisionFusCollector.PROVIDER_CLASS_FIELD, providerClass)
      ))
    }
  }

  companion object {
    internal fun reportCodeVisionProviderDuration(editor: Editor, language: Language, durationMs: Long, providerClass: Class<*>) {
      if (!StatisticsUploadAssistant.isCollectAllowedOrForced()) return
      editor.project?.service<CodeVisionHistogramReporter>()?.recordProviderDuration(editor, language, durationMs, providerClass)
    }

    @Internal
    fun reportVcsAnnotationDuration(psiFile: PsiFile, durationMs: Long) {
      if (!StatisticsUploadAssistant.isCollectAllowedOrForced()) return
      psiFile.project.service<CodeVisionHistogramReporter>().recordVcsAnnotationDuration(psiFile, durationMs)
    }

    internal fun submitToFus(editor: Editor) {
      val project = editor.project ?: return
      if (project.isDisposed) return
      val reporter = project.serviceIfCreated<CodeVisionHistogramReporter>() ?: return
      val storage = editor.getUserData(PROVIDER_STORAGE_KEY) ?: return
      val document = editor.document
      val textLength = StatisticsUtil.roundToPowerOfTwo(document.textLength)
      val fusData = storage.flush()
      // avoid capturing Editor in the coroutine
      reporter.scope.launch {
        reporter.reportToFus(document, textLength, fusData)
      }
    }

    internal fun dropProviderStorages() {
      for (editor in EditorFactory.getInstance().allEditors) {
        editor.removeUserData(PROVIDER_STORAGE_KEY)
      }
    }
  }
}

private val PROVIDER_STORAGE_KEY: Key<CodeVisionFusProviderStorage> = Key.create("code.vision.fus.provider.storage")
private val VCS_ANNOTATION_HISTOGRAM_KEY: Key<FusHistogramBuilder> = Key.create("vcs.annotation.histogram")

private class CodeVisionFusProviderStorage(val language: Language) {
  private val providerClassToHistogram: ConcurrentHashMap<Class<*>, FusHistogramBuilder> = ConcurrentHashMap()

  fun logProviderCollectionDuration(providerClass: Class<*>, durationMs: Long) {
    val fusHistogramBuilder = providerClassToHistogram.computeIfAbsent(providerClass
    ) { FusHistogramBuilder(HISTOGRAM_BUCKETS) }
    synchronized(fusHistogramBuilder) {
      fusHistogramBuilder.addValue(durationMs)
    }
  }

  fun flush(): CodeVisionFusData {
    val providerClassToHistogram = providerClassToHistogram.mapValues {
      synchronized(it.value) {
        it.value.build().buckets
      }
    }
    return CodeVisionFusData(language, providerClassToHistogram)
  }
}

private class CodeVisionFusData(
  val language: Language,
  val providerClassToHistogram: Map<Class<*>, IntArray>,
)
