// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl.productMigration

import com.intellij.ide.IdeBundle
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.EmptyProgressIndicatorBase
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.util.io.IoTestUtil
import com.intellij.util.io.sha256Hex
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.util.Locale
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.exists
import kotlin.io.path.getPosixFilePermissions
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

private const val HEX = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
private const val TEAM = "2ZEFAR8TH3"
private const val APP_NAME = "Unified IDE.app"


class MigrationInstallerTest {
  @TempDir
  lateinit var tempDir: Path

  @Test
  fun `checksum file formats are accepted`() {
    assertEquals(HEX, parseSha256File(HEX))
    assertEquals(HEX, parseSha256File("${HEX}  unified-ide-271.2227-aarch64.dmg"))
    assertEquals(HEX, parseSha256File("${HEX} *aqua-2024.3.2-aarch64.dmg\n"))
    assertEquals(HEX, parseSha256File("\n  ${HEX.uppercase(Locale.ROOT)}\n"))
  }

  @Test
  fun `bad checksum files are rejected`() {
    assertNull(parseSha256File(""))
    assertNull(parseSha256File("  \n"))
    assertNull(parseSha256File(HEX.dropLast(1)))
    assertNull(parseSha256File("${HEX}0"))
    assertNull(parseSha256File(HEX.replaceFirst('0', 'g')))
    assertNull(parseSha256File("<html>Not Found</html>"))
  }

  @Test
  fun `single application is found in the mounted image`() {
    IoTestUtil.assumeSymLinkCreationIsSupported()
    val mount = tempDir.resolve("mount").createDirectory()
    val app = mount.resolve("Aqua.app").createDirectory()
    mount.resolve("Applications").createSymbolicLinkPointingTo(Path.of("/Applications"))
    mount.resolve(".background").createDirectory()
    mount.resolve("Link.app").createSymbolicLinkPointingTo(app)
    assertEquals(app, findSingleApp(mount))
  }

  @Test
  fun `no application or two applications give no result`() {
    val mount = tempDir.resolve("mount").createDirectory()
    assertNull(findSingleApp(mount))
    mount.resolve("A.app").createDirectory()
    mount.resolve("B.app").createDirectory()
    assertNull(findSingleApp(mount))
  }

  @Test
  fun `verified download returns the file`() {
    val source = source()
    Files.writeString(checksumOf(source), "${sha256Hex(source).uppercase(Locale.ROOT)} *${source.fileName}")
    val workDir = workDir()
    val result = downloadFile(url(source), workDir, indicator())
    assertEquals(workDir, result.parent)
    assertArrayEquals(source.readBytes(), result.readBytes())
  }

  @Test
  fun `missing checksum stops before the download`() {
    val workDir = workDir()
    assertChecksumError(MigrationInstallFailure.DOWNLOAD) { downloadFile(url(source()), workDir, indicator()) }
    assertEquals(emptyList<Path>(), workDir.listDirectoryEntries())
  }

  @Test
  fun `bad checksum format stops before the download`() {
    val source = source()
    checksumOf(source).writeText("not a checksum")
    val workDir = workDir()
    assertChecksumError(MigrationInstallFailure.CHECKSUM) { downloadFile(url(source), workDir, indicator()) }
    assertEquals(emptyList<Path>(), workDir.listDirectoryEntries())
  }

  @Test
  fun `checksum file that is too large stops before the download`() {
    val source = source()
    checksumOf(source).writeText(HEX + " ".repeat(600 * 1024))
    val workDir = workDir()
    assertChecksumError(MigrationInstallFailure.CHECKSUM) { downloadFile(url(source), workDir, indicator()) }
    assertEquals(emptyList<Path>(), workDir.listDirectoryEntries())
  }

  @Test
  fun `distribution that does not load gives the download error`() {
    val source = source()
    checksumOf(source).writeText(sha256Hex(source))
    Files.delete(source)
    val error = assertThrows(MigrationInstallException::class.java) { downloadFile(url(source), workDir(), indicator()) }
    assertEquals(MigrationInstallFailure.DOWNLOAD, error.kind)
  }

  @Test
  fun `checksum mismatch leaves no file`() {
    val source = source()
    checksumOf(source).writeText(HEX)
    val workDir = tempDir.resolve("work")
    assertChecksumError(MigrationInstallFailure.CHECKSUM) { withMigrationWorkDir(workDir) { downloadFile(url(source), it, indicator()) } }
    assertFalse(workDir.exists())
  }

