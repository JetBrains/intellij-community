// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.hunk

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.runAndLogException
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.ex.util.LexerEditorHighlighter
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.editor.markup.FontFamilies
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.limits.FileSizeLimit
import com.intellij.util.PathUtil

/**
 * The language highlighter of each file name, from [EditorHighlighterFactory].
 * A null value means that the file has no language tokens.
 * A cached highlighter holds at most the text of the last side that it lexed, see [HunkSection.SideCache].
 * The cache keeps the [MAX_SIZE] file names that were used last, so a patch of many files does not keep a highlighter for each.
 * The key is the file name and not the file type, because one TextMate file type gives a different highlighter for each extension.
 * [sideCache] holds the sides that these highlighters lexed last, and [useScheme] drops both caches for a new scheme.
 * The patch editor, the patch fences and the diff viewers share this policy.
 * The cache is not thread-safe. Use it under the lock of its owner.
 */
internal class LanguageHighlighters(private val project: Project?, scheme: EditorColorsScheme) {
  /** The scheme of the cached highlighters. */
  var scheme: EditorColorsScheme = scheme
    private set

  /** The sides of the last section that these highlighters lexed. */
  val sideCache: HunkSection.SideCache = HunkSection.SideCache()

  private val highlighters = object : LinkedHashMap<String, EditorHighlighter?>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: Map.Entry<String, EditorHighlighter?>): Boolean = size > MAX_SIZE
  }

  private val families = HashSet<FontFamilies>()

  /** The font families of the highlighters since the last [clear], also of the highlighters that the cache dropped. */
  val fontFamilies: Set<FontFamilies>
    get() = families.toSet()

  /** Returns the highlighter of the file type of [fileName], or null for a plain text file or on an error. */
  fun get(fileName: String): EditorHighlighter? {
    if (highlighters.containsKey(fileName)) return highlighters[fileName]
    val highlighter = runReadActionBlocking { createLanguageHighlighter(project, scheme, fileName) }
    highlighters[fileName] = highlighter
    if (highlighter != null) families.addAll(highlighter.textAttributesFontFamilies)
    return highlighter
  }

  /** Drops the cached highlighters and sides when [scheme] is another scheme, because a highlighter keeps its scheme. */
  fun useScheme(scheme: EditorColorsScheme) {
    if (this.scheme === scheme) return
    this.scheme = scheme
    highlighters.clear()
    families.clear()
    sideCache.clear()
  }

  private companion object {
    private const val MAX_SIZE = 64
  }
}

/**
 * Returns the highlighter of the file type of [fileName] from [EditorHighlighterFactory], or null for a plain text file
 * or on an error. The caller holds the read lock.
 */
internal fun createLanguageHighlighter(project: Project?, scheme: EditorColorsScheme, fileName: String): EditorHighlighter? =
  logger<LanguageHighlighters>().runAndLogException {
    EditorHighlighterFactory.getInstance().createEditorHighlighter(scheme, fileName, project)
  }?.takeUnless { it is LexerEditorHighlighter && it.isPlain }

/** Returns the last segment of [path], the name that gives the file type of the code, or null for a null or empty name. */
internal fun codeFileName(path: String?): String? = path?.let { PathUtil.getFileName(it) }?.takeIf { it.isNotEmpty() }

/**
 * Returns true when the code in the hunks of [text] gets the colors of its language.
 * Above [FileSizeLimit.getDefaultIntellisenseLimit] characters (2.5 MB by default), the hunk lines keep only their patch colors.
 */
internal fun lexesHunkCode(text: CharSequence): Boolean = text.length <= FileSizeLimit.getDefaultIntellisenseLimit()
