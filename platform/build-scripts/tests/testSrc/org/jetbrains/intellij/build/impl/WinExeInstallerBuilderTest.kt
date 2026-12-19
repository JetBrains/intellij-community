// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.intellij.build.OsFamily
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText

class WinExeInstallerBuilderTest {
  @Test
  fun `unix uninstaller sign script retries after 503 and cleans signed dir and log files`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    val nsiConfDir = Files.createDirectories(tempDir.resolve("nsi-conf"))
    val countFile = tempDir.resolve("attempt-count.txt")
    val fakeClient = writeExecutableScript(
      file = tempDir.resolve("fake-codesign-client.sh"),
      content = """
        #!/bin/sh
        set -eu
        count=0
        if [ -f "$countFile" ]; then
          count=${'$'}(cat "$countFile")
        fi
        count=${'$'}((count + 1))
        printf '%s' "${'$'}count" > "$countFile"
        signed_dir=""
        prev=""
        for arg in "${'$'}@"; do
          if [ "${'$'}prev" = "-signed-files-dir" ]; then
            signed_dir="${'$'}arg"
          fi
          prev="${'$'}arg"
        done
        if [ "${'$'}count" -eq 1 ]; then
          printf 'stale' > "${'$'}signed_dir/stale.bin"
          printf 'POST https://codesign.labs.jb.gg/login: 503 Service Unavailable\n' >&2
          exit 1
        fi
        if [ -e "${'$'}signed_dir/stale.bin" ]; then
          printf 'stale file was not cleaned\n' >&2
          exit 9
        fi
        printf 'signed-uninstaller' > "${'$'}signed_dir/Uninstall.exe"
      """.trimIndent() + "\n",
    )
    val uninstallerCopy = tempDir.resolve("published/Uninstall.exe")
    Files.createDirectories(uninstallerCopy.parent)
    val targetFile = tempDir.resolve("input-uninstall.exe")
    targetFile.writeText("unsigned-uninstaller")

    val script = writeExecutableScript(
      file = nsiConfDir.resolve("sign-tool.cmd"),
      content = renderUninstallerSignScript(
        os = OsFamily.LINUX,
        nsiConfDir = nsiConfDir,
        toolFile = fakeClient,
        uninstallerCopy = uninstallerCopy,
        signOptions = linkedMapOf("jsign_replace" to "true"),
        retryDelaysSecs = intArrayOf(0, 0, 0),
      ),
    )