  @Test
  fun `url that is not allowed downloads nothing`() {
    val source = source()
    Files.writeString(checksumOf(source), sha256Hex(source))
    val workDir = workDir()
    val error = assertThrows(MigrationInstallException::class.java) {
      downloadAndVerify(url(source), workDir, indicator(), isAllowedUrl = { isAllowedContentUrl(it, allowFileUrls = false) })
    }
    assertEquals(IdeBundle.message("updates.migration.content.invalid"), error.userMessage)
    assertEquals(MigrationInstallFailure.URL_NOT_ALLOWED, error.kind)
    assertEquals(emptyList<Path>(), workDir.listDirectoryEntries())
  }

  @Test
  fun `work dir is deleted after a success, a failure and a cancel`() {
    val workDir = tempDir.resolve("work")
    workDir.createDirectories().resolve("stale.dmg").writeText("stale")

    assertEquals("done", withMigrationWorkDir(workDir) {
      assertEquals(emptyList<Path>(), it.listDirectoryEntries())
      it.resolve("distribution.dmg").writeText("x")
      "done"
    })
    assertFalse(workDir.exists())

    assertThrows(IllegalStateException::class.java) {
      withMigrationWorkDir(workDir) {
        it.resolve("distribution.dmg").writeText("x")
        error("failure")
      }
    }
    assertFalse(workDir.exists())

    assertThrows(ProcessCanceledException::class.java) {
      withMigrationWorkDir(workDir) {
        it.resolve("distribution.dmg").writeText("x")
        throw ProcessCanceledException()
      }
    }
    assertFalse(workDir.exists())
  }

  @Test
  fun `cancel of the download leaves no work dir`() {
    val source = source()
    Files.writeString(checksumOf(source), sha256Hex(source))
    val workDir = tempDir.resolve("work")
    val downloadText = IdeBundle.message("updates.migration.progress.download")
    val indicator = object : EmptyProgressIndicatorBase(ModalityState.nonModal()) {
      private var canceled = false
      override fun setText(text: String?) {
        if (text == downloadText) canceled = true
      }
      override fun cancel() {
        canceled = true
      }
      override fun isCanceled(): Boolean = canceled
    }
    assertThrows(ProcessCanceledException::class.java) {
      withMigrationWorkDir(workDir) { downloadFile(url(source), it, indicator) }
    }
    assertFalse(workDir.exists())
  }

  @Test
  fun `team is read from the codesign output`() {
    val output = """
      Executable=/Users/me/Applications/GoLand.app/Contents/MacOS/goland
      Identifier=com.jetbrains.goland-EAP
      Authority=Developer ID Application: JetBrains s.r.o. (2ZEFAR8TH3)
      Authority=Developer ID Certification Authority
      Authority=Apple Root CA
      TeamIdentifier=2ZEFAR8TH3
    """.trimIndent()
    assertEquals(TEAM, parseCodesignTeam(output))
  }

  @Test
  fun `value that is not a team ID gives no team`() {
    assertNull(parseCodesignTeam("Identifier=com.example\nSignature=adhoc\nTeamIdentifier=not set"))
    assertNull(parseCodesignTeam("Identifier=com.example"))
    assertNull(parseCodesignTeam("TeamIdentifier=2ZEFAR8TH\n3"))
    for (team in listOf("2zefar8th3", "2ZEFAR8TH", "2ZEFAR8TH3X", "2ZEFAR8TH\"", "2ZEFAR 8TH", "2ZEFAR8TH]", "${TEAM} ")) {
      assertNull(parseCodesignTeam("TeamIdentifier=${team}"), team)
    }
  }

  @Test
  fun `requirement has the Apple anchor, the Developer ID fields and the team`() {
    assertEquals("anchor apple generic and certificate 1[field.1.2.840.113635.100.6.2.6] " +
                 "and certificate leaf[field.1.2.840.113635.100.6.1.13] and certificate leaf[subject.OU] = \"2ZEFAR8TH3\"",
                 macCodeRequirement(TEAM))
  }

  @Test
  fun `team with another character does not reach the requirement`() {
    for (team in listOf("2ZEFAR8TH\"", "2ZEFAR8TH)", "2ZEFAR 8TH", "2ZEFAR8TH\n", "")) {
      assertThrows(IllegalArgumentException::class.java, { macCodeRequirement(team) }, team)
    }
  }

  @Test
  fun `dev property turns the signature check off`() {
    val app = tempDir.resolve("Missing.app")
    assertTrue(isTrustedMacApp(app, indicator(), allowUnsigned = true, runningTeam = { error("the check is off") }))
  }

