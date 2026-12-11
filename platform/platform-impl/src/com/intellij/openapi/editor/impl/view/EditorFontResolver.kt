// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.editor.colors.FontPreferences
import com.intellij.openapi.editor.colors.impl.FontPreferencesImpl
import com.intellij.openapi.editor.colors.impl.FontPreferencesSnapshot
import com.intellij.openapi.editor.impl.FontFamilyService
import com.intellij.openapi.editor.impl.FontInfo
import com.intellij.openapi.editor.markup.FontFamilies
import com.intellij.openapi.editor.markup.FontSizeEm
import java.awt.Font
import java.awt.font.FontRenderContext

/**
 * Turns the font settings of one editor into fonts and character widths.
 * The text layout and the soft wraps read the same resolver, so they measure with the same fonts.
 *
 * The resolver also holds the resolved keys of the editor: the [TextFontsKey] values that its text can have.
 * It keeps the [TextFonts] of each key. A reader gets them with [fonts] and never creates fonts.
 * An event resolves new keys with [withKeys], which gives a new resolver, see [EditorView.resolveTextFonts].
 *
 * [EditorView] keeps one resolver in [EditorViewSnapshot].
 * A settings change and a render context change make the view build a new resolver for the same resolved values.
 * The resolver is immutable and safe to use on any thread.
 */
