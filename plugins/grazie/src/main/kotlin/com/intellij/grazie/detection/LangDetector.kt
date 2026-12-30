// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.grazie.detection

import ai.grazie.detector.ChainLanguageDetector.ChainDetectionResult
import ai.grazie.nlp.langs.Language
import ai.grazie.nlp.tokenizer.word.StandardWordTokenizer.words
import com.intellij.grazie.config.DetectionContext
import com.intellij.grazie.text.TextContent
import com.intellij.grazie.utils.HighlightingUtil
import com.intellij.grazie.utils.LanguageDetectorHolder
import com.intellij.grazie.utils.NaturalTextDetector
import com.intellij.util.containers.ContainerUtil
import kotlin.math.abs

/**
 * Use [BatchLangDetector] for more accurate results, if possible
 */
object LangDetector {
  private const val MAX_RECENT = 4
  private const val MAX_EDIT = 16

  private val cache = ContainerUtil.createConcurrentSoftValueMap<String, ChainDetectionResult>()

  /** The last texts the chain actually detected, newest first. */
  @Volatile
  private var recentDetections: List<Pair<String, ChainDetectionResult>> = emptyList()

  internal fun getCleanText(text: TextContent, offset: Int? = null): String? =
    text.substring(offset ?: HighlightingUtil.stripPrefix(text))
      .take(LanguageDetectorHolder.LIMIT)
      .takeIf { NaturalTextDetector.seemsNatural(it) }

  internal fun detectWithDetails(textToDetect: String): ChainDetectionResult {
    require(textToDetect.length <= LanguageDetectorHolder.LIMIT)
    return cache.computeIfAbsent(textToDetect) { text ->
      findRecentResult(text) ?: detect(text)
    }
  }

  private fun detect(text: String): ChainDetectionResult {
    val result = LanguageDetectorHolder.get().detectWithDetails(text, isReliable = true)
    recentDetections = (listOf(text to result) + recentDetections.filter { it.first != text }).take(MAX_RECENT)
    return result
  }

  /**
   * The result of a recently detected text that differs from [text] by a small edit. A few typed characters cannot
   * flip the language of a whole text, so the detection of the anchor text holds. A reused result does not become an
   * anchor itself, so a text that keeps changing is detected again after [MAX_EDIT] characters.
   */
  private fun findRecentResult(text: String): ChainDetectionResult? {
    return recentDetections.firstOrNull { (anchor, _) -> isSmallEdit(anchor, text) }?.second
  }

  private fun isSmallEdit(anchor: String, text: String): Boolean {
    if (abs(anchor.length - text.length) > MAX_EDIT) return false
    val shorter = minOf(anchor.length, text.length)
    if (shorter == 0) return false
    var prefix = 0
    while (prefix < shorter && anchor[prefix] == text[prefix]) prefix++
    var suffix = 0
    while (suffix < shorter - prefix && anchor[anchor.length - 1 - suffix] == text[text.length - 1 - suffix]) suffix++
    val common = prefix + suffix
    return common >= shorter - MAX_EDIT && common * 10 >= shorter * 9
  }

  /**
   * Get natural language of text.
   *
   * It will perform NGram and Rule-based search for possible languages.
   *
   * @return Language that is detected.
   */
  fun getLanguage(text: TextContent, offset: Int? = null): Language? {
    val cleanText = getCleanText(text, offset) ?: return null
    return detectWithDetails(cleanText).result.preferred.takeIf { it != Language.UNKNOWN }
  }

  /**
   * Update local detection context from text
   */
  fun updateContext(text: CharSequence, context: DetectionContext.Local) {
    val textToDetect = text.take(LanguageDetectorHolder.LIMIT).toString()
    val details = detectWithDetails(textToDetect)
    val wordsCount = textToDetect.words().count()
    context.update(text.length, wordsCount, details)
  }
}
