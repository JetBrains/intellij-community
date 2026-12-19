// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.intellij.build.BuildPaths
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.ideaCommunityClassFileRules
import org.jetbrains.intellij.build.impl.plugins.buildKeymapPlugins
import org.jetbrains.intellij.build.impl.plugins.chunkBlockMapArguments
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * The tests of `dist-installer check-class-files` run the shared cases of `community/build/class-file-rules/testdata/cases.json`.
 * These tests check only what the build scripts do before they start the tool.
 */
class DistInstallerChecksTest {
  @Test
  fun `a relative rule file is refused`(@TempDir root: Path) {
    assertThatThrownBy { checkClassFiles(tool = root.resolve("no-tool"), ruleFiles = listOf(Path.of("mnt")), root = root) }
      .isInstanceOf(ClassFileCheckError::class.java)
      .hasMessage("the rule file mnt is not an absolute path")
  }

  @Test
  fun `the IDEA Community rules are absolute paths below a home outside the working directory`(@TempDir home: Path) {
    val files = ideaCommunityClassFileRules(home)
    assertThat(files).containsExactly(
      home.resolve("build/class-file-rules/platform.json"),
      home.resolve("build/class-file-rules/idea-community.json"),
    )
    assertThat(Path.of("").toAbsolutePath()).isNotEqualTo(home)
  }

  @Test
  fun `a rule file reads into the rules`(@TempDir directory: Path) {
    val file = directory.resolve("rules.json")
    file.writeText("""{"versions": {"": "25", "lib/rt.jar": "1.8"}, "forbiddenSubPaths": ["license"]}""")

    val rules = ClassFileRules.read(file)
    assertThat(rules.versions).containsOnlyKeys("", "lib/rt.jar")
    assertThat(rules.forbiddenSubPaths).containsExactly("license")
  }

  @Test
  fun `a passing JSON report decodes as passed`() {
    val outcome = parseDistInstallerOutcome(
      command = "check-class-files",
      exitCode = 0,
      stdout = """{"ok":true,"command":"check-class-files","problems":[],"futureField":1}""",
      stderr = "",
    )
    assertThat(outcome).isEqualTo(DistInstallerOutcome.Passed)
  }

  @Test
  fun `a failing JSON report carries error message and problem list`() {
    val outcome = parseDistInstallerOutcome(
      command = "check-class-files",
      exitCode = 1,
      stdout = """{"ok":false,"command":"check-class-files","error":"1 problems in the class files under /dist:\nA.class: bad","problems":["A.class: bad"]}""",
      stderr = "",
    )
    assertThat(outcome).isInstanceOf(DistInstallerOutcome.Failed::class.java)
    val failure = (outcome as DistInstallerOutcome.Failed).failure
    assertThat(failure.message).isEqualTo("1 problems in the class files under /dist:\nA.class: bad")
    assertThat(failure.problems).containsExactly("A.class: bad")
  }

  @Test
  fun `a failing JSON report without class problems keeps errors empty`() {
    val outcome = parseDistInstallerOutcome(
      command = "check-class-files",
      exitCode = 1,
      stdout = """{"ok":false,"command":"check-class-files","error":"the version rules match no class file: \"lib/x.jar\"","problems":[]}""",
      stderr = "",
    )
    assertThat(outcome).isInstanceOf(DistInstallerOutcome.Failed::class.java)
    val failure = (outcome as DistInstallerOutcome.Failed).failure
    assertThat(failure.message).contains("match no class file")
    assertThat(failure.problems).isEmpty()
  }

  @Test
  fun `malformed JSON stdout fails with exit code and stream diagnostics`() {
    val outcome = parseDistInstallerOutcome(
      command = "check-class-files",
      exitCode = 137,
      stdout = "wrapper: unexpected text output",
      stderr = "fatal: killed",
    )
    assertThat(outcome).isInstanceOf(DistInstallerOutcome.Failed::class.java)
    val failure = (outcome as DistInstallerOutcome.Failed).failure
    assertThat(failure.problems).isEmpty()
    assertThat(failure.message)
      .contains("dist-installer check-class-files returned invalid JSON (exit code 137)")
      .contains("wrapper: unexpected text output")
      .contains("fatal: killed")
  }

