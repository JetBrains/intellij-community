// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.markup

import org.jdom.Element
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class FontSizeEmTest {
  @Test
  fun `equal sizes give equal values`() {
    assertEquals(FontSizeEm.of(1.8f), FontSizeEm.of(1.8f))
    assertEquals(FontSizeEm.of(1.8f).hashCode(), FontSizeEm.of(1.8f).hashCode())
    assertNotEquals(FontSizeEm.of(1.8f), FontSizeEm.of(2.2f))
    assertEquals(1.8f, FontSizeEm.of(1.8f).value())
  }

  @Test
  fun `an equal size gives the same instance, so a cache that matches by identity finds it`() {
    assertSame(FontSizeEm.of(2.2f), FontSizeEm.of(2.2f))
    assertSame(FontSizeEm.of(1.8f), FontSizeEm.of(1.8f))
    assertSame(FontSizeEm.of(1.3f), FontSizeEm.of(1.3f))
  }

  @Test
  fun `a size out of range is rejected`() {
    assertThrows<IllegalArgumentException> { FontSizeEm.of(0f) }
    assertThrows<IllegalArgumentException> { FontSizeEm.of(-1f) }
    assertThrows<IllegalArgumentException> { FontSizeEm.of(FontSizeEm.MAX_VALUE + 1f) }
    assertThrows<IllegalArgumentException> { FontSizeEm.of(Float.NaN) }
  }

  @Test
  fun `the attributes keep the font size in em, and it makes them not empty`() {
    val attributes = TextAttributes()
    attributes.fontSizeEm = FontSizeEm.of(2f)

    assertEquals(FontSizeEm.of(2f), attributes.fontSizeEm)
    assertFalse(attributes.isEmpty)
    assertNotEquals(TextAttributes(), attributes)
    assertEquals(attributes, attributes.clone())
  }

  @Test
  fun `the font size in em above wins in a merge, and the one under stays without one above`() {
    val under = TextAttributes()
    under.fontSizeEm = FontSizeEm.of(1.3f)
    val above = TextAttributes()
    above.fontSizeEm = FontSizeEm.of(2.2f)

    assertEquals(FontSizeEm.of(2.2f), TextAttributes.merge(under, above).fontSizeEm)
    assertEquals(FontSizeEm.of(1.3f), TextAttributes.merge(under, TextAttributes()).fontSizeEm)
  }

  @Test
  fun `the XML form keeps no font size in em`() {
    val attributes = TextAttributes()
    attributes.fontSizeEm = FontSizeEm.of(1.8f)
    val element = Element("value")
    attributes.writeExternal(element)

    val read = TextAttributes()
    read.readExternal(element)

    assertNull(read.fontSizeEm)
  }
}
