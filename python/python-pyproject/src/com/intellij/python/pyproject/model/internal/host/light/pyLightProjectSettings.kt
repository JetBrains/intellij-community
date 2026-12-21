// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host.light

import com.intellij.platform.settings.v2.SettingsContextKind
import com.intellij.platform.settings.v2.SettingsKey
import com.intellij.platform.settings.v2.StringSerializer
import com.intellij.platform.settings.v2.mapOf
import com.intellij.platform.settings.v2.nullable
import com.intellij.util.xmlb.SkipDefaultsSerializationFilter
import com.intellij.util.xmlb.XmlSerializer
import com.jetbrains.python.project.PyProjectSettingsKey
import org.jdom.Element

/**
 * The settings of the Python project in a directory, see [PyProjectSettingsKey]. Each option of a state has the name
 * `<key id>.<option name>`, so one value holds the states of all the keys. The value holds only the options that differ
 * from the default state of their key, as the `.iml` file of a module does. A project without such an option has no
 * value. [LightHost] reads it at the directory context of each project and writes it there. A directory without a value
 * inherits the value of its parent directory.
 */
internal val PY_LIGHT_SETTINGS: SettingsKey<Map<String, String>?> =
  SettingsKey("python.pyproject.settings", default = null, serializer = StringSerializer.mapOf().nullable(),
              contextFilter = { it.kind == SettingsContextKind.FILE })

/** The state of [key] in [options], or `null` when [options] hold no option of [key]. */
internal fun <S : Any> stateOf(key: PyProjectSettingsKey<S>, options: Map<String, String>): S? {
  val prefix = "${key.id}."
  val element = Element("state")
  for ((name, value) in options) {
    if (!name.startsWith(prefix)) continue
    element.addContent(Element("option").setAttribute("name", name.removePrefix(prefix)).setAttribute("value", value))
  }
  if (element.children.isEmpty()) return null
  return key.newState().also { XmlSerializer.deserializeInto(it, element) }
}

/**
 * [options] with the options of [key] replaced by the options of [state] that differ from the default state of [key].
 * A state equal to the default state leaves no option of [key].
 */
internal fun <S : Any> withOptions(options: Map<String, String>, key: PyProjectSettingsKey<S>, state: S): Map<String, String> {
  val prefix = "${key.id}."
  val element = XmlSerializer.serialize(state, SkipDefaultsSerializationFilter(key.newState()))
  val written = element.getChildren("option").mapNotNull { option ->
    val name = option.getAttributeValue("name") ?: return@mapNotNull null
    val value = option.getAttributeValue("value") ?: return@mapNotNull null
    prefix + name to value
  }
  return options.filterKeys { !it.startsWith(prefix) } + written
}
