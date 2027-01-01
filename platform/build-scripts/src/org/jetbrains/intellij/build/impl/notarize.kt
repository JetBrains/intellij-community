// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions.Companion.MAC_NOTARIZE_STEP
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.executeStep
import org.jetbrains.intellij.build.io.runProcess
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.name
import kotlin.time.Duration.Companion.hours

/** The signing client retries a transient failure and waits up to 30 minutes for the service at each attempt. */
private val SIGN_TIMEOUT = 4.hours

/** `notary-client` waits up to five hours for Apple, after the upload. */
private val NOTARIZE_TIMEOUT = 6.hours

/** The artifact with the log of Apple about [sitFile]. The function creates its directory. */
internal fun getNotarizationLogFile(sitFile: Path, context: BuildContext): Path {
  return Files.createDirectories(context.paths.artifactDir.resolve("macos-logs")).resolve("notarize-${sitFile.name}.log")
}

/**
 * Publishes [file] for the TeamCity build that waits for Apple, `MacOsNotarizationBuild` of `.teamcity`. It runs
 * `notary-client wait` on each `.json` file of this directory. The name of a submission is the name of its `.sit` file with `.json`.
 */
internal fun publishForNotarizationBuild(file: Path, name: String, context: BuildContext) {
  val target = Files.createDirectories(context.paths.artifactDir.resolve("macos-notarization")).resolve(name)
  Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING)
  context.notifyArtifactBuilt(target)
}

/**
 * Sends [sitFile] to Apple and waits for the decision. Bazel only sends its archives, see `ide_mac_sit` of
 * `community/build/ide_mac_archive_rules.bzl`.
 */
internal fun notarize(sitFile: Path, context: BuildContext) {
  context.executeStep(spanBuilder("Notarizing .sit via Notary REST API").setAttribute("sitFile", "$sitFile"), MAC_NOTARIZE_STEP) {
    val logFile = getNotarizationLogFile(sitFile, context)
    try {
      notarizeWithNotaryClient(
        tool = NativeBinaryDownloader.getDistTool(context, "notary-client"),
        file = sitFile,
        logFile = logFile,
        credentials = formatNotaryCredentials(System::getenv),
      )
    }
    finally {
      // the tool writes the log of a refused archive too
      if (Files.exists(logFile)) {
        context.messages.info("Notarization logs:\n${Files.readString(logFile)}")
        context.notifyArtifactBuilt(logFile)
      }
    }
  }
}

internal fun notarizeWithNotaryClient(tool: Path, file: Path, logFile: Path, credentials: String) {
  withCredentialsFile(credentials) { credentialsFile ->
    runProcess(args = listOf("$tool", "--credentials=$credentialsFile", "--log=$logFile", "$file"), timeout = NOTARIZE_TIMEOUT)
  }
}

/** The credentials file of `notary-client`: one line for each environment variable. The private key can have line breaks. */
internal fun formatNotaryCredentials(getenv: (String) -> String?): String {
  return listOf("APPLE_ISSUER_ID", "APPLE_KEY_ID", "APPLE_PRIVATE_KEY").joinToString(separator = "") { name ->
    val value = getenv(name)?.lines()?.joinToString(separator = "") { it.trim() }
    require(!value.isNullOrEmpty()) { "The environment variable $name is not set, and the notarization needs it" }
    "$name=$value\n"
  }
}

/**
 * Signs the macOS [archive] with the published `archive-signer` [tool] and writes the signed archive to [out].
 * [options] are the ones of [macSigningOptions]. [client] is `codesign-client`, and [credentials] is its credentials file.
 */
@ApiStatus.Internal
fun signMacArchiveWithArchiveSigner(tool: Path, client: Path, credentials: Path, archive: Path, out: Path, options: Map<String, String>) {
  val arguments = mutableListOf("$tool", "--client=$client", "--credentials=$credentials")
  for ((name, value) in options) {
    arguments.add(when (name) {
      "contentType" -> "--content-type=$value"
      "mac_codesign_entitlements" -> "--file-extension=$name=$value"
      else -> "--extension=$name=$value"
    })
  }
  arguments.add("--out=$out")
  arguments.add("$archive")
  runProcess(args = arguments, timeout = SIGN_TIMEOUT)
}

/** Runs [task] with a file that holds [content] and that only the current user can read, and deletes the file. */
@ApiStatus.Internal
fun <T> withCredentialsFile(content: String, task: (Path) -> T): T {
  // on POSIX, the JDK gives a temporary file the mode rw-------
  val file = Files.createTempFile("credentials-", "")
  try {
    Files.writeString(file, content)
    return task(file)
  }
  finally {
    Files.deleteIfExists(file)
  }
}
