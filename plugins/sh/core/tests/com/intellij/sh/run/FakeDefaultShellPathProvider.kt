// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.openapi.application.ApplicationManager
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.path.EelPath
import com.intellij.util.system.OS
import com.intellij.util.ui.EDT
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/** An absolute path of the local environment with no file, for the shell [name]. */
internal fun fakeShellPath(name: String): String = if (OS.CURRENT == OS.Windows) "C:\\fake\\$name.exe" else "/bin/$name"

internal val FAKE_DEFAULT_SHELL: String = fakeShellPath("fake-default-shell")

/**
 * Gives the [shell], records the requested environments, and counts the calls, the calls under a read lock and the calls on the EDT.
 * Each call completes [called]. When [answer] is set, a call waits for it and ignores a cancel, as a file system call that does not return.
 */
internal class FakeDefaultShellPathProvider : ShDefaultShellPathProvider {
  @Volatile
  var shell: String = FAKE_DEFAULT_SHELL
  val calls = AtomicInteger()
  val callsUnderReadLock = AtomicInteger()
  val callsOnEdt = AtomicInteger()
  val environments = ConcurrentLinkedQueue<EelDescriptor>()
  val called = CompletableDeferred<Unit>()
  @Volatile
  var answer: CompletableDeferred<Unit>? = null

  override suspend fun getDefaultShellPath(eelDescriptor: EelDescriptor): EelPath {
    calls.incrementAndGet()
    environments.add(eelDescriptor)
    if (ApplicationManager.getApplication().isReadAccessAllowed) {
      callsUnderReadLock.incrementAndGet()
    }
    if (EDT.isCurrentThreadEdt()) {
      callsOnEdt.incrementAndGet()
    }
    called.complete(Unit)
    answer?.let { withContext(NonCancellable) { it.await() } }
    return EelPath.parse(shell, eelDescriptor)
  }
}
