// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ijent

import com.intellij.platform.ijent.tcp.TcpDeployInfo
import io.kotest.matchers.collections.shouldContainExactly
import org.junit.jupiter.api.Test

class IjentGrpcArgvTest {
  @Test
  fun `the log file goes to the TCP server`() {
    argv(useMultiTransport = false, logFile = IJENT_LOG_FILE_NAME).shouldContainExactly(
      "/tmp/ijent/ijent", "grpc-server", "--address=127.0.0.1", "--use-tls", "--self-delete-on-exit", "--log-file=ijent.log",
    )
  }

  @Test
  fun `no log file means no flag`() {
    argv(useMultiTransport = false, logFile = null).shouldContainExactly(
      "/tmp/ijent/ijent", "grpc-server", "--address=127.0.0.1", "--use-tls", "--self-delete-on-exit",
    )
  }

  @Test
  fun `the multi-transport server takes no log file`() {
    argv(useMultiTransport = true, logFile = IJENT_LOG_FILE_NAME).shouldContainExactly(
      "/tmp/ijent/ijent", "grpc-multi-transport-server", "--address=127.0.0.1", "--use-tls", "--self-delete-on-exit",
    )
  }

  private fun argv(useMultiTransport: Boolean, logFile: String?): List<String> =
    ijentGrpcArgv(
      remotePathToIjent = "/tmp/ijent/ijent",
      useMultiTransport = useMultiTransport,
      selfDeleteOnExit = true,
      noShutdownOnDisconnect = false,
      deployInfo = TcpDeployInfo.RandomPort("127.0.0.1"),
      useTLS = true,
      jsonOutput = false,
      logFile = logFile,
    )
}
