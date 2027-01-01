// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.util.Disposer
import com.intellij.platform.settings.v2.BooleanSerializer
import com.intellij.platform.settings.v2.FloatSerializer
import com.intellij.platform.settings.v2.KeyLocality
import com.intellij.platform.settings.v2.Serializer
import com.intellij.platform.settings.v2.SettingsContext
import com.intellij.platform.settings.v2.SettingsContextFilters
import com.intellij.platform.settings.v2.SettingsKey
import com.intellij.platform.settings.v2.SettingsKeyPromoter
import com.intellij.platform.settings.v2.StringSerializer
import com.intellij.platform.settings.v2.enumSerializer
import com.intellij.platform.settings.v2.getValue
import com.intellij.platform.settings.v2.nullable
import com.intellij.util.disposeOnCompletion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Holds the settings keys of the UI settings that [NotRoamableUiSettings] stores. Each key resolves only at the
 * application context. The fonts, the antialiasing and the scales depend on the display and the fonts of one machine,
 * so their keys are environmental. Only [SINGLE_STRIPE] is shareable.
 *
 * The default of each key reads the current value of the [NotRoamableUiSettings] component, so a key with no stored
 * value reads the component. The IDE reads these keys very early at startup, before the migration. The component is a
 * copy of the keys: [UISettingsKeysScope] copies each change of a key into it. Only [UISettings] and
 * [NotRoamableUiSettingsImport] use the keys. The other code reads and writes the settings through [UISettings].
 */
internal object UISettingsKeys {
  /** Maps each key to the function that writes its current value into the component. [uiKey] fills it. */
  private val componentCopies = HashMap<SettingsKey<*>, (NotRoamableUiSettings) -> Unit>()

  /**
   * Holds the antialiasing of the text in the IDE. Without the component, the default is subpixel when the machine
   * supports it.
   */
  val IDE_ANTIALIASING: SettingsKey<AntialiasingType> =
    uiKey("ui.ideAntialiasing", enumSerializer(), NotRoamableUiSettings::ideAAType,
          { component, value -> component.ideAAType = value }) {
      if (AntialiasingType.canUseSubpixelAAForIDE()) AntialiasingType.SUBPIXEL else AntialiasingType.GREYSCALE
    }

  /**
   * Holds the antialiasing of the text in the editor. Without the component, the default is subpixel when the machine
   * supports it.
   */
  val EDITOR_ANTIALIASING: SettingsKey<AntialiasingType> =
    uiKey("ui.editorAntialiasing", enumSerializer(), NotRoamableUiSettings::editorAAType,
          { component, value -> component.editorAAType = value }) {
      if (AntialiasingType.canUseSubpixelAAForEditor()) AntialiasingType.SUBPIXEL else AntialiasingType.GREYSCALE
    }

  /** Holds the name of the custom font of the IDE, or `null` for the system font. */
  val CUSTOM_FONT_FACE: SettingsKey<String?> =
    uiKey("ui.customFont.face", StringSerializer.nullable(), { it.state.fontFace },
          { component, value -> component.fontFace = value }) { null }

  /**
   * Holds the size of the custom font of the IDE. [UISettings] reads a size of `0` or less as the default font size.
   * The component holds `0` only when it has no stored state.
   */
  val CUSTOM_FONT_SIZE: SettingsKey<Float> =
    uiKey("ui.customFont.size", FloatSerializer, NotRoamableUiSettings::fontSize, { component, value -> component.fontSize = value }) { 0f }

  /** Tells whether the IDE uses the custom font of [CUSTOM_FONT_FACE] and [CUSTOM_FONT_SIZE]. */
  val CUSTOM_FONT_ENABLED: SettingsKey<Boolean> =
    uiKey("ui.customFont.enabled", BooleanSerializer, NotRoamableUiSettings::overrideLafFonts,
          { component, value -> component.overrideLafFonts = value }) { false }

  /** Holds the scale of the IDE, where `1` is the normal size. */
  val IDE_SCALE: SettingsKey<Float> =
    uiKey("ui.ideScale", FloatSerializer, NotRoamableUiSettings::ideScale, { component, value -> component.ideScale = value }) { 1f }

  /**
   * Holds the scale of the IDE in the presentation mode. A scale of the component of `0` or less reads as the default
   * scale of the presentation mode. The component holds such a scale only before [UISettings] loads its state.
   */
  val PRESENTATION_MODE_IDE_SCALE: SettingsKey<Float> =
    uiKey("ui.presentationModeIdeScale", FloatSerializer,
          { component -> component.presentationModeIdeScale.takeIf { it > 0 } ?: UISettingsUtils.defaultScale(isPresentation = true) },
          { component, value -> component.presentationModeIdeScale = value }) {
      UISettingsUtils.defaultScale(isPresentation = true)
    }

