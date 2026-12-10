// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.debugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import java.lang.reflect.Modifier

class PlatformSupportClassesNameTest {
  @Test
  fun testApplicationDebugSupportMethodExists() {
    val clazz = Class.forName("com.intellij.ide.debug.ApplicationStateDebugSupport")
    assertNotNull(clazz.getMethod("getApplicationState"))
  }

  @Test
  fun testApplicationStateFields() {
    val clazz = Class.forName("com.intellij.ide.debug.ApplicationDebugState")
    val fields = clazz.declaredFields.joinToString("\n") { "${it.type} ${it.name}" }
    assertEquals("""
      boolean readActionAllowed
      boolean writeActionAllowed
    """.trimIndent(), fields)
  }

  @Test
  fun testCancellationMethodExists() {
    val clazz = Class.forName("com.intellij.openapi.progress.Cancellation")
    assertNotNull(clazz.getDeclaredMethod("initThreadNonCancellableState"))
  }

  @Test
  fun testCancellationStatusFields() {
    val clazz = Class.forName("com.intellij.openapi.progress.Cancellation\$DebugNonCancellableState")
    val fields = clazz.declaredFields
      .filter { (it.modifiers and Modifier.STATIC) == 0 }
      .joinToString("\n") { "${it.type} ${it.name}" }
    assertEquals("""
      boolean inNonCancelableSection
    """.trimIndent(), fields)
  }

  @Test
  fun testImageDebugUtilMethodsExist() {
    val clazz = Class.forName(IMAGE_DEBUG_SUPPORT_FQN)
    assertNotNull(clazz.getDeclaredMethod(IMAGE_TO_BYTES_METHOD, java.awt.Image::class.java))
    assertNotNull(clazz.getDeclaredMethod(ICON_TO_BYTES_METHOD, javax.swing.Icon::class.java))
    assertNotNull(clazz.getDeclaredMethod(ICON_TO_BYTES_PREVIEW_METHOD, javax.swing.Icon::class.java, Int::class.javaPrimitiveType))
  }
}
