// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel.provider.utils

import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.fs.createTemporaryFile
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import org.jetbrains.annotations.ApiStatus
import java.io.IOException
import java.nio.file.Path

/**
 * Blocking adapters of [com.intellij.platform.eel.fs.EelFileSystemApi] for a caller that cannot suspend.
 */
@ApiStatus.Experimental
object EelFileSystemApiBlocking {
  /**
   * Creates a temporary file in the environment of [eelApi]. The Eel process of that environment can read the file.
   */
  @JvmStatic
  @Throws(IOException::class)
  @RequiresBackgroundThread(generateAssertion = false)
  fun createTemporaryFile(eelApi: EelApi, prefix: String, suffix: String, deleteOnExit: Boolean): Path {
    return runBlockingMaybeCancellable {
      eelApi.fs.createTemporaryFile()
        .prefix(prefix)
        .suffix(suffix)
        .deleteOnExit(deleteOnExit)
        .getOrThrowFileSystemException()
        .asNioPath()
    }
  }
}
