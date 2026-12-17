// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps late writes out of a freeze folder.
 *
 * The processing of a freeze thread dump can end after the freeze is recorded, when the recording stopped waiting for it.
 * By then the folder is moved or deleted, and a late write would create the old folder again, with a duration marker
 * that the next start takes for an unfinished freeze.
 *
 * Once [close] returns, [writeIfOpen] runs nothing; a write that has already started ends before [close] returns.
 */
internal class FreezeFolderWrites {
  private val mutex = Mutex()
  private var closed = false

  /** Runs [write] unless the folder is closed; returns whether it ran. */
  suspend fun writeIfOpen(write: suspend () -> Unit): Boolean {
    return mutex.withLock {
      if (closed) {
        false
      }
      else {
        write()
        true
      }
    }
  }

  /** Waits for a running write and lets no further write start. */
  suspend fun close() {
    mutex.withLock {
      closed = true
    }
  }
}
