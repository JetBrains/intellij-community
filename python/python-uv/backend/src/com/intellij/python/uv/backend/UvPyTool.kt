// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.uv.backend

import com.intellij.python.pytools.backend.PyExecutable
import com.intellij.python.pytools.backend.PackageManagerPyTool
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.pytools.backend.PyToolManager
import com.intellij.python.pytools.backend.pyExecutable
import com.jetbrains.python.packaging.PyPackageName
import org.jetbrains.annotations.ApiStatus

/** The `uvx` executable (uv's tool runner, `uv tool run`), installed alongside `uv`. */
@ApiStatus.Internal
const val UVX_EXECUTABLE: String = "uvx"

/**
 * [uv](https://docs.astral.sh/uv/) — an extremely fast Python package and project manager written in
 * Rust by Astral. It resolves and installs dependencies, creates and manages virtual environments,
 * installs and switches Python versions, builds and publishes packages, and installs standalone
 * command-line tools into isolated environments (`uv tool install`). It aims to replace pip, pipx,
 * pip-tools, virtualenv, and pyenv with a single fast tool.
 */
@ApiStatus.Internal
class UvPyTool : PackageManagerPyTool {
  override val packageName: PyPackageName = PyPackageName.from("uv")

  /** uv ships `uvx` (its tool runner) alongside `uv`, so it participates in the same custom-path/detection cache. */
  override val executables: List<PyExecutable> get() = listOf(this, pyExecutable(UVX_EXECUTABLE))

  /** Installs uv with its own installer script, so that uv can update itself. See [UvPyToolManager]. */
  override val manager: PyToolManager? get() = super.manager?.let { UvPyToolManager(fallback = it) }

  @Suppress("CompanionObjectInExtension")
  companion object {
    fun getInstance(): UvPyTool = PyTool.EP_NAME.findExtensionOrFail(UvPyTool::class.java)
  }
}
