// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.ui

import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.scale.JBUIScale
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

/**
 * Checks that the setters of [UISettings] store their values in the keys of `UISettingsKeys`, that the getters read
 * them back, and that the [NotRoamableUiSettings] component follows the keys.
 */
@TestApplication
class UISettingsFacadeTest {
  private val settings: UISettings
    get() = UISettings.getInstance()

  @BeforeEach
  @AfterEach
  fun dropStoredSettings(): Unit = timeoutRunBlocking(60.seconds) {
    dropStoredUISettings()
  }

  @Test
  fun `the antialiasing setters store the keys and the getters read them`(): Unit = timeoutRunBlocking(60.seconds) {
    settings.ideAAType = AntialiasingType.OFF
    settings.editorAAType = AntialiasingType.OFF

    assertUISettingsKeyStores(UISettingsKeyIdentities.IDE_ANTIALIASING, AntialiasingType.OFF)
    assertUISettingsKeyStores(UISettingsKeyIdentities.EDITOR_ANTIALIASING, AntialiasingType.OFF)
    assertEquals(AntialiasingType.OFF, settings.ideAAType)
    assertEquals(AntialiasingType.OFF, settings.editorAAType)
  }

  @Test
  fun `the custom font setters store the keys and the getters read them`(): Unit = timeoutRunBlocking(60.seconds) {
    settings.overrideLafFonts = true
    settings.fontFace = "Dialog"
    settings.fontSize2D = 15.25f

    assertUISettingsKeyStores(UISettingsKeyIdentities.CUSTOM_FONT_ENABLED, true)
    assertUISettingsKeyStores(UISettingsKeyIdentities.CUSTOM_FONT_FACE, "Dialog")
    assertUISettingsKeyStores(UISettingsKeyIdentities.CUSTOM_FONT_SIZE, 15.25f)
    assertEquals(true, settings.overrideLafFonts)
    assertEquals("Dialog", settings.fontFace)
    assertEquals(15.25f, settings.fontSize2D)
    assertEquals(15, settings.fontSize)

    settings.fontSize = 17

    assertUISettingsKeyStores(UISettingsKeyIdentities.CUSTOM_FONT_SIZE, 17f)
  }

  @Test
  fun `a custom font size of zero or less reads as the default font size`(): Unit = timeoutRunBlocking(60.seconds) {
    assertEquals(UISettings.getDefFontSize(), settings.fontSize2D, "the default of the key")

    settings.fontSize2D = -3f

    assertUISettingsKeyStores(UISettingsKeyIdentities.CUSTOM_FONT_SIZE, -3f)
    assertEquals(UISettings.getDefFontSize(), settings.fontSize2D)
  }

  @Test
  fun `no custom font face reads as the system font`() {
    assertEquals(JBUIScale.getSystemFontDataIfInitialized()?.first, settings.fontFace)
  }

  @Test
  fun `the scale setters store the keys and the getters read them`(): Unit = timeoutRunBlocking(60.seconds) {
    settings.ideScale = 1.25f
    settings.presentationModeIdeScale = 2.5f

    assertUISettingsKeyStores(UISettingsKeyIdentities.IDE_SCALE, 1.25f)
    assertUISettingsKeyStores(UISettingsKeyIdentities.PRESENTATION_MODE_IDE_SCALE, 2.5f)
    assertEquals(1.25f, settings.ideScale)
    assertEquals(2.5f, settings.presentationModeIdeScale)
    assertEquals(1.25f, settings.currentIdeScale)
  }

  @Test
  fun `a presentation mode scale of zero or less in the component reads as the default scale of the presentation mode`() {
    val component = NotRoamableUiSettings.getInstance()
    val scaleBeforeTest = component.presentationModeIdeScale
    component.presentationModeIdeScale = 0f
    try {
      assertEquals(UISettingsUtils.defaultScale(isPresentation = true), settings.presentationModeIdeScale)
    }
    finally {
      component.presentationModeIdeScale = scaleBeforeTest
    }
  }

  @Test
  fun `an IDE scale of zero or less reads as the default font size`(): Unit = timeoutRunBlocking(60.seconds) {
    settings.ideScale = 0f

    assertUISettingsKeyStores(UISettingsKeyIdentities.IDE_SCALE, 0f)
    assertEquals(UISettings.getDefFontSize(), settings.ideScale)
  }

  @Test
  fun `a write over a stored scale reads back after it applies`(): Unit = timeoutRunBlocking(60.seconds) {
    settings.ideScale = 1.25f
    assertUISettingsKeyStores(UISettingsKeyIdentities.IDE_SCALE, 1.25f)

    settings.ideScale = 1.5f

    assertUISettingsKeyStores(UISettingsKeyIdentities.IDE_SCALE, 1.5f)
    assertEquals(1.5f, settings.ideScale)
  }

