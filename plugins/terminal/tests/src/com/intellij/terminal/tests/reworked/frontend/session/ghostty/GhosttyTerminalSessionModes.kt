// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.session.ghostty

import com.intellij.terminal.tests.reworked.util.LoopbackTtyConnector
import org.assertj.core.api.Assertions.assertThat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Feeds [sequences] to the emulator and waits until they are applied, using a DSR
 * query as a barrier: its reply is produced only after the whole chunk is parsed.
 */
internal fun applyModes(connector: LoopbackTtyConnector, sequences: String) {
  val applied = CountDownLatch(1)
  connector.responseHandler = { applied.countDown() }
  try {
    connector.feed(sequences + csi("6n"))
    assertThat(applied.await(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS))
      .describedAs("the emulator never processed the injected sequences")
      .isTrue()
  }
  finally {
    connector.responseHandler = null
  }
}
