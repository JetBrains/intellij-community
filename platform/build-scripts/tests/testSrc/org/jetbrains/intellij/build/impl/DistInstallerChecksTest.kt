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
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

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
    val cacheDir = tempDir.resolve("overlay-cache")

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

    signNativeJarWithDistInstaller(
      tool = tool,
      library = archive,
      out = overlay,
      overlay = true,
      signClient = client,
      signOptions = options,
      signCredentials = credentials,
      allowUnsigned = false,
      cacheDir = cacheDir,
    )
    assertThat(argsLog.readLines()).containsExactly(
      "sign-native-jar",
      "--library=$archive",
      "--overlay=$overlay",
      "--sign-client=$client",
      "--sign-options=$options",
      "--sign-credentials=$credentials",
      "--kinds=mac",
      "--cache-dir=$cacheDir",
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
  fun `zipSpec wrapper packs files, symlinks, unix modes, and compression levels with dist-installer`(@TempDir tempDir: Path) {
    val binFile = tempDir.resolve("idea.sh")
    binFile.writeText("#!/bin/sh\necho hello\n")
    val infoFile = tempDir.resolve("Info.plist")
    infoFile.writeText("<plist/>")

    val tool = NativeBinaryDownloader.getDistTool("dist-installer")
    val entries = listOf(
      ZipSpecEntry(archiveName = "Demo.app/Contents/Info.plist", sourceFile = infoFile.toString()),
      ZipSpecEntry(archiveName = "Demo.app/Contents/bin/idea.sh", sourceFile = binFile.toString(), unixMode = executableFileUnixMode),
      ZipSpecEntry(archiveName = "Demo.app/Contents/bin/libdemo.dylib", symlinkTarget = "libdemo.jnilib"),
    )

    val compressedZip = tempDir.resolve("demo-mac.zip")
    zipSpecWithDistInstaller(
      tool = tool,
      archive = compressedZip,
      entries = entries,
      compressionLevel = 1,
      buildDateInSeconds = 1_700_000_000L,
    )
    assertThat(compressedZip).isRegularFile()

    org.apache.commons.compress.archivers.zip.ZipFile(Files.newByteChannel(compressedZip)).use { zip ->
      val plistEntry = zip.getEntry("Demo.app/Contents/Info.plist")
      assertThat(plistEntry).isNotNull()
      assertThat(zip.getInputStream(plistEntry).readAllBytes().decodeToString()).isEqualTo("<plist/>")

      val scriptEntry = zip.getEntry("Demo.app/Contents/bin/idea.sh")
      assertThat(scriptEntry).isNotNull()
      assertThat(scriptEntry.unixMode and 0x1FF).isEqualTo(0b111_101_101)
      assertThat(zip.getInputStream(scriptEntry).readAllBytes().decodeToString()).isEqualTo("#!/bin/sh\necho hello\n")

      val symlinkEntry = zip.getEntry("Demo.app/Contents/bin/libdemo.dylib")
      assertThat(symlinkEntry).isNotNull()
      assertThat(symlinkEntry.isUnixSymlink).isTrue()
      assertThat(zip.getUnixSymlink(symlinkEntry)).isEqualTo("libdemo.jnilib")
    }

    val storedZip = tempDir.resolve("demo-mac-stored.zip")
    zipSpecWithDistInstaller(
      tool = tool,
      archive = storedZip,
      entries = entries,
      compressionLevel = 0,
      buildDateInSeconds = 1_700_000_000L,
    )
    java.util.zip.ZipFile(storedZip.toFile()).use { zip ->
      assertThat(zip.getEntry("Demo.app/Contents/Info.plist").method).isEqualTo(java.util.zip.ZipEntry.STORED)
    }

    assertThatThrownBy {
      zipSpecWithDistInstaller(
        tool = tool,
        archive = tempDir.resolve("invalid.zip"),
        entries = entries,
        compressionLevel = -1,
        buildDateInSeconds = 1_700_000_000L,
      )
    }.isInstanceOf(IllegalArgumentException::class.java)
  }

  @Test
  fun `nsis wrapper passes expected arguments and omits empty optional flags`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    val argsLog = tempDir.resolve("args.txt")
    val dirA = tempDir.resolve("dir-a")
    val dirB = tempDir.resolve("dir-b")
    val nsisDir = tempDir.resolve("NSIS")
    val nsisConfDir = tempDir.resolve("nsis-conf")
    val communityDir = tempDir.resolve("community")
    val imagesDir = tempDir.resolve("images")
    val customNsi = tempDir.resolve("custom.nsi")
    val logDir = tempDir.resolve("log")
    val outExe = tempDir.resolve("idea.exe")
    val uninstallerOut = tempDir.resolve("Uninstall-IC-amd64.exe")
    val signClient = tempDir.resolve("jetsign")
    val tool = writeFakeDistInstaller(
      file = tempDir.resolve("fake-nsis.sh"),
      argsLog = argsLog,
      stdout = """{"ok":true,"command":"nsis","out":"$outExe","uninstallerOut":"$uninstallerOut"}""",
      exitCode = 0,
    )

    buildNsisInstallerWithDistInstaller(
      tool = tool,
      request = NsisInstallerRequest(
        directories = listOf(dirA, dirB),
        nsisDir = nsisDir,
        nsisConfDir = nsisConfDir,
        communityDir = communityDir,
        images = listOf(imagesDir),
        customNsiFiles = listOf(customNsi),
        manufacturer = "JetBrains",
        fullName = "IntelliJ IDEA",
        majorVersion = "2026",
        minorVersion = "1",
        productVersion = "",
        isEap = true,
        buildNumber = "261.100",
        buildDateInSeconds = 1_700_000_000L,
        arch = "x64",
        baseFileName = "idea",
        productCode = "IC",
        associateIpr = true,
        fileAssociations = listOf(".java", ".kt"),
        alternativeFullName = "",
        uninstallFeedbackUrl = null,
        installDirName = "IntelliJ IDEA 261.100",
        systemSelector = "IdeaIC2026.1",
        logDir = logDir,
        out = outExe,
        uninstallerOut = uninstallerOut,
        uninstallerSignClient = signClient,
        uninstallerSignContentType = "application/x-exe",
        uninstallerSignExtensions = linkedMapOf("sign_sha1" to "true", "sign_sha256" to "true"),
      ),
    )

    assertThat(argsLog.readLines()).containsExactly(
      "nsis",
      "--dir=$dirA",
      "--dir=$dirB",
      "--nsis-dir=$nsisDir",
      "--nsis-conf-dir=$nsisConfDir",
      "--community-dir=$communityDir",
      "--image=$imagesDir",
      "--custom-nsi=$customNsi",
      "--manufacturer=JetBrains",
      "--full-name=IntelliJ IDEA",
      "--major-version=2026",
      "--minor-version=1",
      "--is-eap",
      "--build-number=261.100",
      "--mtime=1700000000",
      "--arch=x64",
      "--base-file-name=idea",
      "--product-code=IC",
      "--associate-ipr",
      "--file-association=.java",
      "--file-association=.kt",
      "--install-dir-name=IntelliJ IDEA 261.100",
      "--system-selector=IdeaIC2026.1",
      "--log-dir=$logDir",
      "--out=$outExe",
      "--uninstaller-out=$uninstallerOut",
      "--uninstaller-sign-client=$signClient",
      "--content-type=application/x-exe",
      "--extension=sign_sha1=true",
      "--extension=sign_sha256=true",
      "--format=json",
    )
  }

  @Test
  fun `checkNsisZip wrapper passes expected arguments and reports failures`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    val argsLog = tempDir.resolve("args.txt")
    val exe = tempDir.resolve("installer.exe")
    val zip = tempDir.resolve("installer.win.zip")
    val fakeTool = writeFakeDistInstaller(
      file = tempDir.resolve("fake-check-nsis-zip.sh"),
      argsLog = argsLog,
      stdout = """{"ok":true,"command":"check-nsis-zip","checkedFiles":42}""",
      exitCode = 0,
    )

    checkNsisZipWithDistInstaller(tool = fakeTool, exe = exe, zip = zip)
    assertThat(argsLog.readLines()).containsExactly(
      "check-nsis-zip",
      "--exe=$exe",
      "--zip=$zip",
      "--format=json",
    )

    exe.writeText("not-an-nsis-installer")
    zip.writeText("not-a-zip")
    assertThatThrownBy {
      checkNsisZipWithDistInstaller(
        tool = NativeBinaryDownloader.getDistTool("dist-installer"),
        exe = exe,
        zip = zip,
      )
    }.isInstanceOf(IllegalStateException::class.java)
  }

  @Test
  fun `dist-installer timeout reports duration and destroys descendant processes`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    assertThat(DEFAULT_DIST_INSTALLER_TIMEOUT).isEqualTo(30.minutes)
    assertThat(NSIS_DIST_INSTALLER_TIMEOUT).isEqualTo(2.hours)

    val workDir = Files.createDirectories(tempDir.resolve("work"))
    assertThatThrownBy {
      runDistInstallerPrimitive(
        tool = tempDir.resolve("unused-tool"),
        command = "nsis",
        arguments = emptyList(),
        directory = workDir,
        timeout = 0.seconds,
      )
    }.isInstanceOf(IllegalArgumentException::class.java)

    val childPidFile = tempDir.resolve("child.pid")
    val tool = tempDir.resolve("fake-slow.sh")
    tool.writeText(
      """
      |#!/bin/sh
      |sleep 60 &
      |child_pid=$!
      |printf '%s\n' "${'$'}child_pid" > "$childPidFile.tmp"
      |mv "$childPidFile.tmp" "$childPidFile"
      |wait "${'$'}child_pid"
      """.trimMargin(),
    )
    Files.setPosixFilePermissions(tool, PosixFilePermissions.fromString("rwxr-xr-x"))

    var childPid: Long? = null
    try {
      assertThatThrownBy {
        runDistInstallerPrimitive(
          tool = tool,
          command = "nsis",
          arguments = emptyList(),
          directory = workDir,
          timeout = 1.seconds,
        )
      }
        .isInstanceOf(IllegalStateException::class.java)
        .hasMessageContaining("dist-installer nsis did not finish in 1s:")

      assertThat(childPidFile).isRegularFile()
      childPid = childPidFile.readText().trim().toLong()

      val deadline = System.nanoTime() + 5_000_000_000L
      while (System.nanoTime() < deadline) {
        val handle = ProcessHandle.of(childPid).orElse(null)
        if (handle == null || !handle.isAlive) {
          break
        }
        Thread.sleep(25)
      }
      assertThat(ProcessHandle.of(childPid).map { it.isAlive }.orElse(false)).isFalse()
    }
    finally {
      if (childPid != null) {
        ProcessHandle.of(childPid).ifPresent { it.destroyForcibly() }
      }
    }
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
