// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal.settings.impl

import com.intellij.openapi.project.Project
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.path.EelPathException
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.util.annotations.paths.NioPath
import com.intellij.platform.util.annotations.paths.OsPath

/**
 * Converts [localPath], a path local to the environment of the project, to the absolute path of that environment.
 * The migrations from the backend state use it.
 */
@Throws(EelPathException::class)
internal fun Project.getRemoteCurrentDirectory(localPath: @OsPath String): @NioPath String {
  val eelPath = EelPath.parse(localPath, getEelDescriptor())
  return eelPath.asNioPath().toString()
}
