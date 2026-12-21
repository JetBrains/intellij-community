// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.intellij.build.BuildPaths
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.SignHomeKinds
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

  @Test
  fun `checkArchive wrapper validates product-info and executable permissions in tar and zip`(@TempDir tempDir: Path) {
    val tool = NativeBinaryDownloader.getDistTool("dist-installer")
    val srcDir = Files.createDirectories(tempDir.resolve("src"))
    Files.createDirectories(srcDir.resolve("bin"))
    srcDir.resolve("bin/demo.sh").writeText("#!/bin/sh\necho hi\n")
    srcDir.resolve("bin/demo64.vmoptions").writeText("-Xmx1g\n")
    srcDir.resolve("bin/demo.svg").writeText("<svg/>")
    val productInfoJson = """
      {
        "svgIconPath": "bin/demo.svg",
        "launch": [
          {
            "os": "Linux",
            "launcherPath": "bin/demo.sh",
            "vmOptionsFilePath": "bin/demo64.vmoptions"
          }
        ]
      }
    """.trimIndent()
    srcDir.resolve("product-info.json").writeText(productInfoJson)

    val tarOut = tempDir.resolve("demo.tar.gz")
    tarGzWithDistInstaller(
      tool = tool,
      archive = tarOut,
      rootDir = "demo-1.0",
      directories = listOf(srcDir),
      executableGlobs = listOf("bin/*.sh"),
      buildDateInSeconds = 1_700_000_000L,
    )

    val tarReport = checkArchiveWithDistInstaller(
      tool = tool,
      archive = tarOut,
      root = "demo-1.0",
      productInfoPath = "product-info.json",
      execGlobs = listOf("bin/*.sh", "bin/missing-tool"),
    )
    assertThat(tarReport.entries).isGreaterThanOrEqualTo(4)
    assertThat(tarReport.matchedExecFiles).containsExactly("demo-1.0/bin/demo.sh")
    assertThat(tarReport.unmatchedPatterns).containsExactly("bin/missing-tool")
    assertThat(tarReport.productInfoJson).isEqualTo(productInfoJson)

    // Non-executable file matching exec-glob must fail.
    assertThatThrownBy {
      checkArchiveWithDistInstaller(
        tool = tool,
        archive = tarOut,
        root = "demo-1.0",
        execGlobs = listOf("bin/*.vmoptions"),
      )
    }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining("Missing executable permissions")

    val zipOut = tempDir.resolve("demo.zip")
    zipSpecWithDistInstaller(
      tool = tool,
      archive = zipOut,
      entries = listOf(
        ZipSpecEntry(archiveName = "demo/bin/demo.sh", sourceFile = srcDir.resolve("bin/demo.sh").toString(), unixMode = executableFileUnixMode),
        ZipSpecEntry(archiveName = "demo/bin/demo64.vmoptions", sourceFile = srcDir.resolve("bin/demo64.vmoptions").toString()),
        ZipSpecEntry(archiveName = "demo/bin/demo.svg", sourceFile = srcDir.resolve("bin/demo.svg").toString()),
        ZipSpecEntry(archiveName = "demo/product-info.json", sourceFile = srcDir.resolve("product-info.json").toString()),
      ),
      compressionLevel = 6,
      buildDateInSeconds = 1_700_000_000L,
    )

    val zipReport = checkArchiveWithDistInstaller(
      tool = tool,
      archive = zipOut,
      root = "demo",
      productInfoPath = "product-info.json",
      execGlobs = listOf("bin/*.sh"),
    )
    assertThat(zipReport.matchedExecFiles).containsExactly("demo/bin/demo.sh")
    assertThat(zipReport.unmatchedPatterns).isEmpty()
    assertThat(zipReport.productInfoJson).isEqualTo(productInfoJson)
  }

  @Test
  fun `unzip and untar wrappers extract archives with strip options`(@TempDir tempDir: Path) {
    val tool = NativeBinaryDownloader.getDistTool("dist-installer")
    val srcDir = Files.createDirectories(tempDir.resolve("src"))
    Files.createDirectories(srcDir.resolve("bin"))
    srcDir.resolve("bin/run.sh").writeText("#!/bin/sh\necho ok\n")
    srcDir.resolve("README.txt").writeText("hello")

    val zipOut = tempDir.resolve("pack.zip")
    zipSpecWithDistInstaller(
      tool = tool,
      archive = zipOut,
      entries = listOf(
        ZipSpecEntry(archiveName = "top/bin/run.sh", sourceFile = srcDir.resolve("bin/run.sh").toString(), unixMode = executableFileUnixMode),
        ZipSpecEntry(archiveName = "top/README.txt", sourceFile = srcDir.resolve("README.txt").toString()),
        ZipSpecEntry(archiveName = "top/bin/run-link.sh", symlinkTarget = "run.sh"),
      ),
      compressionLevel = 6,
      buildDateInSeconds = 1_700_000_000L,
    )

    val unzipped = tempDir.resolve("unzipped")
    unzipWithDistInstaller(tool = tool, archive = zipOut, out = unzipped, stripPrefix = "top")
    assertThat(unzipped.resolve("README.txt").readText()).isEqualTo("hello")
    assertThat(unzipped.resolve("bin/run.sh").readText()).isEqualTo("#!/bin/sh\necho ok\n")
    if (File.separatorChar == '/') {
      assertThat(Files.isSymbolicLink(unzipped.resolve("bin/run-link.sh"))).isTrue()
      assertThat(Files.readSymbolicLink(unzipped.resolve("bin/run-link.sh")).toString()).isEqualTo("run.sh")
      assertThat(Files.isExecutable(unzipped.resolve("bin/run.sh"))).isTrue()
    }

    val tarOut = tempDir.resolve("pack.tar.gz")
    tarGzWithDistInstaller(
      tool = tool,
      archive = tarOut,
      rootDir = "top",
      directories = listOf(srcDir),
      executableGlobs = listOf("bin/*.sh"),
      buildDateInSeconds = 1_700_000_000L,
    )

    val untarredByPrefix = tempDir.resolve("untar-prefix")
    untarWithDistInstaller(tool = tool, archive = tarOut, out = untarredByPrefix, stripPrefix = "top")
    assertThat(untarredByPrefix.resolve("README.txt").readText()).isEqualTo("hello")
    assertThat(untarredByPrefix.resolve("bin/run.sh").readText()).isEqualTo("#!/bin/sh\necho ok\n")

    val untarredByComponents = tempDir.resolve("untar-components")
    untarWithDistInstaller(tool = tool, archive = tarOut, out = untarredByComponents, stripComponents = 1)
    assertThat(untarredByComponents.resolve("README.txt").readText()).isEqualTo("hello")

    assertThatThrownBy {
      untarWithDistInstaller(tool = tool, archive = tarOut, out = tempDir.resolve("bad"), stripPrefix = "top", stripComponents = 1)
    }.isInstanceOf(IllegalArgumentException::class.java)
  }

  @Test
  fun `crossPlatformZip wrapper assembles six platforms with dist-installer`(@TempDir tempDir: Path) {
    val tool = NativeBinaryDownloader.getDistTool("dist-installer")
    val platforms = listOf(
      "windows" to "x64",
      "windows" to "aarch64",
      "linux" to "x64",
      "linux" to "aarch64",
      "macos" to "x64",
      "macos" to "aarch64",
    ).map { (os, arch) ->
      val dir = Files.createDirectories(tempDir.resolve("dist/$os-$arch"))
      Files.createDirectories(dir.resolve("bin"))
      Files.createDirectories(dir.resolve("lib"))
      dir.resolve("bin/idea.properties").writeText("# $os-$arch\n")
      dir.resolve("lib/shared.txt").writeText("shared-content")
      when (os) {
        "windows" -> {
          dir.resolve("bin/demo.bat").writeText("@echo off\n")
          dir.resolve("bin/demo64.exe.vmoptions").writeText("-Xmx1g\n")
          dir.resolve("bin/fsnotifier.exe").writeText("win-$arch")
        }
        "linux" -> {
          dir.resolve("bin/demo.sh").writeText("#!/bin/sh\n")
          dir.resolve("bin/demo64.vmoptions").writeText("-Xmx1g\n")
          dir.resolve("bin/fsnotifier").writeText("linux-$arch")
        }
        "macos" -> {
          dir.resolve("bin/demo.vmoptions").writeText("-Xmx1g\n")
          dir.resolve("bin/fsnotifier").writeText("mac-$arch")
        }
      }
      CrossPlatformZipPlatform(os = os, arch = arch, dir = dir.toString())
    }

    val distAll = Files.createDirectories(tempDir.resolve("dist.all"))
    Files.createDirectories(distAll.resolve("license"))
    distAll.resolve("license/LICENSE.txt").writeText("Apache-2.0")

    val pluginsDir = Files.createDirectories(tempDir.resolve("cross-plugins"))
    Files.createDirectories(pluginsDir.resolve("my-plugin/bin"))
    pluginsDir.resolve("my-plugin/bin/helper").writeText("#!/bin/sh\n")

    val depsFile = tempDir.resolve("dependencies.txt")
    depsFile.writeText("jdkBuild=21\n")

    val productInfoJson = """{"name":"Demo"}"""
    val outZip = tempDir.resolve("demo-cross.zip")
    crossPlatformZipWithDistInstaller(
      tool = tool,
      spec = CrossPlatformZipSpec(
        distAllDir = distAll.toString(),
        platforms = platforms,
        crossPlatformPluginsDir = pluginsDir.toString(),
        crossPlatformPluginDirNames = listOf("my-plugin"),
        extraFiles = listOf(
          CrossPlatformZipExtraFile(archiveName = "dependencies.txt", sourceFile = depsFile.toString()),
          CrossPlatformZipExtraFile(archiveName = "lib/shared.txt", content = "skipped", skipIfPresent = true),
        ),
        productInfoJson = productInfoJson,
        executableName = "demo",
        executableName64 = "demo64",
        productCode = "DM",
        fullProductName = "Demo IDE",
        distExecutableGlobs = listOf("bin/fsnotifier"),
        pluginExecutableGlobs = listOf("plugins/my-plugin/bin/*"),
        compressionLevel = 6,
        mtime = 1_700_000_000L,
      ),
      out = outZip,
    )

    assertThat(outZip).isRegularFile()
    java.util.zip.ZipFile(outZip.toFile()).use { zip ->
      assertThat(zip.getEntry("bin/demo.bat")).isNotNull()
      assertThat(zip.getEntry("bin/demo.sh")).isNotNull()
      assertThat(zip.getEntry("bin/win/idea.properties")).isNotNull()
      assertThat(zip.getEntry("bin/mac/idea.properties")).isNotNull()
      assertThat(zip.getEntry("bin/linux/idea.properties")).isNotNull()
      assertThat(zip.getEntry("license/LICENSE.txt")).isNotNull()
      assertThat(zip.getEntry("plugins/my-plugin/bin/helper")).isNotNull()
      assertThat(zip.getEntry("dependencies.txt")).isNotNull()
      assertThat(zip.getInputStream(zip.getEntry("lib/shared.txt")).readAllBytes().decodeToString()).isEqualTo("shared-content")
      assertThat(zip.getInputStream(zip.getEntry("product-info.json")).readAllBytes().decodeToString()).isEqualTo(productInfoJson)
    }

    val execReport = checkArchiveWithDistInstaller(
      tool = tool,
      archive = outZip,
      execGlobs = listOf("bin/demo.sh", "bin/linux/amd64/fsnotifier", "plugins/my-plugin/bin/helper"),
    )
    assertThat(execReport.unmatchedPatterns).isEmpty()
  }

  @Test
  fun `signHome wrapper passes expected arguments and decodes report`(@TempDir tempDir: Path) {
    assumeTrue(File.separatorChar == '/')
    val argsLog = tempDir.resolve("args.txt")
    val dirA = tempDir.resolve("dist-a")
    val dirB = tempDir.resolve("dist-b")
    val forcedBin = dirA.resolve("bin")
    val forcedLib = dirA.resolve("lib/custom.dylib")
    val client = tempDir.resolve("codesign-client")
    val options = tempDir.resolve("sign-options")
    val credentials = tempDir.resolve("credentials")
    val cacheDir = tempDir.resolve("sign-cache")
    val tool = writeFakeDistInstaller(
      file = tempDir.resolve("fake-sign-home.sh"),
      argsLog = argsLog,
      stdout = """{"ok":true,"command":"sign-home","signedLooseFiles":["$forcedLib"],"signedArchiveEntries":["$dirA/lib/a.jar!/native.dylib"],"rewrittenArchives":["$dirA/lib/a.jar"],"uniqueCandidates":2,"cacheHits":1}""",
      exitCode = 0,
    )

    val report = signHomeWithDistInstaller(
      tool = tool,
      directories = listOf(dirA, dirB),
      kinds = SignHomeKinds.MAC,
      forcePaths = listOf(forcedBin, forcedLib),
      buildDateInSeconds = 1_700_000_000L,
      signClient = client,
      signOptions = options,
      signCredentials = credentials,
      allowUnsigned = true,
      cacheDir = cacheDir,
    )
    assertThat(argsLog.readLines()).containsExactly(
      "sign-home",
      "--dir=$dirA",
      "--dir=$dirB",
      "--kinds=mac",
      "--force-path=$forcedBin",
      "--force-path=$forcedLib",
      "--mtime=1700000000",
      "--sign-client=$client",
      "--sign-options=$options",
      "--sign-credentials=$credentials",
      "--cache-dir=$cacheDir",
      "--allow-unsigned",
      "--format=json",
    )
    assertThat(report).isEqualTo(
      SignHomeReport(
        signedLooseFiles = listOf(forcedLib.toString()),
        signedArchiveEntries = listOf("$dirA/lib/a.jar!/native.dylib"),
        rewrittenArchives = listOf("$dirA/lib/a.jar"),
        uniqueCandidates = 2,
        cacheHits = 1,
      ),
    )

    signHomeWithDistInstaller(
      tool = tool,
      directories = listOf(dirA),
      kinds = SignHomeKinds.WINDOWS,
      signClient = client,
      signOptions = options,
      signCredentials = credentials,
      allowUnsigned = false,
    )
    assertThat(argsLog.readLines()).containsExactly(
      "sign-home",
      "--dir=$dirA",
      "--kinds=windows",
      "--sign-client=$client",
      "--sign-options=$options",
      "--sign-credentials=$credentials",
      "--format=json",
    )

    assertThatThrownBy {
      signHomeWithDistInstaller(
        tool = tool,
        directories = emptyList(),
        kinds = SignHomeKinds.MAC,
        signClient = client,
        signOptions = options,
        signCredentials = credentials,
        allowUnsigned = false,
      )
    }.isInstanceOf(IllegalArgumentException::class.java)
  }

  @Test
  fun `signHome wrapper runs dist-installer sign-home on a directory without unsigned binaries`(@TempDir tempDir: Path) {
    val homeDir = Files.createDirectories(tempDir.resolve("home"))
    homeDir.resolve("README.txt").writeText("hello")
    val client = tempDir.resolve("fake-client").also { it.writeText("#!/bin/sh\nexit 0\n") }
    val fingerprint = "0".repeat(64)
    val options = tempDir.resolve("sign-options").also {
      it.writeText(
        """
        |client-version=1.0
        |mac-content-type=application/x-mac-app-bin
        |mac-certificate=$fingerprint
        |mac-certificate-property=codesignMacCertificate
        |windows-content-type=application/x-exe
        |windows-certificate=$fingerprint
        |windows-certificate-property=codesignWindowsCertificate
        """.trimMargin(),
      )
    }
    val credentials = tempDir.resolve("credentials").also {
      it.writeText("SERVICE_ACCOUNT_NAME=test\nSERVICE_ACCOUNT_TOKEN=secret\n")
    }

    val report = signHomeWithDistInstaller(
      tool = NativeBinaryDownloader.getDistTool("dist-installer"),
      directories = listOf(homeDir),
      kinds = SignHomeKinds.MAC,
      buildDateInSeconds = 1_700_000_000L,
      signClient = client,
      signOptions = options,
      signCredentials = credentials,
      allowUnsigned = true,
    )
    assertThat(report).isEqualTo(SignHomeReport())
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
