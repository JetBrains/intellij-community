// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.RequiredElement
import com.intellij.platform.ide.core.customization.ProjectLifecycleUiCustomization
import com.intellij.util.xmlb.annotations.Attribute
import org.jetbrains.annotations.ApiStatus

/**
 * A product gives the value of the setting "Open project in" while the user chose none.
 * Without a registration, the value is [GeneralSettings.OPEN_PROJECT_ASK].
 *
 * The user can change the setting, and the choice of the user wins.
 * [ProjectLifecycleUiCustomization.alwaysOpenProjectInNewWindow] wins over this value.
 * A product registers one value. The first registration wins.
 */
@ApiStatus.Internal
class OpenProjectWindowDefaultBean {
  enum class Window(@JvmField internal val setting: Int) {
    ASK(GeneralSettings.OPEN_PROJECT_ASK),
    NEW_WINDOW(GeneralSettings.OPEN_PROJECT_NEW_WINDOW),
    SAME_WINDOW(GeneralSettings.OPEN_PROJECT_SAME_WINDOW),
  }

  @Attribute("window")
  @RequiredElement
  @JvmField
  var window: Window = Window.ASK

  companion object {
    @JvmField
    val EP_NAME: ExtensionPointName<OpenProjectWindowDefaultBean> = ExtensionPointName("com.intellij.openProjectWindowDefault")

    /** The value of [GeneralSettings.confirmOpenNewProject] that a product gives, or `null` when no product gives one. */
    internal fun find(): Int? = EP_NAME.findFirstSafe { true }?.window?.setting
  }
}