  @Test
  fun `running IDE with no team fails the signature check`() {
    val app = tempDir.resolve("Missing.app")
    val error = assertThrows(MigrationInstallException::class.java) {
      isTrustedMacApp(app, indicator(), allowUnsigned = false, runningTeam = { null })
    }
    assertEquals(IdeBundle.message("updates.migration.error.install"), error.userMessage)
    assertEquals(MigrationInstallFailure.SIGNATURE, error.kind)
  }

  @Test
  fun `existing application that fails the signature check stays unchanged`() {
    val applications = tempDir.resolve("Applications").createDirectory()
    val target = existingApp(applications)
    val before = snapshot(target)
    var checked: Path? = null
    val error = assertThrows(MigrationInstallException::class.java) {
      installMountedApp(mountedApp(), applications, "JB", indicator(), copy = { _, _ -> error("no copy") }) {
        checked = it
        false
      }
    }
    assertEquals(IdeBundle.message("updates.migration.error.exists", target.toString()), error.userMessage)
    assertEquals(MigrationInstallFailure.ALREADY_EXISTS, error.kind)
    assertEquals(target, checked)
    assertEquals(before, snapshot(target))
    assertEquals(listOf(target), applications.listDirectoryEntries())
  }

  @Test
  fun `check that cannot run gives the install error for an existing application`() {
    val applications = tempDir.resolve("Applications").createDirectory()
    val target = existingApp(applications)
    val before = snapshot(target)
    val error = assertThrows(MigrationInstallException::class.java) {
      installMountedApp(mountedApp(), applications, "JB", indicator(), copy = { _, _ -> error("no copy") }) {
        throw MigrationInstallException(MigrationInstallFailure.SIGNATURE, IdeBundle.message("updates.migration.error.install"),
                                        "the running IDE has no team ID")
      }
    }
    assertEquals(IdeBundle.message("updates.migration.error.install"), error.userMessage)
    assertEquals(before, snapshot(target))
  }

  @Test
  fun `existing application with another product code is not checked`() {
    val applications = tempDir.resolve("Applications").createDirectory()
    val target = existingApp(applications, productCode = "GO")
    val before = snapshot(target)
    var checked = false
    val error = assertThrows(MigrationInstallException::class.java) {
      installMountedApp(mountedApp(), applications, "JB", indicator(), copy = { _, _ -> error("no copy") }) {
        checked = true
        true
      }
    }
    assertEquals(IdeBundle.message("updates.migration.error.exists", target.toString()), error.userMessage)
    assertEquals(MigrationInstallFailure.ALREADY_EXISTS, error.kind)
    assertFalse(checked)
    assertEquals(before, snapshot(target))
  }

  @Test
  fun `installed application gives no download and no mount`() {
    val applications = tempDir.resolve("Applications").createDirectory()
    val target = existingApp(applications)
    val texts = mutableListOf<String?>()
    val indicator = object : EmptyProgressIndicatorBase(ModalityState.nonModal()) {
      override fun setText(text: String?) {
        texts.add(text)
      }
      override fun cancel() {}
      override fun isCanceled(): Boolean = false
    }
    val result = installMacApp(applications, "JB", indicator, isTrusted = { true },
                               download = { error("no download") }, installImage = { error("no mount") })
    assertEquals(target, result)
    assertEquals(listOf(IdeBundle.message("updates.migration.progress.verify")), texts)
  }

  @Test
  fun `no installed application gives the download and the install`() {
    val applications = tempDir.resolve("Applications").createDirectory()
    val dmg = tempDir.resolve("distribution.dmg")
    val installed = applications.resolve(APP_NAME)
    var mounted: Path? = null
    val result = installMacApp(applications, "JB", indicator(), isTrusted = { true },
                               download = { dmg }, installImage = { mounted = it; installed })
    assertEquals(installed, result)
    assertEquals(dmg, mounted)
  }

  @Test
  fun `application with another product code is not a match`() {
    val applications = tempDir.resolve("Applications").createDirectory()
    val other = existingApp(applications, productCode = "GO")
    val before = snapshot(other)
    var checked = false
    assertNull(findInstalledMacApp(applications, "JB") { checked = true; true })
    assertFalse(checked)
    assertEquals(before, snapshot(other))
  }

  @Test
  fun `application that fails the signature check is not a match and stays unchanged`() {
    val applications = tempDir.resolve("Applications").createDirectory()
    val target = existingApp(applications)
    val before = snapshot(target)
    var downloaded = false
    var checked: Path? = null
    val installed = applications.resolve("Installed.app")
    val result = installMacApp(applications, "JB", indicator(), isTrusted = { checked = it; false },
                               download = { downloaded = true; tempDir }, installImage = { installed })
    assertEquals(installed, result)
    assertTrue(downloaded)
    assertEquals(target, checked)
    assertEquals(before, snapshot(target))
  }

