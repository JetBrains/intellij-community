// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyrefly

import com.intellij.openapi.util.NlsSafe
import com.intellij.python.pyproject.PY_PROJECT_TOML
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.tuweni.toml.Toml
import org.apache.tuweni.toml.TomlTable
import org.jetbrains.annotations.ApiStatus
import java.io.IOException
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * A configuration file of Pyrefly on disk.
 *
 * @property path the file
 * @property baseline the baseline file that it sets, if any
 * @property choosesInterpreter whether it tells Pyrefly which Python interpreter to use, or to use none
 * @property parseError why the file cannot be read, or `null`. The other properties are then not reliable.
 */
@ApiStatus.Internal
class PyreflyConfigFile(
  val path: Path,
  val baseline: Path? = null,
  val choosesInterpreter: Boolean = false,
  val parseError: @NlsSafe String? = null,
) {
  val directory: Path get() = path.parent
}

/**
 * The configuration that `pyrefly check` uses when it starts in [directory], or `null` when there is none.
 *
 * Pyrefly takes the nearest one in [directory] or above it. A `pyproject.toml` counts only with a `[tool.pyrefly]`
 * table, so a nested Python project without that table shares the configuration of the directory above it.
 */
@ApiStatus.Internal
suspend fun findPyreflyConfig(directory: Path): PyreflyConfigFile? = withContext(Dispatchers.IO) {
  generateSequence(directory) { it.parent }.firstNotNullOfOrNull(::pyreflyConfigIn)
}

private fun pyreflyConfigIn(directory: Path): PyreflyConfigFile? {
  val ownFile = PYREFLY_TOML_NAMES.map(directory::resolve).firstOrNull { it.isRegularFile() }
  val file = ownFile ?: directory.resolve(PY_PROJECT_TOML).takeIf { it.isRegularFile() } ?: return null
  val toml = try {
    Toml.parse(file.readText())
  }
  catch (e: IOException) {
    return PyreflyConfigFile(file, parseError = e.toString())
  }
  val settings = if (ownFile != null) toml else toml.get("tool.pyrefly") as? TomlTable
  // Pyrefly stops at a file that it cannot parse and says why, so the search stops there too.
  val parseError = toml.errors().firstOrNull()?.toString()
  if (settings == null) return parseError?.let { PyreflyConfigFile(file, parseError = it) }
  return PyreflyConfigFile(
    path = file,
    baseline = (settings.get("baseline") as? String)?.let { resolveOrNull(directory, it) },
    choosesInterpreter = INTERPRETER_KEYS.any { settings.get(it) != null } || settings.get("skip-interpreter-query") == true,
    parseError = parseError,
  )
}

private fun resolveOrNull(directory: Path, path: String): Path? = try {
  directory.resolve(path).normalize()
}
catch (_: InvalidPathException) {
  null
}

/** The file names that hold only the configuration of Pyrefly. The first one wins, and both win over `pyproject.toml`. */
private val PYREFLY_TOML_NAMES = listOf("pyrefly.toml", ".pyrefly.toml")

private val INTERPRETER_KEYS = listOf("python-interpreter-path", "python-interpreter", "conda-environment", "fallback-python-interpreter-name")
