// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.plugins.markdown.fenceInjection

import com.intellij.lang.Language
import com.intellij.lang.LanguageParserDefinitions
import com.intellij.lang.injection.MultiHostInjector
import com.intellij.lang.injection.MultiHostRegistrar
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.elementType
import org.intellij.plugins.markdown.injection.MarkdownCodeFenceUtils
import org.intellij.plugins.markdown.injection.aliases.CodeFenceLanguageGuesser
import org.intellij.plugins.markdown.lang.MarkdownTokenTypes
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownCodeFence
import org.intellij.plugins.markdown.settings.MarkdownSettings
import org.jetbrains.annotations.ApiStatus

/**
 * Injector for Markdown code-fences
 *
 * It is capable of injecting code in:
 *
 * * Top-level code fences with support of formatting and correct alignment on Enter.
 *
 * * Blockquote/in-list code fences with a formatting model.
 *   These fences use multiple injection fragments to preserve their container indentation.
 */
internal open class CodeFenceInjector : MultiHostInjector, DumbAware {
  private val toInject = listOf(MarkdownCodeFence::class.java)

  override fun elementsToInjectIn(): List<Class<out PsiElement>?> = toInject

  override fun getLanguagesToInject(registrar: MultiHostRegistrar, host: PsiElement) {
    if (host !is MarkdownCodeFence || !host.isValidHost) {
      return
    }
    val [language, extension] = findLangForInjection(host) ?: return
    val injection = findInjection(host, language, extension) ?: return
    registrar.startInjecting(injection.language, injection.extension)
    injectInMultiplePlaces(host, registrar, injection.places)
    registrar.makeInspectionsLenient(true)
    registrar.doneInjecting()
  }

  protected open fun findLangForInjection(element: MarkdownCodeFence): Pair<Language, String?>? = findFenceLanguage(element)
}

private fun findInjection(host: MarkdownCodeFence, language: Language, extension: String?): CodeFenceInjection? {
  if (host.children.all { it.elementType != MarkdownTokenTypes.CODE_FENCE_CONTENT }) {
    return null
  }
  if (!canBeInjected(language)) {
    return null
  }
  val places = createInjectionPlaces(host)
  if (places.isEmpty()) {
    return null
  }
  return CodeFenceInjection(language, extension, places)
}

private fun canBeInjected(language: Language): Boolean {
  return LanguageParserDefinitions.INSTANCE.forLanguage(language) != null
}

private fun findFenceLanguage(element: MarkdownCodeFence): Pair<Language, String?>? {
  val name = element.fenceLanguage ?: return null
  return CodeFenceLanguageGuesser.guessLanguageWithExtensionForInjection(name).takeIf {
    MarkdownSettings.getInstance().areInjectionsEnabled
  }
}

/**
 * Such a code fence will make use of IntelliJ Formatter.
 *
 * But the problem is that not all formatters are ready to work in the injected context, so we should do it with great care.
 */
private fun createInjectionPlaces(host: MarkdownCodeFence): List<InjectionPlace> {
  val elements = MarkdownCodeFence.obtainFenceContent(host, withWhitespaces = false) ?: return emptyList()
  val openingIndentColumns = MarkdownCodeFenceUtils.getOpeningIndentationColumns(host)
  return if (openingIndentColumns == 0) {
    createInjectionPlaces(elements)
  }
  else {
    createIndentedInjectionPlaces(elements, openingIndentColumns)
  }
}

private fun injectInMultiplePlaces(host: MarkdownCodeFence, registrar: MultiHostRegistrar, places: List<InjectionPlace>) {
  if (places.size == 1) {
    val place = places.single()
    registrar.addPlace(place.prefix, place.suffix, host, place.range)
    return
  }

  val first = places.first()
  val last = places.last()

  registrar.addPlace(first.prefix, first.suffix, host, first.range)
  for ((range, prefix, suffix) in places.drop(1).dropLast(1)) {
    registrar.addPlace(prefix, suffix, host, range)
  }
  registrar.addPlace(last.prefix, last.suffix, host, last.range)
}

private fun createInjectionPlaces(elements: List<PsiElement>): List<InjectionPlace> {
  val places = mutableListOf<InjectionPlace>()
  var prefix = ""
  for (group in groupAdjacentElements(elements)) {
    if (group.all { it is PsiWhiteSpace }) {
      val whitespace = group.joinToString(separator = "") { it.text }
      if (places.isEmpty()) {
        prefix += whitespace
      } else {
        val last = places.last()
        places[places.lastIndex] = last.copy(suffix = last.suffix + whitespace)
      }
    } else {
      val range = TextRange(group.first().startOffsetInParent, group.last().startOffsetInParent + group.last().textLength)
      places += InjectionPlace(range, prefix)
      prefix = ""
    }
  }
  return places
}

private fun createIndentedInjectionPlaces(elements: List<PsiElement>, openingIndentColumns: Int): List<InjectionPlace> {
  val places = mutableListOf<InjectionPlace>()
  var prefix = ""
  for (element in elements) {
    if (element is PsiWhiteSpace) {
      if (places.isEmpty()) {
        prefix += element.text
      }
      else {
        val last = places.last()
        places[places.lastIndex] = when {
          last.suffix.isEmpty() && last.range.endOffset == element.startOffsetInParent -> {
            last.copy(range = TextRange(last.range.startOffset, element.startOffsetInParent + element.textLength))
          }
          else -> last.copy(suffix = last.suffix + element.text)
        }
      }
      continue
    }
    val startOffset = element.startOffsetInParent + MarkdownCodeFenceUtils.getIndentationInfo(element.text, openingIndentColumns).length
    val endOffset = element.startOffsetInParent + element.textLength
    if (startOffset <= endOffset) {
      places += InjectionPlace(TextRange(startOffset, endOffset), prefix)
      prefix = ""
    }
  }
  return places
}

private fun groupAdjacentElements(elements: List<PsiElement>): List<List<PsiElement>> {
  val groups = mutableListOf<MutableList<PsiElement>>()
  for (element in elements) {
    val previous = groups.lastOrNull()?.lastOrNull()
    if (previous == null || previous.textRangeInParent.endOffset < element.textRangeInParent.startOffset) {
      groups += mutableListOf(element)
    } else {
      groups.last() += element
    }
  }
  return groups
}

/**
 * The injection of [CodeFenceInjector] for a code fence.
 * [extension] is the file extension of the injected file, or `null` for the default one.
 */
@ApiStatus.Internal
class CodeFenceInjection(val language: Language, val extension: String?, val places: List<InjectionPlace>)

/** One fragment of a code fence. [range] is relative to the code fence. */
@ApiStatus.Internal
data class InjectionPlace(val range: TextRange, val prefix: String = "", val suffix: String = "")

/** Returns the injection of [CodeFenceInjector] for [host] with the language from the info string, or `null` when there is no injection. */
@ApiStatus.Internal
fun findCodeFenceInjection(host: MarkdownCodeFence): CodeFenceInjection? {
  val [language, extension] = findFenceLanguage(host) ?: return null
  return findInjection(host, language, extension)
}
