// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.uv.backend

import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.pytools.backend.PyToolProbeCache
import com.intellij.python.requirements.parser.PyRequirementParser
import com.intellij.python.sdk.backend.resolveExecutable
import com.intellij.platform.eel.provider.toEelApi
import com.jetbrains.python.sdk.add.v2.FileSystemWithEel
import com.jetbrains.python.sdk.add.v2.eelDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.tuweni.toml.Toml
import org.jetbrains.annotations.ApiStatus
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText

/** The file of the uv settings of a project. In one directory, it wins over `[tool.uv]` of `pyproject.toml`. */
private const val UV_TOML: String = "uv.toml"

/** The key of the uv version that a project asks for. */
private const val REQUIRED_VERSION: String = "required-version"

/**
 * The uv of a project does not meet the `required-version` [constraint] of the project: uv refuses to run there.
 * [installed] is the version of uv. [updateTarget] is the version that an update of uv reaches, when that version
 * meets [constraint]. It is `null` when no update helps: the project asks for an older uv, the newest uv still does
 * not meet [constraint], or the manager of uv does not say which version an update reaches.
 */
@ApiStatus.Internal
data class UnmetUvVersion(val constraint: String, val installed: String, val updateTarget: String?)

/**
 * How the uv of [fileSystem] fails the `required-version` of the project at [baseDir], see [UnmetUvVersion]. `null`
 * when uv meets it, when the project asks for no version, when the constraint does not parse, or when the version of
 * uv is not known.
 *
 * The answer comes from the settings of the project and from the versions that the manager of uv reports, not from
 * the text of an error of uv.
 */
@ApiStatus.Internal
suspend fun unmetRequiredUvVersion(fileSystem: FileSystemWithEel, baseDir: Path): UnmetUvVersion? {
  val constraint = requiredUvVersion(baseDir) ?: return null
  val tool = UvPyTool.getInstance()
  val uv = fileSystem.resolveExecutable(tool)?.path ?: return null
  val descriptor = fileSystem.eelDescriptor
  val probes = PyToolProbeCache.getInstance()
  val installed = probes.version(descriptor, tool, uv)?.value ?: return null
  if (meetsRequiredUvVersion(constraint, installed) != false) return null
  // An update reaches only the file that the manager installed. A uv at another path keeps its version.
  val latest = probes.listing(descriptor.toEelApi())[tool]?.takeIf { it.path.normalize() == uv.normalize() }?.latestVersion
  return UnmetUvVersion(constraint, installed, latest?.takeIf { meetsRequiredUvVersion(constraint, it) == true })
}

/**
 * The `required-version` of uv for the project at [baseDir], or `null`. uv reads it from `uv.toml`, which wins, or from
 * `[tool.uv]` of `pyproject.toml`. Only [baseDir] is read: a setting of a parent directory or of the user `uv.toml` is
 * not.
 */
@ApiStatus.Internal
suspend fun requiredUvVersion(baseDir: Path): String? = withContext(Dispatchers.IO) {
  tomlString(baseDir.resolve(UV_TOML), REQUIRED_VERSION)
  ?: tomlString(baseDir.resolve(PY_PROJECT_TOML), "tool.uv.$REQUIRED_VERSION")
}

/**
 * Whether the uv [version] meets the PEP 440 [constraint], such as `>=0.13.4`. `null` when [constraint] does not
 * parse.
 */
@ApiStatus.Internal
fun meetsRequiredUvVersion(constraint: String, version: String): Boolean? {
  val requirement = PyRequirementParser.fromLine("uv$constraint")?.takeIf { it.name == "uv" } ?: return null
  val specs = requirement.versionSpecs.takeIf { it.isNotEmpty() } ?: return null
  return specs.all { it.matches(version) }
}

/** The string at the dotted [key] of the TOML [file], or `null` when the file or the string is not there. */
private fun tomlString(file: Path, key: String): String? {
  if (!file.exists()) return null
  val text = try {
    file.readText()
  }
  catch (_: IOException) {
    return null
  }
  return Toml.parse(text).get(key) as? String
}