internal class EditorFontResolver private constructor(
  private val editorPreferences: FontPreferences,
  private val fontRenderContext: FontRenderContext,
  private val specialCharacterFont: Font?,
  private val fontFamiliesEnabled: Boolean,
  private val editorFonts: TextFonts,
  private val resolved: List<ResolvedFonts>,
) {
  /**
   * A key with a font size in em takes no part, because the line metrics give a line with a bigger font its extra height,
   * see [com.intellij.openapi.editor.impl.EditorLineMetrics].
   */
  private val fontFamiliesAscent: Int = resolved.filter { it.key.fontSizeEm == null }.maxOfOrNull { it.fonts.ascent() } ?: 0

  private val fontFamiliesDescent: Int = resolved.filter { it.key.fontSizeEm == null }.maxOfOrNull { it.fonts.descent() } ?: 0

  private val fontFamiliesMaxCharWidth: Float = resolved.maxOfOrNull { it.fonts.maxCharWidth() } ?: 0f

  private val hasFontSizeEm: Boolean = resolved.any { it.key.fontSizeEm != null }

  private val fontFamiliesMaxPrintableAsciiWidth: Float = resolved
    .filter { it.fonts !== editorFonts }
    .maxOfOrNull { it.fonts.maxPrintableAsciiWidth() } ?: 0f

  /**
   * Returns the fonts of text that has no font families of its own.
   */
  fun editorFonts(): TextFonts {
    return editorFonts
  }

  /**
   * Returns the fonts of text with [fontFamilies] and [fontSizeEm].
   * Returns the editor fonts for text with no font families and no font size in em.
   * Also returns them for a key that is not resolved, and for a key without installed families and without a font size in em.
   * When the font families are off, see [com.intellij.openapi.editor.registry.EditorRegistry.isFontFamiliesEnabled],
   * each key gives the editor fonts.
   */
  fun fonts(fontFamilies: FontFamilies?, fontSizeEm: FontSizeEm? = null): TextFonts {
    return resolvedFonts(fontFamilies, fontSizeEm) ?: editorFonts
  }

  /**
   * Returns the fonts of text with [fontFamilies] and [fontSizeEm], or `null` when their key is not resolved, see [TextFontsKey].
   * Returns the editor fonts for text with no font families and no font size in em,
   * and for a resolved key without installed families and without a font size in em, see [fonts].
   * A reader that gets `null` uses the editor fonts and asks the editor to resolve the key later.
   */
  fun resolvedFonts(fontFamilies: FontFamilies?, fontSizeEm: FontSizeEm? = null): TextFonts? {
    val size = TextFontsKey.effectiveSize(fontSizeEm)
    if (fontFamilies == null && size == null) {
      return editorFonts
    }
    return find(resolved, fontFamilies, size)?.fonts
  }

  /**
   * Tells whether [withKeys] added the key of [fontFamilies] and [fontSizeEm] to this resolver or to an earlier one.
   */
  fun isResolved(fontFamilies: FontFamilies, fontSizeEm: FontSizeEm? = null): Boolean {
    return find(resolved, fontFamilies, TextFontsKey.effectiveSize(fontSizeEm)) != null
  }

  /**
   * Returns the resolved keys, oldest first.
   */
  fun resolvedKeys(): List<TextFontsKey> {
    return resolved.map { it.key }
  }

  /**
   * Returns a resolver that also has the fonts of [keys], or this resolver when it already has all of them.
   * Keys with the same installed families and the same font size in em share one [TextFonts].
   * A key without installed families and without a font size in em gets the editor fonts.
   * It is resolved too, so that a reader does not report it again.
   */
  fun withKeys(keys: Collection<TextFontsKey>): EditorFontResolver {
    var added: ArrayList<ResolvedFonts>? = null
    for (key in keys) {
      if (find(resolved, key) == null) {
        val current = added ?: ArrayList()
        if (find(current, key) == null) {
          current.add(createResolvedFonts(key, current))
          added = current
        }
      }
    }
    if (added == null) {
      return this
    }
    return EditorFontResolver(
      editorPreferences = editorPreferences,
      fontRenderContext = fontRenderContext,
      specialCharacterFont = specialCharacterFont,
      fontFamiliesEnabled = fontFamiliesEnabled,
      editorFonts = editorFonts,
      resolved = java.util.List.copyOf(resolved + added),
    )
  }

  /**
   * Tells whether a resolved key has a font size in em, see [TextFontsKey.fontSizeEm].
   */
  fun hasFontSizeEm(): Boolean {
    return hasFontSizeEm
  }

  /**
   * Tells whether a font size in em changes the size of text. When the font families are off, each key gives the editor fonts.
   */
  fun resizesText(): Boolean {
    return fontFamiliesEnabled
  }

  /**
   * Returns the largest ascent of the fonts of the resolved font families, or 0 without them.
   * The ascent includes the leading, see [TextFonts.ascent].
   */
  fun fontFamiliesAscent(): Int {
    return fontFamiliesAscent
  }

  /**
   * Returns the largest descent of the fonts of the resolved font families, or 0 without them.
   */
  fun fontFamiliesDescent(): Int {
    return fontFamiliesDescent
  }

  /**
   * Returns the largest [TextFonts.maxCharWidth] of the resolved font families, or 0 without them.
   */
  fun fontFamiliesMaxCharWidth(): Float {
    return fontFamiliesMaxCharWidth
  }

  /**
   * Returns an upper bound of the width of a printable ASCII character in the editor fonts and in the resolved font families.
   */
  fun maxPrintableAsciiWidth(): Float {
    return maxOf(editorFonts.maxPrintableAsciiWidth(), fontFamiliesMaxPrintableAsciiWidth)
  }

  /**
   * Returns the render context of all fonts of this resolver.
   */
  fun fontRenderContext(): FontRenderContext {
    return fontRenderContext
  }

  /**
   * Returns the font of the special character codes, or `null` when the editor does not show special characters.
   * See [SpecialCharacterFragment].
   */
  fun specialCharacterFont(): Font? {
    return specialCharacterFont
  }

  private fun createResolvedFonts(key: TextFontsKey, added: List<ResolvedFonts>): ResolvedFonts {
    val installedNames: List<String>
    val fontFamilies = key.fontFamilies
    if (fontFamiliesEnabled && fontFamilies != null) {
      installedNames = fontFamilies.names().filter { FontFamilyService.isAvailable(it) }
    } else {
      installedNames = listOf()
    }
    val fontSizeEm = key.fontSizeEm
    val fonts: TextFonts
    if (installedNames.isEmpty() && (fontSizeEm == null || !fontFamiliesEnabled)) {
      fonts = editorFonts
    } else {
      val shared = sharedFonts(resolved, installedNames, fontSizeEm) ?: sharedFonts(added, installedNames, fontSizeEm)
      fonts = shared ?: createFonts(installedNames, fontSizeEm?.value() ?: 1f)
    }
    return ResolvedFonts(key, installedNames, fonts)
  }

  /**
   * Creates the fonts of the installed families and of the editor fonts after them, at the editor font size times [em].
   */
  private fun createFonts(installedNames: List<String>, em: Float): TextFonts {
    val preferences = preferencesAt(em)
    if (installedNames.isEmpty()) {
      return TextFonts(preferences, fontRenderContext, specialCharacterFont)
    }
    return TextFonts.forFontFamilies(installedNames, preferences, fontRenderContext, specialCharacterFont)
  }

  /**
   * Gives the editor font preferences with each font size times [em].
   */
  private fun preferencesAt(em: Float): FontPreferences {
    if (em == 1f) {
      return editorPreferences
    }
    var snapshot = editorPreferences.snapshot as? FontPreferencesSnapshot ?: return editorPreferences
    for (family in snapshot.effectiveFontFamilies) {
      snapshot = snapshot.withFontSize(family, snapshot.getSize2D(family) * em)
    }
    return snapshot
  }

  private fun sharedFonts(entries: List<ResolvedFonts>, installedNames: List<String>, fontSizeEm: FontSizeEm?): TextFonts? {
    return entries.firstOrNull { it.installedNames == installedNames && it.key.fontSizeEm == fontSizeEm }?.fonts
  }

  /**
   * A resolved key, the installed families of its names, in their order, and their fonts.
   */
  private class ResolvedFonts(
    val key: TextFontsKey,
    val installedNames: List<String>,
    val fonts: TextFonts,
  )

  companion object {
    /**
     * Marks a snapshot that has no resolver yet.
     */
    @JvmField
    val UNINITIALIZED: EditorFontResolver = create(
      editorPreferences = FontPreferencesImpl(),
      fontRenderContext = FontInfo.getFontRenderContext(null),
      specialCharacterFont = null,
      fontFamiliesEnabled = false,
      keys = listOf(),
    )

    /**
     * Creates the resolver of the font settings of an editor, with the fonts of [keys].
     *
     * @param editorPreferences the font preferences of the editor
     * @param specialCharacterFont the font of the special character codes, or `null` when the editor does not show special characters
     * @param fontFamiliesEnabled whether the editor shows font families. When it does not, each value gives the editor fonts.
     */
    @JvmStatic
    fun create(
      editorPreferences: FontPreferences,
      fontRenderContext: FontRenderContext,
      specialCharacterFont: Font?,
      fontFamiliesEnabled: Boolean,
      keys: Collection<TextFontsKey>,
    ): EditorFontResolver {
      val snapshot = editorPreferences.snapshot
      val editorFonts = TextFonts(snapshot, fontRenderContext, specialCharacterFont)
      val resolver = EditorFontResolver(
        editorPreferences = snapshot,
        fontRenderContext = fontRenderContext,
        specialCharacterFont = specialCharacterFont,
        fontFamiliesEnabled = fontFamiliesEnabled,
        editorFonts = editorFonts,
        resolved = listOf(),
      )
      return resolver.withKeys(keys)
    }

    private fun find(resolved: List<ResolvedFonts>, key: TextFontsKey): ResolvedFonts? {
      return find(resolved, key.fontFamilies, key.fontSizeEm)
    }

    /**
     * Finds the resolved key of [fontFamilies] and [fontSizeEm].
     * [fontSizeEm] is an effective size, see [TextFontsKey.effectiveSize].
     * [FontFamilies] and [FontSizeEm] equality checks the identity first, so a lookup of the same objects is fast.
     */
    private fun find(resolved: List<ResolvedFonts>, fontFamilies: FontFamilies?, fontSizeEm: FontSizeEm?): ResolvedFonts? {
      for (entry in resolved) {
        if (entry.key.fontFamilies == fontFamilies && entry.key.fontSizeEm == fontSizeEm) {
          return entry
        }
      }
      return null
    }
  }
}
