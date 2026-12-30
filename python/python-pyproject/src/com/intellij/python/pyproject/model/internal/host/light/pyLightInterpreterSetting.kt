// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host.light

import com.intellij.platform.settings.v2.SettingsContextFilters
import com.intellij.platform.settings.v2.SettingsKey
import com.intellij.platform.settings.v2.SettingsKeyPromoter
import com.intellij.platform.settings.v2.StringSerializer
import com.intellij.platform.settings.v2.listOf
import com.intellij.platform.settings.v2.mapOf
import com.intellij.platform.settings.v2.nullable
import com.intellij.python.sdk.backend.PyInterpreterLibraryName

/**
 * The interpreters of the Python projects, by the directory of each project, see [LightDirectories]. A value is the text
 * of the [PyInterpreterLibraryName]. A directory without a value inherits the value of its parent directory.
 *
 * One value of the project holds them all, because light mode has no layer for the settings of a directory.
 */
internal val PY_LIGHT_INTERPRETERS: SettingsKey<Map<String, String>?> =
  SettingsKey("python.interpreters", default = null, serializer = StringSerializer.mapOf().nullable(),
              contextFilter = SettingsContextFilters.PROJECT_ONLY)

/** The directories marked as source roots, relative to the project directory. */
internal val PY_LIGHT_SOURCE_ROOTS: SettingsKey<List<String>> =
  SettingsKey("python.sourceRoots", default = emptyList(), serializer = StringSerializer.listOf(),
              contextFilter = SettingsContextFilters.PROJECT_ONLY)

/** Registers the keys of the light host, so the settings registry knows them before the first write. */
internal class PyLightKeyPromoter : SettingsKeyPromoter {
  override fun promote(register: (SettingsKey<*>) -> Unit) {
    register(PY_LIGHT_INTERPRETERS)
    register(PY_LIGHT_SETTINGS)
    register(PY_LIGHT_SOURCE_ROOTS)
  }
}
