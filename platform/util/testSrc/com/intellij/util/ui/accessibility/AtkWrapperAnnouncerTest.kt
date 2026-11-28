// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.ui.accessibility

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.lang.reflect.Method
import javax.accessibility.Accessible
import javax.accessibility.AccessibleContext
import javax.swing.JLabel

class AtkWrapperAnnouncerTest {
  @BeforeEach
  fun resetWrapper() {
    WrapperWithAnnounce.calls.clear()
    WrapperWithAnnounce.result = true
  }

  @Test
  fun `the property requests the wrapper only when it names the wrapper class`() {
    assertTrue(AtkWrapperAnnouncer.isAtkWrapperRequested(ScreenReader.ATK_WRAPPER))
    assertTrue(AtkWrapperAnnouncer.isAtkWrapperRequested("com.example.Other, ${ScreenReader.ATK_WRAPPER} "))

    assertFalse(AtkWrapperAnnouncer.isAtkWrapperRequested(null))
    assertFalse(AtkWrapperAnnouncer.isAtkWrapperRequested(""))
    assertFalse(AtkWrapperAnnouncer.isAtkWrapperRequested(ScreenReader.ACCESS_BRIDGE))
    assertFalse(AtkWrapperAnnouncer.isAtkWrapperRequested(ScreenReader.ATK_WRAPPER + "Other"))
  }

  @Test
  fun `a wrapper without the announce method has no method`() {
    assertNull(findAnnounceMethod(WrapperWithoutAnnounce::class.java))
    assertNull(AtkWrapperAnnouncer.findAnnounceMethod("com.example.NoSuchWrapper", javaClass.classLoader))
  }

  @Test
  fun `an announcement goes to the wrapper with the accessible context`() {
    val method = findAnnounceMethod(WrapperWithAnnounce::class.java)!!
    val label = JLabel("source")

    assertTrue(AtkWrapperAnnouncer.announce(method, label, "polite text", false))
    assertTrue(AtkWrapperAnnouncer.announce(method, label, "assertive text", true))

    assertEquals(2, WrapperWithAnnounce.calls.size)
    val (politeCall, assertiveCall) = WrapperWithAnnounce.calls
    assertSame(label.accessibleContext, politeCall.context)
    assertEquals("polite text", politeCall.message)
    assertFalse(politeCall.assertive)
    assertEquals("assertive text", assertiveCall.message)
    assertTrue(assertiveCall.assertive)
  }

  @Test
  fun `the result of the wrapper is the result of the announcement`() {
    val method = findAnnounceMethod(WrapperWithAnnounce::class.java)!!
    WrapperWithAnnounce.result = false

    assertFalse(AtkWrapperAnnouncer.announce(method, JLabel("source"), "text", false))
    assertEquals(1, WrapperWithAnnounce.calls.size)
  }

  @Test
  fun `an accessible without a context sends nothing`() {
    val method = findAnnounceMethod(WrapperWithAnnounce::class.java)!!

    assertFalse(AtkWrapperAnnouncer.announce(method, Accessible { null }, "text", false))
    assertTrue(WrapperWithAnnounce.calls.isEmpty())
  }

  @Test
  fun `a failure of the wrapper sends nothing`() {
    val method = findAnnounceMethod(WrapperThatFails::class.java)!!

    assertFalse(AtkWrapperAnnouncer.announce(method, JLabel("source"), "text", false))
  }

  private fun findAnnounceMethod(wrapperClass: Class<*>): Method? {
    return AtkWrapperAnnouncer.findAnnounceMethod(wrapperClass.name, wrapperClass.classLoader)
  }

  class AnnounceCall(val context: AccessibleContext, val message: String, val assertive: Boolean)

  object WrapperWithAnnounce {
    val calls: MutableList<AnnounceCall> = ArrayList()
    var result: Boolean = true

    @JvmStatic
    fun announce(context: AccessibleContext, message: String, assertive: Boolean): Boolean {
      calls.add(AnnounceCall(context, message, assertive))
      return result
    }
  }

  object WrapperWithoutAnnounce

  object WrapperThatFails {
    @JvmStatic
    fun announce(context: AccessibleContext, message: String, assertive: Boolean): Boolean {
      throw IllegalStateException("The ATK bridge is not available")
    }
  }
}
