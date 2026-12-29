// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.path.EelPathException
import com.intellij.platform.eel.provider.equalsMayBeUsingMachine
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.utils.Path
import org.jetbrains.annotations.ApiStatus
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * Parses [raw], a path that the user typed or chose, on [eel]. A path of [eel] in the IDE form (`\\wsl.localhost\Ubuntu\home`)
 * stays as it is. Any other string is a path on [eel], so `/home` of a WSL eel gives `\\wsl.localhost\Ubuntu\home` also
 * on a Windows host. Returns `null` when [raw] is no path in either form, such as a relative path on a remote eel.
 */
@ApiStatus.Internal
fun parsePathOnEel(raw: String, eel: EelDescriptor): Path? {
  val idePath = try {
    Path.of(raw)
  }
  catch (_: InvalidPathException) {
    null
  }
  if (idePath != null && idePath.getEelDescriptor().equalsMayBeUsingMachine(eel)) {
    return idePath
  }
  return try {
    Path(raw, eel)
  }
  catch (_: InvalidPathException) {
    null
  }
  catch (_: EelPathException) {
    null
  }
}