  @Test
  fun `from two matches the last file name wins`() {
    val applications = tempDir.resolve("Applications").createDirectory()
    val first = existingApp(applications, name = "A.app")
    val last = existingApp(applications, name = "B.app")
    assertEquals(last, findInstalledMacApp(applications, "JB") { true })
    assertEquals(first, findInstalledMacApp(applications, "JB") { it != last })
  }

  @Test
  fun `missing applications folder gives the download`() {
    val applications = tempDir.resolve("Applications")
    var downloaded = false
    installMacApp(applications, "JB", indicator(), isTrusted = { true },
                  download = { downloaded = true; tempDir }, installImage = { it })
    assertTrue(downloaded)
  }

  @Test
  fun `symbolic link to an application is not a match`() {
    IoTestUtil.assumeSymLinkCreationIsSupported()
    val applications = tempDir.resolve("Applications").createDirectory()
    applications.resolve(APP_NAME).createSymbolicLinkPointingTo(existingApp(tempDir.resolve("elsewhere").createDirectory()))
    assertNull(findInstalledMacApp(applications, "JB") { true })
  }

  @Test
  fun `copy goes into a partial folder of the call with no application name`() {
    val applications = tempDir.resolve("Applications").createDirectory()
    var copied: Path? = null
    var checked: Path? = null
    val result = installMountedApp(fullApp(), applications, "JB", indicator(), copy = { from, to -> copied = to; copyTree(from, to) }) {
      checked = it
      true
    }
    assertEquals(applications.resolve(APP_NAME), result)
    val copy = copied!!
    assertEquals(applications, copy.parent.parent)
    assertTrue(copy.parent.name.startsWith(".migration-partial-"))
    assertFalse(copy.name.endsWith(".app"))
    assertEquals(copy, checked)
    assertEquals(listOf(result), applications.listDirectoryEntries())
  }

  @Test
  fun `second install during the copy of the first one gives one complete application`() {
    val applications = tempDir.resolve("Applications").createDirectory()
    val source = fullApp()
    val target = applications.resolve(APP_NAME)
    var second: Path? = null
    val first = installMountedApp(source, applications, "JB", indicator(), copy = { from, to ->
      val half = to.resolve("Contents/half").also { it.parent.createDirectories(); it.writeText("the first copy") }
      second = installMountedApp(source, applications, "JB", indicator(), copy = { from2, to2 -> copyTree(from2, to2) }) { true }
      assertTrue(half.exists())
      copyTree(from, to)
    }) { true }
    assertEquals(target, first)
    assertEquals(target, second)
    assertEquals(snapshot(source), snapshot(target))
    assertEquals(listOf(target), applications.listDirectoryEntries())
  }

  @Test
  fun `application that appears during the copy is used after the check`() {
    val applications = tempDir.resolve("Applications").createDirectory()
    val target = applications.resolve(APP_NAME)
    val checked = mutableListOf<Path>()
    val result = installMountedApp(fullApp(), applications, "JB", indicator(), copy = { from, to ->
      copyTree(from, to)
      existingApp(applications)
    }) {
      checked.add(it)
      true
    }
    assertEquals(target, result)
    assertEquals(target, checked.last())
    assertEquals(listOf(target), applications.listDirectoryEntries())
  }

  @Test
  fun `other application that appears during the copy gives the exists error and stays unchanged`() {
    val applications = tempDir.resolve("Applications").createDirectory()
    val target = applications.resolve(APP_NAME)
    var before: Map<String, String?>? = null
    val error = assertThrows(MigrationInstallException::class.java) {
      installMountedApp(fullApp(), applications, "JB", indicator(), copy = { from, to ->
        copyTree(from, to)
        before = snapshot(existingApp(applications, productCode = "GO"))
      }) { true }
    }
    assertEquals(IdeBundle.message("updates.migration.error.exists", target.toString()), error.userMessage)
    assertEquals(MigrationInstallFailure.ALREADY_EXISTS, error.kind)
    assertEquals(before, snapshot(target))
    assertEquals(listOf(target), applications.listDirectoryEntries())
  }

  @Test
  fun `failure and cancel of the copy leave no partial folder`() {
    val applications = tempDir.resolve("Applications").createDirectory()
    val failure = MigrationInstallException(MigrationInstallFailure.INSTALL, IdeBundle.message("updates.migration.error.install"),
                                            "ditto failed")
    val error = assertThrows(MigrationInstallException::class.java) {
      installMountedApp(fullApp(), applications, "JB", indicator(), copy = { _, to -> to.createDirectories(); throw failure }) { true }
    }
    assertEquals(failure, error)
    assertEquals(emptyList<Path>(), applications.listDirectoryEntries())
    assertThrows(ProcessCanceledException::class.java) {
      installMountedApp(fullApp("mount2"), applications, "JB", indicator(), copy = { _, to -> to.createDirectories(); throw ProcessCanceledException() }) { true }
    }
    assertEquals(emptyList<Path>(), applications.listDirectoryEntries())
  }

