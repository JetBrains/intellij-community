// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Checks how the build scripts run `archive-signer` and `notary-client`. The tests of each tool are beside it. */
class MacArchiveToolsTest {
  @Test
  fun `the credentials of Apple have one line for each variable`() {
    val environment = mapOf(
      "APPLE_ISSUER_ID" to "issuer",
      "APPLE_KEY_ID" to "key",
      "APPLE_PRIVATE_KEY" to "-----BEGIN PRIVATE KEY-----\nabc\r\ndef\n-----END PRIVATE KEY-----\n",
    )
    assertThat(formatNotaryCredentials(environment::get)).isEqualTo(
      "APPLE_ISSUER_ID=issuer\nAPPLE_KEY_ID=key\nAPPLE_PRIVATE_KEY=-----BEGIN PRIVATE KEY-----abcdef-----END PRIVATE KEY-----\n"
    )
    assertThatThrownBy { formatNotaryCredentials((environment + ("APPLE_KEY_ID" to " "))::get) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining("APPLE_KEY_ID")
  }

  @Test
  fun `the notarization passes a private credentials file and deletes it`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    val tool = writeTool(
      tempDir,
      """
      file="${'$'}{1#--credentials=}"
      cp "${'$'}file" "$tempDir/content"
      ls -l "${'$'}file" | cut -c1-10 > "$tempDir/mode"
      """,
    )
    val sit = tempDir.resolve("ide.sit")
    val log = tempDir.resolve("notarize.log")

    notarizeWithNotaryClient(tool = tool, file = sit, logFile = log, credentials = "APPLE_KEY_ID=key\n")

    val arguments = tempDir.resolve("args").readLines()
    assertThat(arguments.drop(1)).containsExactly("--log=$log", "$sit")
    assertThat(tempDir.resolve("content").readText()).isEqualTo("APPLE_KEY_ID=key\n")
    assertThat(tempDir.resolve("mode").readText().trim()).isEqualTo("-rw-------")
    assertThat(Path.of(arguments.first().removePrefix("--credentials="))).doesNotExist()
  }

  @Test
  fun `a refusal of Apple fails the build with the error of the tool`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    val tool = writeTool(tempDir, "echo 'ERROR: Apple refused the file' >&2; exit 1")
    assertThatThrownBy {
      notarizeWithNotaryClient(tool = tool, file = tempDir.resolve("ide.sit"), logFile = tempDir.resolve("log"), credentials = "APPLE_PRIVATE_KEY=secret\n")
    }.hasMessageContaining("Apple refused the file").hasMessageNotContaining("secret")
    assertThat(Path.of(tempDir.resolve("args").readLines().first().removePrefix("--credentials="))).doesNotExist()
  }

  @Test
  fun `the signing options become arguments of the tool`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    signMacArchiveWithArchiveSigner(
      tool = writeTool(tempDir, ""),
      client = Path.of("client"),
      credentials = Path.of("credentials"),
      archive = Path.of("mac.zip"),
      out = Path.of("ide.sit"),
      options = linkedMapOf(
        "mac_codesign_options" to "runtime",
        "mac_codesign_entitlements" to "entitlements.xml",
        "contentType" to "application/x-mac-app-zip",
      ),
    )
    assertThat(tempDir.resolve("args").readLines()).containsExactly(
      "--client=client",
      "--credentials=credentials",
      "--extension=mac_codesign_options=runtime",
      "--file-extension=mac_codesign_entitlements=entitlements.xml",
      "--content-type=application/x-mac-app-zip",
      "--out=ide.sit",
      "mac.zip",
    )
  }

  private fun writeTool(directory: Path, body: String): Path {
    val tool = directory.resolve("tool.sh")
    tool.writeText("#!/bin/sh\nprintf '%s\\n' \"$@\" > '$directory/args'\n${body.trimIndent()}\n")
    Files.setPosixFilePermissions(tool, PosixFilePermissions.fromString("rwxr-xr-x"))
    return tool
  }
}
