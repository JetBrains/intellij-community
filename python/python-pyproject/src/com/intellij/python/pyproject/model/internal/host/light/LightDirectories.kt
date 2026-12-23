// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host.light

import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/**
 * Names the directories under [baseDir] in the settings of the light host. A name is the path relative to [baseDir], so
 * a moved project keeps its settings. The name of [baseDir] is `.`.
 */
internal class LightDirectories(private val baseDir: Path) {
  /** The name of [dir], or `null` for a directory outside [baseDir]. */
  fun nameOf(dir: Path): String? =
    if (dir.startsWith(baseDir)) baseDir.relativize(dir).invariantSeparatorsPathString.ifEmpty { "." } else null

  /** The value of [dir] in [values], or the value of the nearest parent directory that has one. */
  fun <V : Any> valueOf(values: Map<String, V>, dir: Path): V? =
    generateSequence(dir) { it.parent }.takeWhile { it.startsWith(baseDir) }.firstNotNullOfOrNull { values[nameOf(it)] }

  /** [values] with [value] at [dir], or without a value there for `null`. It gives `null` when nothing is left. */
  fun <V : Any> withValue(values: Map<String, V>?, dir: Path, value: V?): Map<String, V>? {
    val name = requireNotNull(nameOf(dir)) { "$dir is outside $baseDir" }
    val others = values.orEmpty() - name
    return (if (value == null) others else others + (name to value)).ifEmpty { null }
  }
}