    val result = runShellScript(script, targetFile)
    assertThat(result.exitCode).describedAs("stderr: %s", result.stderr).isEqualTo(0)
    assertThat(countFile.readText()).isEqualTo("2")
    assertThat(targetFile.readText()).isEqualTo("signed-uninstaller")
    assertThat(uninstallerCopy.readText()).isEqualTo("signed-uninstaller")
    assertThat(nsiConfDir.listDirectoryEntries("sign-uninstaller.*.log")).isEmpty()
  }

  @Test
  fun `unix uninstaller sign script fails fast on 401 and preserves exit code`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    val nsiConfDir = Files.createDirectories(tempDir.resolve("nsi-conf"))
    val countFile = tempDir.resolve("attempt-count.txt")
    val fakeClient = writeExecutableScript(
      file = tempDir.resolve("fake-codesign-client.sh"),
      content = """
        #!/bin/sh
        set -eu
        count=0
        if [ -f "$countFile" ]; then
          count=${'$'}(cat "$countFile")
        fi
        count=${'$'}((count + 1))
        printf '%s' "${'$'}count" > "$countFile"
        printf 'POST https://codesign.labs.jb.gg/login: 401 Unauthorized\n' >&2
        exit 3
      """.trimIndent() + "\n",
    )
    val uninstallerCopy = tempDir.resolve("Uninstall-copy.exe")
    val targetFile = tempDir.resolve("input-uninstall.exe")
    targetFile.writeText("unsigned-uninstaller")

    val script = writeExecutableScript(
      file = nsiConfDir.resolve("sign-tool.cmd"),
      content = renderUninstallerSignScript(
        os = OsFamily.LINUX,
        nsiConfDir = nsiConfDir,
        toolFile = fakeClient,
        uninstallerCopy = uninstallerCopy,
        retryDelaysSecs = intArrayOf(0, 0, 0),
      ),
    )

    val result = runShellScript(script, targetFile)
    assertThat(result.exitCode).isEqualTo(3)
    assertThat(countFile.readText()).isEqualTo("1")
    assertThat(result.stderr).contains("401 Unauthorized")
    assertThat(uninstallerCopy.exists()).isFalse()
    assertThat(nsiConfDir.listDirectoryEntries("sign-uninstaller.*.log")).isEmpty()
  }

  @Test
  fun `unix uninstaller sign script exhausts four attempts on persistent 502`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    val nsiConfDir = Files.createDirectories(tempDir.resolve("nsi-conf"))
    val countFile = tempDir.resolve("attempt-count.txt")
    val fakeClient = writeExecutableScript(
      file = tempDir.resolve("fake-codesign-client.sh"),
      content = """
        #!/bin/sh
        set -eu
        count=0
        if [ -f "$countFile" ]; then
          count=${'$'}(cat "$countFile")
        fi
        count=${'$'}((count + 1))
        printf '%s' "${'$'}count" > "$countFile"
        printf '502 Bad Gateway\n' >&2
        exit 7
      """.trimIndent() + "\n",
    )
    val uninstallerCopy = tempDir.resolve("Uninstall-copy.exe")
    val targetFile = tempDir.resolve("input-uninstall.exe")
    targetFile.writeText("unsigned-uninstaller")

    val script = writeExecutableScript(
      file = nsiConfDir.resolve("sign-tool.cmd"),
      content = renderUninstallerSignScript(
        os = OsFamily.LINUX,
        nsiConfDir = nsiConfDir,
        toolFile = fakeClient,
        uninstallerCopy = uninstallerCopy,
        retryDelaysSecs = intArrayOf(0, 0, 0),
      ),
    )

    val result = runShellScript(script, targetFile)
    assertThat(result.exitCode).isEqualTo(7)
    assertThat(countFile.readText()).isEqualTo("4")
    assertThat(result.stderr).contains("502 Bad Gateway")
    assertThat(nsiConfDir.listDirectoryEntries("sign-uninstaller.*.log")).isEmpty()
  }

  @Test
  fun `unix uninstaller sign script safely quotes special characters and runs under dash`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    val nsiConfDir = Files.createDirectories(tempDir.resolve("dir with 'quote' and \$var"))
    val fakeClient = writeExecutableScript(
      file = tempDir.resolve("client 'name'.sh"),
      content = """
        #!/bin/sh
        set -eu
        signed_dir=""
        prev=""
        for arg in "${'$'}@"; do
          if [ "${'$'}prev" = "-signed-files-dir" ]; then
            signed_dir="${'$'}arg"
          fi
          prev="${'$'}arg"
        done
        printf 'signed-special' > "${'$'}signed_dir/Uninstall.exe"
      """.trimIndent() + "\n",
    )
    val uninstallerCopy = tempDir.resolve("copy 'out' \$1.exe")
    val targetFile = tempDir.resolve("target 'in'.exe")
    targetFile.writeText("unsigned")

    val script = writeExecutableScript(
      file = nsiConfDir.resolve("sign-tool.cmd"),
      content = renderUninstallerSignScript(
        os = OsFamily.LINUX,
        nsiConfDir = nsiConfDir,
        toolFile = fakeClient,
        uninstallerCopy = uninstallerCopy,
        signOptions = linkedMapOf("jsign_replace" to "true"),
        retryDelaysSecs = intArrayOf(0, 0, 0),
      ),
    )

    val shell = if (Files.isExecutable(Path.of("/bin/dash"))) "/bin/dash" else "/bin/sh"
    val result = runProcessCapturing(listOf(shell, script.toString(), targetFile.toString()))
    assertThat(result.exitCode).describedAs("stderr: %s", result.stderr).isEqualTo(0)
    assertThat(targetFile.readText()).isEqualTo("signed-special")
    assertThat(uninstallerCopy.readText()).isEqualTo("signed-special")
  }

  @Test
  fun `unix transient ERE matches transient failures and rejects non-transient errors`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    val transientSamples = listOf(
      "POST https://codesign.labs.jb.gg/login: 502 Bad Gateway",
      "HTTP/1.1 503 Service Unavailable",
      "status: 504",
      "statusCode=500",
      "returned 429",
      "<title>502 Bad Gateway</title>",
      "read tcp 10.0.0.1:12345->10.0.0.2:443: connection reset by peer",
      "dial tcp: connection refused",
      "unexpected EOF",
      "net/http: TLS handshake timeout",
      "context deadline exceeded (Client.Timeout exceeded while awaiting headers)",
      "write: broken pipe",
      "Temporary failure in name resolution",
      "read tcp 10.0.0.1:12345->10.0.0.2:443: EOF",
      "request timeout while signing",
    )
    val nonTransientSamples = listOf(
      "400 Bad Request",
      "401 Unauthorized",
      "403 Forbidden",
      "404 Not Found",
      "flag provided but not defined: -timeout",
      "cannot find timeout.exe",
      "my_timeout option invalid",
      "pid 5023 exited with code 1",
    )
    val logFile = tempDir.resolve("sample.log")
    for (sample in transientSamples) {
      logFile.writeText(sample)
      val result = runProcessCapturing(listOf("grep", "-Eiq", "-e", UNIX_TRANSIENT_CODESIGN_ERE, "--", logFile.toString()))
      assertThat(result.exitCode).describedAs("Expected transient match for: %s", sample).isEqualTo(0)
    }
    for (sample in nonTransientSamples) {
      logFile.writeText(sample)
      val result = runProcessCapturing(listOf("grep", "-Eiq", "-e", UNIX_TRANSIENT_CODESIGN_ERE, "--", logFile.toString()))
      assertThat(result.exitCode).describedAs("Expected non-transient rejection for: %s", sample).isEqualTo(1)
    }
  }

  @Test
  fun `windows uninstaller sign script renders four-attempt retry loop with ping backoff`() {
    val script = renderUninstallerSignScript(
      os = OsFamily.WINDOWS,
      nsiConfDir = Path.of("C:\\work\\nsi-conf"),
      toolFile = Path.of("C:\\tools\\codesign-client.exe"),
      uninstallerCopy = Path.of("C:\\out\\Uninstall.exe"),
      signOptions = linkedMapOf("jsign_replace" to "true"),
    )
    assertThat(script).contains("\r\n")
    assertThat(script)
      .contains("@ECHO OFF\r\n")
      .contains("SETLOCAL\r\n")
      .contains("MOVE /Y \"%~1\" \"C:\\work\\nsi-conf\\Uninstall.exe\"\r\n")
      .contains("IF EXIST \"C:\\work\\nsi-conf\\_signed\" RD /S /Q \"C:\\work\\nsi-conf\\_signed\"\r\n")
      .contains("MKDIR \"C:\\work\\nsi-conf\\_signed\"\r\n")
      .contains("\"C:\\tools\\codesign-client.exe\" -extensions jsign_replace=true -denoted-content-type application/x-exe -signed-files-dir \"C:\\work\\nsi-conf\\_signed\" \"C:\\work\\nsi-conf\\Uninstall.exe\"\r\n")
      .contains("SET SIGN_EXIT=%ERRORLEVEL%\r\n")
      .contains("IF %SIGN_EXIT% EQU 0 GOTO SIGN_OK\r\n")
      .contains("IF %ATTEMPT% GEQ 4 EXIT /B %SIGN_EXIT%\r\n")
      .contains("IF %ATTEMPT% EQU 1 SET WAIT_PINGS=3\r\n")
      .contains("IF %ATTEMPT% EQU 2 SET WAIT_PINGS=6\r\n")
      .contains("IF %ATTEMPT% EQU 3 SET WAIT_PINGS=11\r\n")
      .contains("IF %WAIT_PINGS% GTR 0 ping -n %WAIT_PINGS% 127.0.0.1 >nul\r\n")
      .contains("COPY /B /Y \"C:\\work\\nsi-conf\\_signed\\Uninstall.exe\" \"C:\\out\\Uninstall.exe\"\r\n")
      .contains("MOVE /Y \"C:\\work\\nsi-conf\\_signed\\Uninstall.exe\" \"%~1\"\r\n")
      .doesNotContain("timeout /t")
  }

  private fun writeExecutableScript(file: Path, content: String): Path {
    file.writeText(content)
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"))
    return file
  }

  private data class ProcessResult(
    @JvmField val exitCode: Int,
    @JvmField val stdout: String,
    @JvmField val stderr: String,
  )

  private fun runShellScript(script: Path, targetFile: Path): ProcessResult {
    return runProcessCapturing(listOf(script.toString(), targetFile.toString()))
  }

  private fun runProcessCapturing(command: List<String>): ProcessResult {
    val process = ProcessBuilder(command).start()
    val stdout = process.inputStream.bufferedReader().readText()
    val stderr = process.errorStream.bufferedReader().readText()
    assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue()
    return ProcessResult(exitCode = process.exitValue(), stdout = stdout, stderr = stderr)
  }
}