  /** Tells whether the tool windows show their buttons in one stripe. */
  val SINGLE_STRIPE: SettingsKey<Boolean> =
    uiKey("toolWindows.singleStripe", BooleanSerializer, NotRoamableUiSettings::experimentalSingleStripe,
          { component, value -> component.experimentalSingleStripe = value }, KeyLocality.SHAREABLE) { false }

  /** Lists every key of this object. [UISettingsKeysPromoter] registers each one. */
  val ALL_KEYS: List<SettingsKey<*>> = listOf(
    IDE_ANTIALIASING,
    EDITOR_ANTIALIASING,
    CUSTOM_FONT_FACE,
    CUSTOM_FONT_SIZE,
    CUSTOM_FONT_ENABLED,
    IDE_SCALE,
    PRESENTATION_MODE_IDE_SCALE,
    SINGLE_STRIPE,
  )

  /**
   * Writes the current value of [key] at the application context into [component].
   *
   * @throws IllegalArgumentException when [key] is not a key of this object
   */
  fun copyToComponent(key: SettingsKey<*>, component: NotRoamableUiSettings) {
    val copy = requireNotNull(componentCopies[key]) { "'${key.name}' is not a key of the UI settings" }
    copy(component)
  }

  /**
   * Creates the service of these keys, unless it exists. From its creation the service copies each change of these
   * keys into the [NotRoamableUiSettings] component. Then it calls [UISettings.fireUISettingsChanged] on the EDT, so each
   * [UISettingsListener] sees the change also in the component. Changes that come close together fire one event.
   */
  internal fun ensureServiceCreated() {
    service<UISettingsKeysScope>()
  }

  /**
   * Creates an application key whose default is the value of the [NotRoamableUiSettings] component, and registers
   * [writeComponent] for [copyToComponent].
   *
   * @param readComponent returns the value of the setting from the component
   * @param writeComponent writes a value of the setting into the component
   * @param fallback returns the default when the component is not available, for example before the application starts
   *   or after it is disposed
   */
  private fun <T> uiKey(
    name: String,
    serializer: Serializer<T>,
    readComponent: (NotRoamableUiSettings) -> T,
    writeComponent: (NotRoamableUiSettings, T) -> Unit,
    locality: KeyLocality = KeyLocality.ENVIRONMENTAL,
    fallback: () -> T,
  ): SettingsKey<T> {
    val key = SettingsKey(name = name,
                          serializer = serializer,
                          locality = locality,
                          contextFilter = SettingsContextFilters.APP_ONLY,
                          defaultFactory = {
                            val application = ApplicationManager.getApplication()?.takeUnless { it.isDisposed }
                            val component = application?.serviceOrNull<NotRoamableUiSettings>()
                            if (component == null) fallback() else readComponent(component)
                          })
    componentCopies[key] = { component -> writeComponent(component, key.getValue()) }
    return key
  }
}

/**
 * Holds the coroutine scope of the reaction to the changes of [UISettingsKeys], and of the calls of the value listeners
 * of [UISettings].
 */
@Service
internal class UISettingsKeysScope(val coroutineScope: CoroutineScope) {
  init {
    val keyChanges = Channel<Unit>(Channel.CONFLATED)
    // Any modality, because a modal dialog such as Settings can write a key.
    coroutineScope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      for (change in keyChanges) {
        UISettings.getInstance().fireUISettingsChanged()
      }
    }
    val component = service<NotRoamableUiSettings>()
    val listenersDisposable = Disposer.newDisposable("UISettingsKeysScope listeners")
    for (key in UISettingsKeys.ALL_KEYS) {
      key.addListener(listenersDisposable, SettingsContext.app()) { _, _ ->
        // IJPL-262873 removes this copy into the component.
        UISettingsKeys.copyToComponent(key, component)
        keyChanges.trySend(Unit)
      }
    }
    // During the shutdown, the scope can be complete already, and then this call disposes the listeners at once.
    // So it must follow their registration.
    listenersDisposable.disposeOnCompletion(coroutineScope)
  }
}

/**
 * Registers the keys of [UISettingsKeys], so a write of them is not a missing promotion.
 * Registered as a `settings.v2.keyPromoter` in `intellij.platform.editor.ui.xml`.
 */
internal class UISettingsKeysPromoter : SettingsKeyPromoter {
  override fun promote(register: (SettingsKey<*>) -> Unit) {
    UISettingsKeys.ALL_KEYS.forEach(register)
  }
}
