// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host.light

import com.intellij.platform.settings.v2.SettingsContextKind
import com.intellij.platform.settings.v2.SettingsKey
import com.intellij.platform.settings.v2.SettingsKeyPromoter
import com.intellij.python.sdk.backend.PyInterpreterLibraryName

/**
 * The interpreter of the Python project in a directory, as the text of its [PyInterpreterLibraryName]. [LightHost]
 * reads it at the directory context of each project and writes it there. A directory without a value inherits the
 * value of its parent directory.
 */
internal val PY_LIGHT_INTERPRETER: SettingsKey<String?> =
  SettingsKey("python.interpreter", contextFilter = { it.kind == SettingsContextKind.FILE })

/** Registers the keys of the light host, so the settings registry knows them before the first write. */
internal class PyLightKeyPromoter : SettingsKeyPromoter {
  override fun promote(register: (SettingsKey<*>) -> Unit) {
    register(PY_LIGHT_INTERPRETER)
    register(PY_LIGHT_SETTINGS)
  }
}
