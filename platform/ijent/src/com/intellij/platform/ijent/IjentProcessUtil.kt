// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("IjentProcessUtil")

package com.intellij.platform.ijent

import com.intellij.platform.ijent.tcp.TcpDeployInfo
import com.intellij.platform.util.annotations.VisibleToClasses

/**
 * The name of the log file that `grpc-server --log-file` creates in the working directory of IJent, which is the directory of its binary.
 * Resolve it against the parent of the remote binary path to read the file.
 */
const val IJENT_LOG_FILE_NAME: String = "ijent.log"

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
): List<String> =
  getIjentGrpcArgv(
    remotePathToIjent = remotePathToIjent,
    selfDeleteOnExit = selfDeleteOnExit,
    noShutdownOnDisconnect = noShutdownOnDisconnect,
    deployInfo = deployInfo,
    useTLS = useTLS,
    jsonOutput = jsonOutput,
    logFile = null,
  )

/**
 * The same as the other [getIjentGrpcArgv], plus [logFile]. No default values: a new parameter with a default value
 * would change the JVM signatures of the existing overload (see `platform/eel/docs/internal/api-compatibility.md`).
 *
 * If [logFile] is not null, IJent writes its log to stderr until it answers the first RPC of an authenticated client,
 * and to this file after that. A relative path is resolved against the working directory of IJent. The path goes into
 * the launch line unquoted, so it must not need shell quoting.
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
  selfDeleteOnExit: Boolean,
  noShutdownOnDisconnect: Boolean,
  deployInfo: TcpDeployInfo?,
  useTLS: Boolean,
  jsonOutput: Boolean,
  logFile: String?,
): List<String> =
  ijentGrpcArgv(
    remotePathToIjent = remotePathToIjent,
    useMultiTransport = IjentRegistry.getInstance().isEnabled("ijent.multiple.connections.mode"),
    selfDeleteOnExit = selfDeleteOnExit,
    noShutdownOnDisconnect = noShutdownOnDisconnect,
    deployInfo = deployInfo,
    useTLS = useTLS,
    jsonOutput = jsonOutput,
    logFile = logFile,
  )

/** The pure part of [getIjentGrpcArgv]: the multi-transport server takes no `--no-shutdown-on-disconnect` and no `--log-file`. */
internal fun ijentGrpcArgv(
  remotePathToIjent: String,
  useMultiTransport: Boolean,
  selfDeleteOnExit: Boolean,
  noShutdownOnDisconnect: Boolean,
  deployInfo: TcpDeployInfo?,
  useTLS: Boolean,
  jsonOutput: Boolean,
  logFile: String?,
): List<String> =
  listOfNotNull(
    remotePathToIjent,
    if (useMultiTransport) "grpc-multi-transport-server" else "grpc-server",
    if (deployInfo != null) "--address=${deployInfo.host}" else null,
    if (deployInfo != null && deployInfo is TcpDeployInfo.FixedPort) "--port=${deployInfo.port}" else null,
    if (useTLS) "--use-tls" else null,
    if (selfDeleteOnExit) "--self-delete-on-exit" else null,
    if (!useMultiTransport && noShutdownOnDisconnect) "--no-shutdown-on-disconnect" else null,
    if (jsonOutput) "--json-output" else null,
    if (!useMultiTransport && logFile != null) "--log-file=$logFile" else null,
  )
