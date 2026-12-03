// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.status.dev

import com.intellij.openapi.util.NlsSafe
import java.nio.file.Path

/**
 * The git branch, the commit, the checkout and the build time of a dev build.
 *
 * [commit] is `null` if the branch has no commit yet.
 */
internal class DevBuildInfo(
  @NlsSafe val branch: String,
  @NlsSafe val commit: String?,
  val checkout: Path,
  val buildTimeMillis: Long,
)

/**
 * The installed IDE that started the dev build.
 *
 * [envVarBaseName] is the prefix of the environment variables that the IDE reads, for example `IDEA` for `IDEA_VM_OPTIONS`.
 */
internal data class ParentIde(val launcher: Path, val envVarBaseName: String?)