  @Test
  fun `copy that fails the signature check leaves no partial folder`() {
    val applications = tempDir.resolve("Applications").createDirectory()
    val error = assertThrows(MigrationInstallException::class.java) {
      installMountedApp(fullApp(), applications, "JB", indicator(), copy = { from, to -> copyTree(from, to) }) { false }
    }
    assertEquals(IdeBundle.message("updates.migration.error.install"), error.userMessage)
    assertEquals(MigrationInstallFailure.SIGNATURE, error.kind)
    assertEquals(emptyList<Path>(), applications.listDirectoryEntries())
  }

  @Test
  fun `partial folder older than a day is deleted and a new one stays`() {
    val applications = tempDir.resolve("Applications").createDirectory()
    val twoDaysAgo = FileTime.fromMillis(System.currentTimeMillis() - 2 * 24 * 60 * 60 * 1000L)
    val old = applications.resolve(".migration-partial-old").also { it.resolve("Unified IDE.app.partial").createDirectories() }
    val oldFixedName = applications.resolve(".Unified IDE.app.partial").createDirectories()
    Files.setLastModifiedTime(old, twoDaysAgo)
    Files.setLastModifiedTime(oldFixedName, twoDaysAgo)
    val live = applications.resolve(".migration-partial-live").createDirectories()
    installMountedApp(fullApp(), applications, "JB", indicator(), copy = { from, to -> copyTree(from, to) }) { true }
    assertFalse(old.exists())
    assertTrue(live.exists())
    assertTrue(oldFixedName.exists())
  }

  @Test
  fun `installed application keeps the mode of the copy`() {
    IoTestUtil.assumeUnix()
    val applications = tempDir.resolve("Applications").createDirectory()
    val mode = PosixFilePermissions.fromString("rwxr-x---")
    val result = installMountedApp(fullApp(), applications, "JB", indicator(), copy = { from, to ->
      copyTree(from, to)
      to.setPosixFilePermissions(mode)
    }) { true }
    assertEquals(mode, result.getPosixFilePermissions())
  }

  private fun mountedApp(): Path = tempDir.resolve("mount").createDirectory().resolve(APP_NAME).also { writeProductInfo(it) }

  private fun fullApp(mount: String = "mount"): Path =
    tempDir.resolve(mount).createDirectory().resolve(APP_NAME).also {
      writeProductInfo(it)
      it.resolve("Contents/MacOS").createDirectories().resolve("light").writeText("the launcher")
    }

  private fun copyTree(source: Path, target: Path) {
    Files.walk(source).use { paths ->
      for (path in paths.toList()) {
        val copy = target.resolve(source.relativize(path).toString())
        if (Files.isDirectory(path)) copy.createDirectories() else Files.copy(path, copy, StandardCopyOption.REPLACE_EXISTING)
      }
    }
  }

  private fun existingApp(applications: Path, productCode: String = "JB", name: String = APP_NAME): Path {
    val app = applications.resolve(name)
    writeProductInfo(app, productCode)
    app.resolve("Contents/MacOS").createDirectories().resolve("light").writeText("the launcher")
    return app
  }

  private fun downloadFile(url: String, workDir: Path, indicator: ProgressIndicator): Path =
    downloadAndVerify(url, workDir, indicator,
                      isAllowedUrl = { isAllowedContentUrl(it, allowFileUrls = true) },
                      isAllowedFinalUrl = { isAllowedFinalContentUrl(it, allowFileUrls = true) })

  private fun source(): Path = tempDir.resolve("unified-ide-271.2227-aarch64.dmg").apply { writeBytes(ByteArray(100_000) { it.toByte() }) }

  private fun indicator(): EmptyProgressIndicator = EmptyProgressIndicator(ModalityState.nonModal())

  private fun checksumOf(source: Path): Path = source.resolveSibling("${source.fileName}.sha256")

  private fun workDir(): Path = tempDir.resolve("work").createDirectory()

  private fun url(source: Path): String = source.toUri().toString()

  private fun assertChecksumError(kind: MigrationInstallFailure, action: () -> Unit) {
    val error = assertThrows(MigrationInstallException::class.java) { action() }
    assertEquals(IdeBundle.message("updates.migration.error.checksum"), error.userMessage)
    assertEquals(kind, error.kind)
  }
}