  @Test
  fun `malformed JSON stdout with zero exit code still fails`() {
    val outcome = parseDistInstallerOutcome(
      command = "junk-files",
      exitCode = 0,
      stdout = "not-json",
      stderr = "",
    )
    assertThat(outcome).isInstanceOf(DistInstallerOutcome.Failed::class.java)
    val failure = (outcome as DistInstallerOutcome.Failed).failure
    assertThat(failure.problems).isEmpty()
    assertThat(failure.message)
      .contains("dist-installer junk-files returned invalid JSON (exit code 0)")
      .contains("not-json")
      .doesNotContain("stderr:")
  }

  @Test
  fun `blockmap arguments are batched within command line length limit`() {
    assertThat(chunkBlockMapArguments(emptyList())).isEmpty()

    val files = listOf(Path.of("/tmp/a.zip"), Path.of("/tmp/b.zip"), Path.of("/tmp/c.zip"))
    assertThat(chunkBlockMapArguments(files, maxCommandLineLength = 24_000)).containsExactly(
      listOf("--file=/tmp/a.zip", "--file=/tmp/b.zip", "--file=/tmp/c.zip"),
    )

    // Each "--file=/tmp/X.zip" is 17 chars + 1 separator = 18 chars; 36 fits two entries, not three.
    assertThat(chunkBlockMapArguments(files, maxCommandLineLength = 36)).containsExactly(
      listOf("--file=/tmp/a.zip", "--file=/tmp/b.zip"),
      listOf("--file=/tmp/c.zip"),
    )

    // A single argument longer than the limit still goes into its own batch.
    assertThat(chunkBlockMapArguments(listOf(Path.of("/tmp/very-long-name.zip")), maxCommandLineLength = 10)).containsExactly(
      listOf("--file=/tmp/very-long-name.zip"),
    )
  }

  @Test
  fun `sign native jar wrappers pass expected arguments to dist-installer`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    val argsLog = tempDir.resolve("args.txt")
    val tool = writeFakeDistInstaller(
      file = tempDir.resolve("fake-sign.sh"),
      argsLog = argsLog,
      stdout = """{"ok":true,"command":"sign-native-jar","output":"out.jar","signedFiles":[]}""",
      exitCode = 0,
    )
    val archive = tempDir.resolve("lib.jar")
    val overlay = tempDir.resolve("overlay.zip")
    val client = tempDir.resolve("codesign-client")
    val options = tempDir.resolve("sign-options")
    val credentials = tempDir.resolve("credentials")

    signNativeJarWithDistInstaller(
      tool = tool,
      library = archive,
      out = archive,
      overlay = false,
      signClient = client,
      signOptions = options,
      signCredentials = credentials,
      allowUnsigned = true,
    )
    assertThat(argsLog.readLines()).containsExactly(
      "sign-native-jar",
      "--library=$archive",
      "--out=$archive",
      "--sign-client=$client",
      "--sign-options=$options",
      "--sign-credentials=$credentials",
      "--kinds=mac",
      "--allow-unsigned",
      "--format=json",
    )

