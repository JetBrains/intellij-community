// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("IjentProcessUtil")

package com.intellij.platform.ijent

import com.intellij.platform.ijent.tcp.TcpDeployInfo
import com.intellij.platform.util.annotations.VisibleToClasses

/**
 * If [selfDeleteOnExit] is true, IJent tries to delete itself AND its parent directory during/after it has exited.
 */
@VisibleToClasses(
  "com.intellij.platform.eel.tcp.LocalhostTcpEelMachine",
  "com.intellij.platform.ijent.community.ui.actions.IjentLocalVerificationAction",
  "com.intellij.platform.ijent.functional.GrpcCachingWireContractTest",
  "com.intellij.platform.ijent.functional.IjentParentWatchTest",
  "com.intellij.platform.ijent.functional.TcpLocalBootstrapTest",
  "com.intellij.platform.ijent.testFramework.functional.fixture.IjentLocalFixture",
  "com.intellij.platform.ijent.testFramework.functional.fixture.IjentPosixTcpLocalFixture",
  "com.intellij.platform.ijent.testFramework.functional.fixture.IjentWindowsTcpLocalFixture",
  "com.intellij.rd.eel.backend.IjentDeployRemoteApiImpl",
)
fun getIjentGrpcArgv(
  remotePathToIjent: String,
  selfDeleteOnExit: Boolean = false,
  noShutdownOnDisconnect: Boolean = false,
  deployInfo: TcpDeployInfo? = null,
  useTLS: Boolean = false,
  jsonOutput: Boolean = false,
): List<String> {
  val useMultiTransport = IjentRegistry.getInstance().isEnabled("ijent.multiple.connections.mode")
  return listOfNotNull(
    remotePathToIjent,
    if (useMultiTransport) "grpc-multi-transport-server" else "grpc-server",
    if (deployInfo != null) "--address=${deployInfo.host}" else null,
    if (deployInfo != null && deployInfo is TcpDeployInfo.FixedPort) "--port=${deployInfo.port}" else null,
    if (useTLS) "--use-tls" else null,
    if (selfDeleteOnExit) "--self-delete-on-exit" else null,
    if (!useMultiTransport && noShutdownOnDisconnect) "--no-shutdown-on-disconnect" else null,
    if (jsonOutput) "--json-output" else null,
  )
}