  @Test
  fun `the current scale writes the key of the mode`(): Unit = timeoutRunBlocking(60.seconds) {
    val presentationModeBeforeTest = settings.presentationMode
    try {
      settings.currentIdeScale = 1.5f
      assertUISettingsKeyStores(UISettingsKeyIdentities.IDE_SCALE, 1.5f)

      settings.presentationMode = true
      settings.currentIdeScale = 3f
      assertUISettingsKeyStores(UISettingsKeyIdentities.PRESENTATION_MODE_IDE_SCALE, 3f)
      assertEquals(listOf(1.5f), storedUISettingsValues(UISettingsKeyIdentities.IDE_SCALE))
    }
    finally {
      settings.presentationMode = presentationModeBeforeTest
    }
  }

  @Test
  fun `a temporary scale is the current scale and stores nothing`(): Unit = timeoutRunBlocking(60.seconds) {
    settings.runWithIdeScale(3f) {
      assertEquals(3f, settings.currentIdeScale)
    }
    assertEquals(emptyList<Float>(), storedUISettingsValues(UISettingsKeyIdentities.IDE_SCALE))
    assertEquals(1f, settings.currentIdeScale)
  }

  @Test
  fun `two quick setter calls end with the last value in the key and in the component`(): Unit = timeoutRunBlocking(60.seconds) {
    val scaleBeforeCalls = settings.ideScale

    settings.ideScale = 1.5f
    settings.ideScale = scaleBeforeCalls

    // The second write is checked at its turn, when the key reads the scale of the first write, so it stores its scale.
    assertUISettingsKeyStores(UISettingsKeyIdentities.IDE_SCALE, scaleBeforeCalls)
    assertEquals(scaleBeforeCalls, settings.ideScale)
    assertEquals(scaleBeforeCalls, NotRoamableUiSettings.getInstance().ideScale)
  }

  @Test
  fun `a quick return of the current scale ends with the scale before the calls`(): Unit = timeoutRunBlocking(60.seconds) {
    val scaleBeforeCalls = settings.currentIdeScale

    settings.currentIdeScale = 1.5f
    // The getter reads the scale before the calls here, and the setter must not take it for the current scale.
    settings.currentIdeScale = scaleBeforeCalls

    assertUISettingsKeyStores(UISettingsKeyIdentities.IDE_SCALE, scaleBeforeCalls)
    assertEquals(scaleBeforeCalls, settings.currentIdeScale)
  }

  @Test
  fun `a setter of the value that the key already reads stores nothing`(): Unit = timeoutRunBlocking(60.seconds) {
    settings.ideScale = settings.ideScale
    settings.overrideLafFonts = settings.overrideLafFonts

    awaitQueuedUISettingsWrites()
    assertEquals(emptyList<Any?>(), storedUISettingsValues(UISettingsKeyIdentities.IDE_SCALE))
    assertEquals(emptyList<Any?>(), storedUISettingsValues(UISettingsKeyIdentities.CUSTOM_FONT_ENABLED))
  }

  @Test
  fun `an instance over a given component reads the component and not the keys`(): Unit = timeoutRunBlocking(60.seconds) {
    settings.ideAAType = AntialiasingType.OFF
    settings.fontSize2D = 21f
    assertUISettingsKeyStores(UISettingsKeyIdentities.IDE_ANTIALIASING, AntialiasingType.OFF)
    assertUISettingsKeyStores(UISettingsKeyIdentities.CUSTOM_FONT_SIZE, 21f)
    val component = NotRoamableUiSettings()

    val instance = UISettings(component)
    assertEquals(component.ideAAType, instance.ideAAType)
    assertEquals(component.fontSize, instance.fontSize2D)
  }

  @Test
  fun `a setter stores the key and the component follows`(): Unit = timeoutRunBlocking(60.seconds) {
    settings.ideScale = 1.5f
    settings.fontFace = "Dialog"

    assertUISettingsKeyStores(UISettingsKeyIdentities.IDE_SCALE, 1.5f)
    assertUISettingsKeyStores(UISettingsKeyIdentities.CUSTOM_FONT_FACE, "Dialog")
    val component = NotRoamableUiSettings.getInstance()
    assertEquals(1.5f, component.ideScale)
    assertEquals("Dialog", component.state.fontFace)
  }

  @Test
  fun `an instance over a given component writes only the component`(): Unit = timeoutRunBlocking(60.seconds) {
    val component = NotRoamableUiSettings()

    UISettings(component).ideScale = 1.5f

    assertEquals(1.5f, component.ideScale)
    awaitQueuedUISettingsWrites()
    assertEquals(emptyList<Any?>(), storedUISettingsValues(UISettingsKeyIdentities.IDE_SCALE))
  }
}
