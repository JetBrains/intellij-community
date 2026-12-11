// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.editor.markup.FontFamilies
import com.intellij.openapi.editor.markup.FontSizeEm
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class TextFontsKeyTest {
  @Test
  fun `text without font families and font size in em has no key`() {
    assertThat(TextFontsKey.of(null, null)).isNull()
    assertThat(TextFontsKey.of(null, FontSizeEm.of(1f))).isNull()
  }

  @Test
  fun `a key drops 1 em`() {
    val fontFamilies = FontFamilies.of("JetBrains Mono")

    val key = TextFontsKey.of(fontFamilies, FontSizeEm.of(1f))

    assertThat(key).isEqualTo(TextFontsKey.of(fontFamilies))
    assertThat(key?.fontSizeEm).isNull()
  }

  @Test
  fun `keys are equal when their font families and font sizes in em are equal`() {
    val fontFamilies = FontFamilies.of("JetBrains Mono")

    val resized = TextFontsKey.of(fontFamilies, FontSizeEm.of(2f))

    assertThat(resized).isEqualTo(TextFontsKey.of(FontFamilies.of("JetBrains Mono"), FontSizeEm.of(2f)))
    assertThat(resized).hasSameHashCodeAs(TextFontsKey.of(FontFamilies.of("JetBrains Mono"), FontSizeEm.of(2f)))
    assertThat(resized).isNotEqualTo(TextFontsKey.of(fontFamilies))
    assertThat(resized).isNotEqualTo(TextFontsKey.of(fontFamilies, FontSizeEm.of(3f)))
    assertThat(resized).isNotEqualTo(TextFontsKey.of(null, FontSizeEm.of(2f)))
  }

  @Test
  fun `a key without font families resizes the editor fonts`() {
    val key = TextFontsKey.of(null, FontSizeEm.of(2f))

    assertThat(key?.fontFamilies).isNull()
    assertThat(key?.fontSizeEm).isEqualTo(FontSizeEm.of(2f))
  }
}
