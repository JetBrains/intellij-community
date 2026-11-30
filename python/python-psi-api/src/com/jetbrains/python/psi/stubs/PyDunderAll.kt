// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.stubs

import com.google.common.collect.RangeSet
import com.intellij.openapi.util.Version
import com.jetbrains.python.psi.LanguageLevel
import org.jetbrains.annotations.ApiStatus
import java.util.Collections

/**
 * The names of the `__all__` of a module, on every language level.
 * A module can add a name under a `sys.version_info` check. [gatedVersions] then holds the versions of the check, by
 * the index of the name in [names]. A name without an entry exists on every level.
 */
@ApiStatus.Internal
class PyDunderAll(val names: List<String>, val gatedVersions: Map<Int, RangeSet<Version>>) {
  @Volatile
  private var lastNamesOnLevel: Pair<LanguageLevel, List<String>>? = null

  /** Returns the names that exist on [languageLevel]. */
  fun namesOn(languageLevel: LanguageLevel): List<String> {
    if (gatedVersions.isEmpty()) return names
    lastNamesOnLevel?.let { (level, levelNames) -> if (level == languageLevel) return levelNames }
    val version = Version(languageLevel.majorVersion, languageLevel.minorVersion, 0)
    val levelNames = Collections.unmodifiableList(names.filterIndexed { index, _ -> gatedVersions[index]?.contains(version) != false })
    lastNamesOnLevel = languageLevel to levelNames
    return levelNames
  }
}
