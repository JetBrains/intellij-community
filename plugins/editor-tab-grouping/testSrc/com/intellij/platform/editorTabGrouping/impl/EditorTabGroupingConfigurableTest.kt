// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.openapi.application.EDT
import com.intellij.openapi.ui.DialogPanel
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.dsl.builder.components.SegmentedButtonComponent
import com.intellij.util.PlatformUtils
import com.intellij.util.ui.UIUtil
import javax.swing.JCheckBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class EditorTabGroupingConfigurableTest {
  @Test
  fun `the Light toggle applies and resets the existing grouping preference`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val settings = EditorTabGroupingSettings.getInstance()
      val saved = settings.state
      val configurable = EditorTabGroupingConfigurable()
      val prefix = System.setProperty(PlatformUtils.PLATFORM_PREFIX_KEY, PlatformUtils.UNIFIED_IDE_PREFIX)
      try {
        settings.loadState(EditorTabGroupingSettings.State())
        val panel = configurable.createComponent() as DialogPanel
        val enabled = checkNotNull(UIUtil.findComponentOfType(panel, JCheckBox::class.java))
        @Suppress("UNCHECKED_CAST")
        val toggle = UIUtil.findComponentOfType(panel, SegmentedButtonComponent::class.java) as SegmentedButtonComponent<Boolean>
        assertEquals(true, toggle.selectedItem)
        enabled.isSelected = false
        assertFalse(toggle.isEnabled)
        enabled.isSelected = true
        assertTrue(toggle.isEnabled)

        toggle.selectedItem = false
        assertTrue(configurable.isModified)
        assertTrue(settings.groupByProject)
        configurable.reset()
        assertEquals(true, toggle.selectedItem)
        toggle.selectedItem = false
        panel.apply()
        assertFalse(settings.groupByProject)
        assertFalse(configurable.isModified)
      }
      finally {
        configurable.disposeUIResources()
        settings.loadState(saved)
        if (prefix == null) System.clearProperty(PlatformUtils.PLATFORM_PREFIX_KEY)
        else System.setProperty(PlatformUtils.PLATFORM_PREFIX_KEY, prefix)
      }
    }
  }
}
