package com.intellij.python.pyproject.model.internal

import com.intellij.openapi.module.Module
import com.intellij.python.pytools.common.FusId
import com.jetbrains.python.venvReader.Directory


sealed interface SuggestedSdk {
  /**
   * Part of workspace with [parentModule] as a root
   */
  class SameAs internal constructor(val parentModule: Module, val accordingTo: FusId) : SuggestedSdk

  /**
   * Standalone module. When possible, use one of [preferTools] to configure it.
   * Module's toml file is in [moduleDir]
   */
  class PyProjectIndependent internal constructor(val preferTools: Set<FusId>, val moduleDir: Directory) : SuggestedSdk
}


/**
 * Suggests how to configure SDK for a certain module.
 * `null` means this module is not `pyproject.toml` based
 */
suspend fun Module.suggestSdk(): SuggestedSdk? = suggestSdkImpl(this)