    signNativeJarWithDistInstaller(
      tool = tool,
      library = archive,
      out = overlay,
      overlay = true,
      signClient = client,
      signOptions = options,
      signCredentials = credentials,
      allowUnsigned = false,
    )
    assertThat(argsLog.readLines()).containsExactly(
      "sign-native-jar",
      "--library=$archive",
      "--overlay=$overlay",
      "--sign-client=$client",
      "--sign-options=$options",
      "--sign-credentials=$credentials",
      "--kinds=mac",
      "--format=json",
    )
  }

  @Test
  fun `keymap plugins wrapper passes expected arguments and decodes report`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    val argsLog = tempDir.resolve("args.txt")
    val keymapsDir = tempDir.resolve("keymaps")
    val outDir = tempDir.resolve("out")
    val macosZip = outDir.resolve("macOSKeymap.zip")
    val emacsZip = outDir.resolve("EmacsKeymap.zip")
    val tool = writeFakeDistInstaller(
      file = tempDir.resolve("fake-keymap-plugins.sh"),
      argsLog = argsLog,
      stdout = """{"ok":true,"command":"keymap-plugins","plugins":[{"zip":"$macosZip","pluginXml":"<idea-plugin><id>macos</id></idea-plugin>"},{"zip":"$emacsZip","pluginXml":"<idea-plugin><id>emacs</id></idea-plugin>"}]}""",
      exitCode = 0,
    )

    val plugins = buildKeymapPlugins(
      tool = tool,
      keymapDir = keymapsDir,
      buildNumber = "271.5650.1",
      targetDir = outDir,
    )
    assertThat(outDir).isDirectory()
    assertThat(argsLog.readLines()).containsExactly(
      "keymap-plugins",
      "--keymaps=$keymapsDir",
      "--build-number=271.5650.1",
      "--out=$outDir",
      "--format=json",
    )
    assertThat(plugins.map { (zip, xml) -> zip to xml.decodeToString() }).containsExactly(
      macosZip to "<idea-plugin><id>macos</id></idea-plugin>",
      emacsZip to "<idea-plugin><id>emacs</id></idea-plugin>",
    )
  }

  @Test
  fun `keymap plugins builds six archives with dist-installer`(@TempDir tempDir: Path) {
    val keymapsDir = BuildPaths.COMMUNITY_ROOT.communityRoot.resolve("platform/platform-resources/src/keymaps")
    val outDir = tempDir.resolve("keymaps-out")
    val plugins = buildKeymapPlugins(
      tool = NativeBinaryDownloader.getDistTool("dist-installer"),
      keymapDir = keymapsDir,
      buildNumber = "271.5655.1",
      targetDir = outDir,
    )
    assertThat(plugins.map { it.first.fileName.toString() }).containsExactlyInAnyOrder(
      "macOSKeymap.zip",
      "DefaultforGNOMEKeymap.zip",
      "DefaultforKDEKeymap.zip",
      "DefaultforXWinKeymap.zip",
      "EmacsKeymap.zip",
      "SublimeTextKeymap.zip",
    )
    for ((zip, xmlBytes) in plugins) {
      assertThat(zip).isRegularFile()
      val xml = xmlBytes.decodeToString()
      assertThat(xml).contains("<version>271.5655.1</version>")
      assertThat(xml).contains("since-build=\"271.5655\"")
    }
  }

  @Test
  fun `tarGz and zipDir wrappers pack directories with dist-installer`(@TempDir tempDir: Path) {
    val dirA = Files.createDirectories(tempDir.resolve("dir-a"))
    val dirB = Files.createDirectories(tempDir.resolve("dir-b"))
    Files.createDirectories(dirA.resolve("bin"))
    dirA.resolve("bin/idea.sh").writeText("#!/bin/sh\necho ok\n")
    dirB.resolve("product-info.json").writeText("""{"name":"Demo"}""")

    val tool = NativeBinaryDownloader.getDistTool("dist-installer")
    val tarOut = tempDir.resolve("demo.tar.gz")
    tarGzWithDistInstaller(
      tool = tool,
      archive = tarOut,
      rootDir = "demo-271",
      directories = listOf(dirA, dirB),
      executableGlobs = listOf("bin/*.sh"),
      buildDateInSeconds = 1_700_000_000L,
    )
    assertThat(tarOut).isRegularFile()

    val zipOut = tempDir.resolve("demo.zip")
    zipDirWithDistInstaller(
      tool = tool,
      archive = zipOut,
      rootDir = "demo",
      directories = listOf(dirA, dirB),
      compress = true,
      buildDateInSeconds = 1_700_000_000L,
    )
    assertThat(zipOut).isRegularFile()
    java.util.zip.ZipFile(zipOut.toFile()).use { zip ->
      assertThat(zip.getEntry("demo/bin/idea.sh")).isNotNull()
      assertThat(zip.getEntry("demo/product-info.json")).isNotNull()
    }
  }

  @Test
  fun `transient codesign classifier distinguishes transient and non-transient failures`() {
    val transientSamples = listOf(
      "POST https://codesign.labs.jb.gg/login: 502 Bad Gateway",
      "HTTP/1.1 503 Service Unavailable",
      "HTTP/2 500 Internal Server Error",
      "status: 504",
      "statusCode=429",
      "<title>502 Bad Gateway</title>",
      "connection reset by peer",
      "dial tcp: connection refused",
      "unexpected EOF",
      "net/http: TLS handshake timeout",
      "i/o timeout",
      "Client.Timeout exceeded while awaiting headers",
      "context deadline exceeded",
      "write: broken pipe",
      "Temporary failure in name resolution",
      "read tcp 10.0.0.1:12345->10.0.0.2:443: EOF",
      "request timeout while signing",
    )
    for (sample in transientSamples) {
      assertThat(isTransientCodesignFailure(sample)).describedAs("Expected transient: %s", sample).isTrue()
    }

    val nonTransientSamples = listOf(
      "400 Bad Request",
      "401 Unauthorized",
      "403 Forbidden",
      "404 Not Found",
      "invalid credentials",
      "flag provided but not defined: -timeout",
      "cannot find timeout.exe",
      "my_timeout option invalid",
      "foo.timeout is not valid",
      "/usr/bin/timeout failed",
      "pid 5023 exited with code 1",
      "/tmp/502/library.jar not found",
    )
    for (sample in nonTransientSamples) {
      assertThat(isTransientCodesignFailure(sample)).describedAs("Expected non-transient: %s", sample).isFalse()
    }
  }

  @Test
  fun `sign retry delay stays within base backoff plus jitter`() {
    assertThat(signRetryDelayMs(0)).isBetween(2_000L, 2_499L)
    assertThat(signRetryDelayMs(1)).isBetween(5_000L, 5_499L)
    assertThat(signRetryDelayMs(2)).isBetween(10_000L, 10_499L)
  }

  @Test
  fun `signNativeJarWithDistInstaller retries after 502 and deletes partial overlay`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    val countFile = tempDir.resolve("attempts.txt")
    val library = tempDir.resolve("lib.jar").also { it.writeText("jar") }
    val overlay = tempDir.resolve("overlay.zip")
    val tool = writeExecutableScript(
      file = tempDir.resolve("fake-sign-502.sh"),
      content = """
        #!/bin/sh
        set -eu
        count=0
        if [ -f "$countFile" ]; then
          count=${'$'}(cat "$countFile")
        fi
        count=${'$'}((count + 1))
        printf '%s' "${'$'}count" > "$countFile"
        if [ "${'$'}count" -eq 1 ]; then
          printf 'partial-corrupt' > "$overlay"
          printf '{"ok":false,"command":"sign-native-jar","error":"codesign-client failed: 502 Bad Gateway","problems":[]}\n'
          exit 1
        fi
        if [ -e "$overlay" ]; then
          printf '{"ok":false,"command":"sign-native-jar","error":"stale overlay was not deleted before retry","problems":[]}\n'
          exit 1
        fi
        printf 'signed-overlay' > "$overlay"
        printf '{"ok":true,"command":"sign-native-jar","output":"%s","signedFiles":["lib.dylib"]}\n' "$overlay"
      """.trimIndent() + "\n",
    )

    val recordedDelays = mutableListOf<Long>()
    signNativeJarWithDistInstaller(
      tool = tool,
      library = library,
      out = overlay,
      overlay = true,
      signClient = tempDir.resolve("client"),
      signOptions = tempDir.resolve("options"),
      signCredentials = tempDir.resolve("credentials"),
      allowUnsigned = false,
      sleep = { recordedDelays.add(it) },
    )

    assertThat(countFile.readText()).isEqualTo("2")
    assertThat(overlay.readText()).isEqualTo("signed-overlay")
    assertThat(recordedDelays).hasSize(1)
    assertThat(recordedDelays[0]).isBetween(2_000L, 2_499L)
  }

  @Test
  fun `signNativeJarWithDistInstaller preserves input archive when retrying in-place signing`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    val countFile = tempDir.resolve("attempts.txt")
    val library = tempDir.resolve("lib.jar").also { it.writeText("original-jar") }
    val tool = writeExecutableScript(
      file = tempDir.resolve("fake-sign-inplace.sh"),
      content = """
        #!/bin/sh
        set -eu
        count=0
        if [ -f "$countFile" ]; then
          count=${'$'}(cat "$countFile")
        fi
        count=${'$'}((count + 1))
        printf '%s' "${'$'}count" > "$countFile"
        if [ ! -f "$library" ]; then
          printf '{"ok":false,"command":"sign-native-jar","error":"input archive was deleted","problems":[]}\n'
          exit 1
        fi
        if [ "${'$'}count" -eq 1 ]; then
          printf '{"ok":false,"command":"sign-native-jar","error":"503 Service Unavailable","problems":[]}\n'
          exit 1
        fi
        printf '{"ok":true,"command":"sign-native-jar","output":"%s","signedFiles":["lib.dylib"]}\n' "$library"
      """.trimIndent() + "\n",
    )

    val recordedDelays = mutableListOf<Long>()
    signNativeJarWithDistInstaller(
      tool = tool,
      library = library,
      out = library,
      overlay = false,
      signClient = tempDir.resolve("client"),
      signOptions = tempDir.resolve("options"),
      signCredentials = tempDir.resolve("credentials"),
      allowUnsigned = false,
      sleep = { recordedDelays.add(it) },
    )

    assertThat(countFile.readText()).isEqualTo("2")
    assertThat(library.exists()).isTrue()
    assertThat(library.readText()).isEqualTo("original-jar")
    assertThat(recordedDelays).hasSize(1)
  }

  @Test
  fun `signNativeJarWithDistInstaller fails fast on 401 without retries`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    val countFile = tempDir.resolve("attempts.txt")
    val tool = writeExecutableScript(
      file = tempDir.resolve("fake-sign-401.sh"),
      content = """
        #!/bin/sh
        set -eu
        count=0
        if [ -f "$countFile" ]; then
          count=${'$'}(cat "$countFile")
        fi
        count=${'$'}((count + 1))
        printf '%s' "${'$'}count" > "$countFile"
        printf '{"ok":false,"command":"sign-native-jar","error":"POST /login: 401 Unauthorized","problems":[]}\n'
        exit 1
      """.trimIndent() + "\n",
    )

    val recordedDelays = mutableListOf<Long>()
    assertThatThrownBy {
      signNativeJarWithDistInstaller(
        tool = tool,
        library = tempDir.resolve("lib.jar"),
        out = tempDir.resolve("overlay.zip"),
        overlay = true,
        signClient = tempDir.resolve("client"),
        signOptions = tempDir.resolve("options"),
        signCredentials = tempDir.resolve("credentials"),
        allowUnsigned = false,
        sleep = { recordedDelays.add(it) },
      )
    }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessage("POST /login: 401 Unauthorized")

    assertThat(countFile.readText()).isEqualTo("1")
    assertThat(recordedDelays).isEmpty()
  }

  @Test
  fun `signNativeJarWithDistInstaller stops after four attempts on persistent 503`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    val countFile = tempDir.resolve("attempts.txt")
    val tool = writeExecutableScript(
      file = tempDir.resolve("fake-sign-503.sh"),
      content = """
        #!/bin/sh
        set -eu
        count=0
        if [ -f "$countFile" ]; then
          count=${'$'}(cat "$countFile")
        fi
        count=${'$'}((count + 1))
        printf '%s' "${'$'}count" > "$countFile"
        printf '{"ok":false,"command":"sign-native-jar","error":"503 Service Unavailable","problems":[]}\n'
        exit 1
      """.trimIndent() + "\n",
    )

    val recordedDelays = mutableListOf<Long>()
    assertThatThrownBy {
      signNativeJarWithDistInstaller(
        tool = tool,
        library = tempDir.resolve("lib.jar"),
        out = tempDir.resolve("overlay.zip"),
        overlay = true,
        signClient = tempDir.resolve("client"),
        signOptions = tempDir.resolve("options"),
        signCredentials = tempDir.resolve("credentials"),
        allowUnsigned = false,
        sleep = { recordedDelays.add(it) },
      )
    }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessage("503 Service Unavailable (after 4 attempts)")

    assertThat(countFile.readText()).isEqualTo("4")
    assertThat(recordedDelays).hasSize(3)
    assertThat(recordedDelays[0]).isBetween(2_000L, 2_499L)
    assertThat(recordedDelays[1]).isBetween(5_000L, 5_499L)
    assertThat(recordedDelays[2]).isBetween(10_000L, 10_499L)
  }

  private fun writeExecutableScript(file: Path, content: String): Path {
    file.writeText(content)
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"))
    return file
  }

  private fun writeFakeDistInstaller(file: Path, argsLog: Path, stdout: String, exitCode: Int): Path {
    file.writeText(
      """
      |#!/bin/sh
      |printf '%s\n' "$@" > "$argsLog"
      |printf '%s\n' '$stdout'
      |exit $exitCode
      """.trimMargin(),
    )
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"))
    return file
  }
}
