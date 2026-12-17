// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.hatch.sdk.configuration

import com.intellij.python.hatch.HATCH_TOML
import com.intellij.python.pyproject.safeGet
import com.jetbrains.python.project.PyProject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.tuweni.toml.Toml
import org.apache.tuweni.toml.TomlTable
import java.io.IOException
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/**
 * The directories that the files of this project give to Hatch environments, each with the name of its environment: the
 * `path` of an environment in `[tool.hatch.envs]` of the `pyproject.toml` or in `[envs]` of the `hatch.toml`, resolved
 * against the project directory.
 */
internal suspend fun PyProject.configuredHatchEnvs(): Map<Path, String> {
  val envTables = listOfNotNull(
    pyProjectHatchTable()?.safeGet<TomlTable>("envs", unquotedDottedKey = false)?.successOrNull,
    hatchTomlEnvs(),
  )
  return buildMap {
    for (envs in envTables) {
      for (name in envs.keySet()) {
        val env = listOf(name).takeIf { envs.isTable(it) }?.let { envs.getTable(it) } ?: continue
        val dir = env.pathOrNull()?.let { resolveInProject(it) } ?: continue
        put(dir, name)
      }
    }
  }
}

private fun TomlTable.pathOrNull(): String? = if (isString(listOf("path"))) getString(listOf("path")) else null

private fun PyProject.resolveInProject(path: String): Path? =
  try {
    baseDir.resolve(path).normalize()
  }
  catch (_: InvalidPathException) {
    null
  }

/** The `[envs]` table of the `hatch.toml` of this project, or `null` when the file or the table is not there. */
private suspend fun PyProject.hatchTomlEnvs(): TomlTable? = withContext(Dispatchers.IO) {
  val hatchToml = baseDir.resolve(HATCH_TOML)
  if (!hatchToml.isRegularFile()) return@withContext null
  try {
    Toml.parse(hatchToml).takeIf { it.isTable("envs") }?.getTable("envs")
  }
  catch (_: IOException) {
    null
  }
}
