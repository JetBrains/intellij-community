// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.actionSystem.impl

import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ExperimentalIconRendering
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.ActionIconDescriptors
import com.intellij.openapi.actionSystem.impl.ActionMenu.Companion.shouldConvertIconToDarkVariant
import com.intellij.platform.icons.IconDescriptor
import com.intellij.platform.icons.iconDescriptor
import com.intellij.platform.icons.modifiers.IconModifier
import com.intellij.platform.icons.modifiers.forceDarkVariant
import com.intellij.platform.icons.modifiers.forceLightVariant
import com.intellij.platform.icons.swing.createSwingIcon
import com.intellij.ui.mac.MacMenuSettings
import javax.swing.Icon

/**
 * The icon of a menu item in the normal state.
 * [darkOverride] chooses the artwork of a descriptor icon, see [menuIconDarkOverride]. The legacy icons ignore it.
 */
internal fun menuIcon(presentation: Presentation, darkOverride: Boolean? = null): Icon? =
  if (ExperimentalIconRendering.isEnabled) {
    ActionIconDescriptors.effective(presentation)?.withDarkOverride(darkOverride)?.createSwingIcon()
  }
  else {
    presentation.icon
  }

/**
 * The icon of a menu item in the disabled state.
 * While the new icons pipeline is on, this is never `null` when [menuIcon] is not.
 * Callers rely on this rule, so their `getDisabledIcon` fallback never gets a bridged icon.
 * [darkOverride] chooses the artwork of a descriptor icon, see [menuIconDarkOverride]. The legacy icons ignore it.
 */
internal fun menuDisabledIcon(presentation: Presentation, darkOverride: Boolean? = null): Icon? =
  if (ExperimentalIconRendering.isEnabled) {
    ActionIconDescriptors.effective(presentation)?.let {
      ActionIconDescriptors.disabled(it.withDarkOverride(darkOverride)).createSwingIcon()
    }
  }
  else {
    presentation.disabledIcon
  }

/**
 * The icon of a menu item in the selected state.
 * [darkOverride] chooses the artwork of a descriptor icon, see [menuIconDarkOverride]. The legacy icons ignore it.
 */
internal fun menuSelectedIcon(presentation: Presentation, darkOverride: Boolean? = null): Icon? =
  if (ExperimentalIconRendering.isEnabled) {
    presentation.selectedIconDescriptor?.withDarkOverride(darkOverride)?.createSwingIcon()
  }
  else {
    presentation.selectedIcon
  }

private fun IconDescriptor.withDarkOverride(darkOverride: Boolean?): IconDescriptor =
  when (darkOverride) {
    null -> this
    true -> iconDescriptor { icon(this@withDarkOverride, IconModifier.forceDarkVariant()) }
    false -> iconDescriptor { icon(this@withDarkOverride, IconModifier.forceLightVariant()) }
  }

/**
 * The artwork that the icons of a menu item must use, whatever the theme says.
 * `true` forces the dark artwork, `false` forces the light artwork, and `null` lets the theme choose.
 *
 * The macOS system menu bar has its own darkness. [useDarkIcons] holds it.
 * A bright theme can also have a dark menu background.
 * The legacy icons get these cases through `getMenuBarIcon` and `getDarkIcon`, which do nothing for the new icons.
 */
internal fun menuIconDarkOverride(place: String, useDarkIcons: Boolean): Boolean? =
  when {
    MacMenuSettings.isSystemMenu && ActionPlaces.MAIN_MENU == place -> useDarkIcons
    shouldConvertIconToDarkVariant() -> true
    else -> null
  }

/**
 * Adds the toggled frame to the [disabled] icon of a toggled menu item.
 *
 * Only the new icons pipeline needs this. There, [menuDisabledIcon] builds the icon from the descriptor, so it has no frame.
 * The legacy fallback `getDisabledIcon(icon)` runs on the framed icon, so it keeps the frame.
 * With the pipeline off, this function returns [disabled] as it is.
 */
internal fun framedDisabledIcon(disabled: Icon?, isToggled: Boolean): Icon? =
  if (disabled != null && isToggled && ExperimentalIconRendering.isEnabled) PoppedIcon(disabled, 16, 16) else disabled
