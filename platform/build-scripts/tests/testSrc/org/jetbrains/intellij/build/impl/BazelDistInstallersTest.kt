// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.entry
import org.jetbrains.intellij.build.JetBrainsRuntimeDistribution
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.LibcImpl
import org.jetbrains.intellij.build.LinuxLibcImpl
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.ResolvedDownload
import org.jetbrains.intellij.build.impl.sbom.SoftwareBillOfMaterialsImpl
import org.jetbrains.intellij.build.impl.sbom.resolveRuntimeArchiveChecksums
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

private const val APP_INFO_MODULE = "intellij.product.customization"
private const val PLUGIN_MODULE = "intellij.my.plugin"
private const val CONTENT_MODULE = "intellij.my.plugin.optional"

class BazelDistInstallersTest {
  @Test
  fun `the platform token names the OS as Bazel does`() {
    assertThat(bazelDistPlatform(OsFamily.MACOS, JvmArchitecture.aarch64)).isEqualTo("darwin_aarch64")
    assertThat(bazelDistPlatform(OsFamily.LINUX, JvmArchitecture.x64)).isEqualTo("linux_x64")
    assertThat(bazelDistPlatform(OsFamily.WINDOWS, JvmArchitecture.aarch64)).isEqualTo("windows_aarch64")
  }

  @Test
  fun `Linux exports skip staging and export home resolves Contents on macOS`(@TempDir tempDir: Path) {
    val macExport = BazelDistExport(
      os = OsFamily.MACOS,
      arch = JvmArchitecture.aarch64,
      libc = org.jetbrains.intellij.build.MacLibcImpl.DEFAULT,
      export = tempDir.resolve("mac.dist"),
      layout = tempDir.resolve("mac.json"),
      content = tempDir.resolve("mac-content.json"),
      productInfoWithoutRuntime = tempDir.resolve("mac-pi.json"),
    )
    val linuxExport = BazelDistExport(
      os = OsFamily.LINUX,
      arch = JvmArchitecture.x64,
      libc = org.jetbrains.intellij.build.LinuxLibcImpl.GLIBC,
      export = tempDir.resolve("linux.dist"),
      layout = tempDir.resolve("linux.json"),
      content = tempDir.resolve("linux-content.json"),
      productInfoWithoutRuntime = tempDir.resolve("linux-pi.json"),
      linuxArchive = tempDir.resolve("linux.tar.gz"),
    )
    val windowsExport = BazelDistExport(
      os = OsFamily.WINDOWS,
      arch = JvmArchitecture.x64,
      libc = org.jetbrains.intellij.build.WindowsLibcImpl.DEFAULT,
      export = tempDir.resolve("win.dist"),
      layout = tempDir.resolve("win.json"),
      content = tempDir.resolve("win-content.json"),
      productInfoWithoutRuntime = tempDir.resolve("win-pi.json"),
    )

    assertThat(bazelExportHome(macExport)).isEqualTo(tempDir.resolve("mac.dist/Contents"))
    assertThat(bazelExportHome(linuxExport)).isEqualTo(tempDir.resolve("linux.dist"))
    assertThat(bazelExportHome(windowsExport)).isEqualTo(tempDir.resolve("win.dist"))

    assertThat(needsStagedHome(linuxExport)).isFalse()
    assertThat(needsStagedHome(macExport)).isTrue()
    val macWithZip = BazelDistExport(
      os = OsFamily.MACOS,
      arch = JvmArchitecture.aarch64,
      libc = org.jetbrains.intellij.build.MacLibcImpl.DEFAULT,
      export = tempDir.resolve("mac.dist"),
      layout = tempDir.resolve("mac.json"),
      content = tempDir.resolve("mac-content.json"),
      productInfoWithoutRuntime = tempDir.resolve("mac-pi.json"),
      macZip = tempDir.resolve("mac.zip"),
    )
    assertThat(needsStagedHome(macWithZip)).isFalse()
    assertThat(needsStagedHome(macWithZip, needMacWithoutRuntime = true)).isTrue()
    val macWithBothZips = BazelDistExport(
      os = OsFamily.MACOS,
      arch = JvmArchitecture.aarch64,
      libc = org.jetbrains.intellij.build.MacLibcImpl.DEFAULT,
      export = tempDir.resolve("mac.dist"),
      layout = tempDir.resolve("mac.json"),
      content = tempDir.resolve("mac-content.json"),
      productInfoWithoutRuntime = tempDir.resolve("mac-pi.json"),
      macZip = tempDir.resolve("mac.zip"),
      macZipWithoutRuntime = tempDir.resolve("mac-no-jdk.zip"),
    )
    assertThat(needsStagedHome(macWithBothZips, needMacWithoutRuntime = true)).isFalse()

    assertThat(needsStagedHome(windowsExport)).isTrue()
    val windowsWithZip = BazelDistExport(
      os = OsFamily.WINDOWS,
      arch = JvmArchitecture.x64,
      libc = org.jetbrains.intellij.build.WindowsLibcImpl.DEFAULT,
      export = tempDir.resolve("win.dist"),
      layout = tempDir.resolve("win.json"),
      content = tempDir.resolve("win-content.json"),
      productInfoWithoutRuntime = tempDir.resolve("win-pi.json"),
      windowsZip = tempDir.resolve("win.zip"),
    )
    assertThat(needsStagedHome(windowsWithZip)).isTrue()
    assertThat(needsStagedHome(windowsWithZip, skipWindowsExeInstaller = true)).isFalse()
    assertThat(needsStagedHome(windowsWithZip, skipWindowsExeInstaller = true, needWindowsWithoutRuntime = true)).isTrue()
    val windowsWithZipAndExe = BazelDistExport(
      os = OsFamily.WINDOWS,
      arch = JvmArchitecture.x64,
      libc = org.jetbrains.intellij.build.WindowsLibcImpl.DEFAULT,
      export = tempDir.resolve("win.dist"),
      layout = tempDir.resolve("win.json"),
      content = tempDir.resolve("win-content.json"),
      productInfoWithoutRuntime = tempDir.resolve("win-pi.json"),
      windowsZip = tempDir.resolve("win.zip"),
      windowsExe = tempDir.resolve("win.exe"),
      windowsUninstaller = tempDir.resolve("Uninstall.exe"),
    )
    assertThat(needsStagedHome(windowsWithZipAndExe)).isFalse()
    assertThat(needsStagedHome(windowsWithZipAndExe, needWindowsWithoutRuntime = true)).isTrue()
    val windowsWithAllArtifacts = BazelDistExport(
      os = OsFamily.WINDOWS,
      arch = JvmArchitecture.x64,
      libc = org.jetbrains.intellij.build.WindowsLibcImpl.DEFAULT,
      export = tempDir.resolve("win.dist"),
      layout = tempDir.resolve("win.json"),
      content = tempDir.resolve("win-content.json"),
      productInfoWithoutRuntime = tempDir.resolve("win-pi.json"),
      windowsZip = tempDir.resolve("win.zip"),
      windowsZipWithoutRuntime = tempDir.resolve("win-no-jbr.zip"),
      windowsExe = tempDir.resolve("win.exe"),
      windowsUninstaller = tempDir.resolve("Uninstall.exe"),
    )
    assertThat(needsStagedHome(windowsWithAllArtifacts, needWindowsWithoutRuntime = true)).isFalse()
  }

  @Test
  fun `the content of an export names each jar with its modules, without the frontend-only plugins`(@TempDir tempDir: Path) {
    val content = readBazelDistContent(writeLayout(tempDir.resolve("layout.json"), LAYOUT))

    assertThat(content.core.mainModule).isEqualTo(APP_INFO_MODULE)
    assertThat(content.bundledPlugins.map { it.mainModule }).containsExactly(PLUGIN_MODULE)
    assertThat(content.jarModules()).containsExactly(
      entry("lib/product.jar", listOf(APP_INFO_MODULE)),
      entry("lib/util.jar", listOf("intellij.platform.util")),
      entry("lib/util_rt.jar", emptyList()),
      entry("plugins/my/lib/modules/optional.jar", listOf(CONTENT_MODULE)),
      entry("plugins/my/lib/my.jar", listOf(PLUGIN_MODULE)),
    )
    assertThat(content.moduleNames().toList()).containsExactly(APP_INFO_MODULE, "intellij.platform.util", PLUGIN_MODULE, CONTENT_MODULE)
    assertThat(content.bundledPlugins.single().entries.filter { it.kind == BazelDistContentEntry.Kind.MODULE_LIBRARY }.map { Triple(it.name, it.path, it.libraryFile) })
      .containsExactly(Triple(PLUGIN_MODULE, "plugins/my/lib/my.jar", "kmermaid-0.7.2.jar"))
    assertThat(content.core.entries.filter { it.kind == BazelDistContentEntry.Kind.PROJECT_LIBRARY }.map { it.libraryFile }).containsOnlyNulls()
  }

  @Test
  fun `the content of an export starts with the core plugin`(@TempDir tempDir: Path) {
    val layout = """{"plugins": [{"descriptorModule": "$PLUGIN_MODULE", "additionalFrontendOnlyPlugin": false, "entries": [""" +
                 """{"kind": "module", "name": "$PLUGIN_MODULE", "path": "plugins/my/lib/my.jar", "relativeOutputFile": "my.jar"}]}]}"""
    assertThatThrownBy { readBazelDistContent(writeLayout(tempDir.resolve("layout.json"), layout)) }
      .hasMessageContaining("is not the core plugin")
  }

  @Test
  fun `the manifest of the published plugins names the zip of each line of the index`(@TempDir tempDir: Path) {
    val manifest = tempDir.resolve("published.tsv")
    manifest.writeText(
      "intellij.nativeDebug.plugin\tnativeDebug\tdarwin_aarch64\tauto-uploading/nativeDebug-271.1.0-mac-arm64.zip\n" +
      "intellij.platform.scratch.plugin\tplatform-scratch\t\tplatform-scratch-271.1.0.zip\n\n"
    )
    assertThat(readPublishedPluginManifest(manifest).map { listOf(it.module, it.directory, it.platform, it.path) }).containsExactly(
      listOf("intellij.nativeDebug.plugin", "nativeDebug", "darwin_aarch64", "auto-uploading/nativeDebug-271.1.0-mac-arm64.zip"),
      listOf("intellij.platform.scratch.plugin", "platform-scratch", "", "platform-scratch-271.1.0.zip"),
    )

    manifest.writeText("intellij.python.plugin\tpython\t\n")
    assertThatThrownBy { readPublishedPluginManifest(manifest) }.hasMessageContaining("has 3 fields, not 4")
  }

  @Test
  fun `resolving published plugin zips verifies repository indexes, zip existence, and path traversal`(@TempDir tempDir: Path) {
    val repo = tempDir.resolve("repository").createDirectories()
    repo.resolve("plugins.xml").writeText("<plugin-repository/>")
    val autoUploading = repo.resolve("auto-uploading").createDirectories()
    autoUploading.resolve("plugins.xml").writeText("<plugin-repository/>")
    val nativeZip = autoUploading.resolve("nativeDebug-271.1.0-mac-arm64.zip").apply { writeBytes(byteArrayOf(0x50, 0x4B, 0x05, 0x06)) }
    val scratchZip = repo.resolve("platform-scratch-271.1.0.zip").apply { writeBytes(byteArrayOf(0x50, 0x4B, 0x05, 0x06)) }

    val valid = listOf(
      PublishedPluginZip("intellij.nativeDebug.plugin", "nativeDebug", "darwin_aarch64", "auto-uploading/nativeDebug-271.1.0-mac-arm64.zip"),
      PublishedPluginZip("intellij.platform.scratch.plugin", "platform-scratch", "", "platform-scratch-271.1.0.zip"),
    )
    assertThat(resolvePublishedPluginZips(repo, valid).map { it.second }).containsExactly(nativeZip.toAbsolutePath().normalize(), scratchZip.toAbsolutePath().normalize())

    assertThatThrownBy {
      resolvePublishedPluginZips(repo, listOf(PublishedPluginZip(PLUGIN_MODULE, "my", "", "../escape.zip")))
    }.hasMessageContaining("must not traverse directories")

    assertThatThrownBy {
      resolvePublishedPluginZips(repo, listOf(PublishedPluginZip(PLUGIN_MODULE, "my", "", "auto-uploading/../../escape.zip")))
    }.hasMessageContaining("must not traverse directories")

    assertThatThrownBy {
      resolvePublishedPluginZips(repo, listOf(PublishedPluginZip(PLUGIN_MODULE, "my", "", "/abs.zip")))
    }.hasMessageContaining("clean relative slash path")

    assertThatThrownBy {
      resolvePublishedPluginZips(repo, listOf(PublishedPluginZip(PLUGIN_MODULE, "my", "", "missing.zip")))
    }.hasMessageContaining("does not exist")

    val emptyZip = repo.resolve("empty.zip").apply { writeBytes(ByteArray(0)) }
    assertThatThrownBy {
      resolvePublishedPluginZips(repo, listOf(PublishedPluginZip(PLUGIN_MODULE, "my", "", emptyZip.fileName.toString())))
    }.hasMessageContaining("is empty")

    assertThatThrownBy {
      resolvePublishedPluginZips(repo, listOf(valid[1], valid[1]))
    }.hasMessageContaining("more than once")

    val outsideZip = tempDir.resolve("outside.zip").apply { writeBytes(byteArrayOf(0x50, 0x4B, 0x05, 0x06)) }
    Files.createSymbolicLink(repo.resolve("link.zip"), outsideZip)
    assertThatThrownBy {
      resolvePublishedPluginZips(repo, listOf(PublishedPluginZip(PLUGIN_MODULE, "my", "", "link.zip")))
    }.hasMessageContaining("resolves outside")

    val incompleteRepo = tempDir.resolve("incomplete").createDirectories()
    incompleteRepo.resolve("plugins.xml").writeText("<plugin-repository/>")
    assertThatThrownBy { resolvePublishedPluginZips(incompleteRepo, emptyList()) }
      .hasMessageContaining("auto-uploading/plugins.xml")
  }

  @Test
  fun `the inputs manifest names each export in the order of the supported distributions`(@TempDir tempDir: Path) {
    val runfiles = tempDir.resolve("runfiles")
    runfiles.resolve("_main/build/light_installer_launch_darwin_aarch64.metadata/Contents").createDirectories()
    runfiles.resolve("_main/build/light_installer_launch_darwin_aarch64.metadata/Contents/local-layout.json").writeText("{}")
    runfiles.resolve("_main/build/light_installer_launch_linux_x64.metadata").createDirectories()
    runfiles.resolve("_main/build/light_installer_launch_windows_x64.metadata").createDirectories()
    val manifest = tempDir.resolve("inputs.json")
    manifest.writeText("""
      {
        "distTool": "_main/build/dist-tools/bins/dist/dist_opt",
        "artifacts": "_main/build/light_installer_artifacts",
        "exports": [
          {"platform": "darwin_aarch64", "export": "_main/build/darwin.dist", "launch": "_main/build/light_installer_launch_darwin_aarch64.metadata", "content": "_main/build/darwin.json", "productInfoWithoutRuntime": "_main/build/darwin-product-info.json", "macZip": "_main/build/darwin.mac.zip", "macZipWithoutRuntime": "_main/build/darwin-no-jdk.mac.zip", "runtimeChecksums": "+platform_downloads+jbr_runtime_darwin_aarch64_extracted/archive-checksums.json"},
          {"platform": "linux_x64", "export": "_main/build/linux.dist", "launch": "_main/build/light_installer_launch_linux_x64.metadata", "content": "_main/build/linux.json", "productInfoWithoutRuntime": "_main/build/linux-product-info.json", "linuxArchive": "_main/build/linux.tar.gz", "runtimeChecksums": "+platform_downloads+jbr_runtime_linux_x64_extracted/archive-checksums.json"},
          {"platform": "windows_x64", "export": "_main/build/win.dist", "launch": "_main/build/light_installer_launch_windows_x64.metadata", "content": "_main/build/win.json", "productInfoWithoutRuntime": "_main/build/win-product-info.json", "windowsZip": "_main/build/win.zip", "windowsZipWithoutRuntime": "_main/build/win-no-jbr.zip", "windowsExe": "_main/build/win.exe", "windowsUninstaller": "_main/build/win.Uninstall.exe"}
        ],
        "publishedPlugins": "_main/build/light_installer_published_plugins"
      }
    """.trimIndent())

    val inputs = readBazelDistInstallerInputs(manifest) { runfiles.resolve(it) }

    assertThat(inputs.exports.map { bazelDistPlatform(it.os, it.arch) }).containsExactly("windows_x64", "darwin_aarch64", "linux_x64")
    val (win, mac, linux) = inputs.exports
    assertThat(mac.layout).isEqualTo(runfiles.resolve("_main/build/light_installer_launch_darwin_aarch64.metadata/Contents/local-layout.json"))
    assertThat(mac.linuxArchive).isNull()
    assertThat(mac.macZip).isEqualTo(runfiles.resolve("_main/build/darwin.mac.zip"))
    assertThat(mac.macZipWithoutRuntime).isEqualTo(runfiles.resolve("_main/build/darwin-no-jdk.mac.zip"))
    assertThat(mac.runtimeChecksums).isEqualTo(runfiles.resolve("+platform_downloads+jbr_runtime_darwin_aarch64_extracted/archive-checksums.json"))
    assertThat(mac.productInfoWithoutRuntime).isEqualTo(runfiles.resolve("_main/build/darwin-product-info.json"))
    assertThat(linux.layout).isEqualTo(runfiles.resolve("_main/build/light_installer_launch_linux_x64.metadata/local-layout.json"))
    assertThat(linux.linuxArchive).isEqualTo(runfiles.resolve("_main/build/linux.tar.gz"))
    assertThat(linux.runtimeChecksums).isEqualTo(runfiles.resolve("+platform_downloads+jbr_runtime_linux_x64_extracted/archive-checksums.json"))
    assertThat(win.windowsZip).isEqualTo(runfiles.resolve("_main/build/win.zip"))
    assertThat(win.runtimeChecksums).isNull()
    assertThat(win.windowsZipWithoutRuntime).isEqualTo(runfiles.resolve("_main/build/win-no-jbr.zip"))
    assertThat(win.windowsExe).isEqualTo(runfiles.resolve("_main/build/win.exe"))
    assertThat(win.windowsUninstaller).isEqualTo(runfiles.resolve("_main/build/win.Uninstall.exe"))
    assertThat(inputs.distTool).isEqualTo(runfiles.resolve("_main/build/dist-tools/bins/dist/dist_opt"))
    assertThat(inputs.artifacts).isEqualTo(runfiles.resolve("_main/build/light_installer_artifacts"))
    assertThat(inputs.publishedPlugins).isEqualTo(runfiles.resolve("_main/build/light_installer_published_plugins"))

    manifest.writeText("""{"distTool": "_main/dist", "exports": [{"platform": "linux_x64", "export": "a", "launch": "b", "content": "c"}]}""")
    assertThatThrownBy { readBazelDistInstallerInputs(manifest) { runfiles.resolve(it) } }.hasMessageContaining("has no 'productInfoWithoutRuntime'")

    manifest.writeText("""{"distTool": "_main/dist", "exports": [{"platform": "linux_x64", "export": "a", "launch": "b", "content": "c", "productInfoWithoutRuntime": "d"}]}""")
    assertThatThrownBy { readBazelDistInstallerInputs(manifest) { runfiles.resolve(it) } }.hasMessageContaining("has no 'linuxArchive'")

    manifest.writeText("""{"distTool": "_main/dist", "exports": [], "publishedPlugins": "_main/published"}""")
    assertThat(readBazelDistInstallerInputs(manifest) { runfiles.resolve(it) }.publishedPlugins).isEqualTo(runfiles.resolve("_main/published"))
  }

  @Test
  fun `the bill of materials maps the label of a library entry to its library in the project model`() {
    fun library(target: String, vararg jarTargets: String) =
      BazelTargetsInfo.LibraryDescription(target = target, jars = emptyList(), jarTargets = jarTargets.toList(), sourceJars = emptyList())

    fun module(vararg libraries: Pair<String, BazelTargetsInfo.LibraryDescription>) = BazelTargetsInfo.TargetsFileModuleDescription(
      productionTargets = emptyList(), productionJars = emptyList(), testTargets = emptyList(), testJars = emptyList(), moduleLibraries = mapOf(*libraries),
    )

    val index = JpsLibraryIndex(BazelTargetsInfo.TargetsFile(
      modules = mapOf(
        "m.a" to module("shared" to library("@lib//:m-a-shared", "@lib//:shared.jar")),
        "m.b" to module("shared" to library("@lib//:m-b-shared", "@lib//:shared.jar"), "own" to library("@lib//:m-b-own", "@lib//:own.jar")),
      ),
      projectLibraries = mapOf("kotlin-stdlib" to library("@lib//:kotlin-stdlib", "@lib//:kotlin-stdlib.jar")),
      pluginDistributionTargets = emptyMap(),
    ))
    fun map(label: String, jarModules: List<String> = emptyList()): Pair<BazelDistContentEntry.Kind, String> {
      val entry = BazelDistContentEntry(kind = BazelDistContentEntry.Kind.PROJECT_LIBRARY, name = "lib.id", path = "lib/x.jar", libraryFile = "x.jar", label = label)
      val mapped = index.jpsEntry(entry, label, jarModules)
      assertThat(listOf(mapped.path, mapped.libraryFile, mapped.label)).containsExactly("lib/x.jar", "x.jar", label)
      return mapped.kind to mapped.name
    }

    // The label of the container, then the label of a jar of one library.
    assertThat(map("@lib//:kotlin-stdlib")).isEqualTo(BazelDistContentEntry.Kind.PROJECT_LIBRARY to "kotlin-stdlib")
    assertThat(map("@lib//:m-b-own")).isEqualTo(BazelDistContentEntry.Kind.MODULE_LIBRARY to "m.b")
    assertThat(map("@lib//:kotlin-stdlib.jar")).isEqualTo(BazelDistContentEntry.Kind.PROJECT_LIBRARY to "kotlin-stdlib")
    // A jar of several libraries resolves to the module library of a module of the same jar.
    assertThat(map("@lib//:shared.jar", listOf("m.b"))).isEqualTo(BazelDistContentEntry.Kind.MODULE_LIBRARY to "m.b")
    assertThatThrownBy { map("@lib//:shared.jar", listOf("m.c")) }.hasMessageContaining("belongs to 2 libraries")
    assertThatThrownBy { map("@lib//:unknown") }.hasMessageContaining("is not in bazel-targets.json")
  }

  @Test
  fun `runtime archive checksums are parsed and validated`(@TempDir tempDir: Path) {
    val file = tempDir.resolve("archive-checksums.json")
    val sha256 = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
    val sha1 = "a94a8fe5ccb19ba61c4c0873d391e987982fbbd3"
    file.writeText("""{"archiveName": "jbr-25.0.5.1-linux-x64-b765.38.tar.gz", "sha256": "${sha256.uppercase()}", "sha1": "${sha1.uppercase()}"}""")

    val checksums = readRuntimeArchiveChecksums(file)
    assertThat(checksums.archiveName).isEqualTo("jbr-25.0.5.1-linux-x64-b765.38.tar.gz")
    assertThat(checksums.sha256sum).isEqualTo(sha256)
    assertThat(checksums.sha1sum).isEqualTo(sha1)

    file.writeText("""{"archiveName": "jbr.tar.gz", "sha256": "short", "sha1": "$sha1"}""")
    assertThatThrownBy { readRuntimeArchiveChecksums(file) }.hasMessageContaining("Invalid SHA-256")

    file.writeText("""{"archiveName": "jbr.tar.gz", "sha256": "$sha256", "sha1": "short"}""")
    assertThatThrownBy { readRuntimeArchiveChecksums(file) }.hasMessageContaining("Invalid SHA-1")
  }

  @Test
  fun `SBOM uses precomputed JBR checksums without downloading and falls back on archive name mismatch`(@TempDir tempDir: Path) {
    val fallbackFile = tempDir.resolve("fallback.tar.gz").apply { writeText("test") }
    var resolveArchiveCalls = 0
    val stubRuntime = object : BundledRuntime {
      override val prefix: String = "jbr-"
      override val build: String = "25.0.5.1b765.38"
      override fun getHomeForCurrentOsAndArch(): Path = error("unused")
      override fun extract(os: OsFamily, arch: JvmArchitecture, libc: LibcImpl, prefix: String): Path = error("unused")
      override fun extractTo(os: OsFamily, arch: JvmArchitecture, libc: LibcImpl, destinationDir: Path) = error("unused")
      override fun downloadUrlFor(os: OsFamily, arch: JvmArchitecture, libc: LibcImpl, prefix: String): String = error("unused")
      override fun resolveArchive(os: OsFamily, arch: JvmArchitecture, libc: LibcImpl, prefix: String): ResolvedDownload {
        resolveArchiveCalls++
        return ResolvedDownload(file = fallbackFile, sha256 = null)
      }
      override fun archiveName(os: OsFamily, arch: JvmArchitecture, libc: LibcImpl, prefix: String, forceVersionWithUnderscores: Boolean): String =
        if (libc == LinuxLibcImpl.MUSL) "jbr-25.0.5.1-linux-musl-x64-b765.38.tar.gz" else "jbr-25.0.5.1-linux-x64-b765.38.tar.gz"
      override fun executableFilesPatterns(os: OsFamily, distribution: JetBrainsRuntimeDistribution): Sequence<String> = emptySequence()
    }

    val precomputed = SoftwareBillOfMaterialsImpl.RuntimeArchiveChecksums(
      archiveName = "jbr-25.0.5.1-linux-x64-b765.38.tar.gz",
      sha256sum = "0".repeat(64),
      sha1sum = "1".repeat(40),
    )
    val resolved = resolveRuntimeArchiveChecksums(
      bundledRuntime = stubRuntime,
      os = OsFamily.LINUX,
      arch = JvmArchitecture.x64,
      libc = LinuxLibcImpl.GLIBC,
      precomputed = mapOf(precomputed.archiveName to precomputed),
    )
    assertThat(resolveArchiveCalls).isEqualTo(0)
    assertThat(resolved.archiveName).isEqualTo(precomputed.archiveName)
    assertThat(resolved.sha256sum).isEqualTo(precomputed.sha256sum)
    assertThat(resolved.sha1sum).isEqualTo(precomputed.sha1sum)

    val fallback = resolveRuntimeArchiveChecksums(
      bundledRuntime = stubRuntime,
      os = OsFamily.LINUX,
      arch = JvmArchitecture.x64,
      libc = LinuxLibcImpl.MUSL,
      precomputed = mapOf(precomputed.archiveName to precomputed),
    )
    assertThat(resolveArchiveCalls).isEqualTo(1)
    assertThat(fallback.archiveName).isEqualTo("jbr-25.0.5.1-linux-musl-x64-b765.38.tar.gz")
    assertThat(fallback.sha256sum).isEqualTo("9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08")
    assertThat(fallback.sha1sum).isEqualTo("a94a8fe5ccb19ba61c4c0873d391e987982fbbd3")
  }
}

/**
 * A runtime module repository layout as Bazel writes it: the core plugin, a bundled plugin with a content module and a module
 * library, and a frontend-only plugin without paths.
 */
private val LAYOUT = """
  {"plugins": [
    {"descriptorModule": "$APP_INFO_MODULE", "additionalFrontendOnlyPlugin": false, "entries": [
      {"kind": "module", "name": "$APP_INFO_MODULE", "path": "lib/product.jar", "relativeOutputFile": "product.jar"},
      {"kind": "module", "name": "intellij.platform.util", "path": "lib/util.jar", "relativeOutputFile": "util.jar"},
      {"kind": "projectLibrary", "name": "kotlinx-coroutines-core", "path": "lib/util.jar", "relativeOutputFile": "util.jar"},
      {"kind": "projectLibrary", "name": "trove", "path": "lib/util_rt.jar", "relativeOutputFile": "util_rt.jar"}
    ]},
    {"descriptorModule": "$PLUGIN_MODULE", "additionalFrontendOnlyPlugin": false, "entries": [
      {"kind": "module", "name": "$PLUGIN_MODULE", "path": "plugins/my/lib/my.jar", "relativeOutputFile": "my.jar"},
      {"kind": "moduleLibrary", "name": "$PLUGIN_MODULE", "path": "plugins/my/lib/my.jar", "relativeOutputFile": "my.jar", "libraryFile": "kmermaid-0.7.2.jar"},
      {"kind": "module", "name": "$CONTENT_MODULE", "path": "plugins/my/lib/modules/optional.jar", "relativeOutputFile": "modules/optional.jar"}
    ]},
    {"descriptorModule": "intellij.frontend.customization", "additionalFrontendOnlyPlugin": true, "entries": [
      {"kind": "module", "name": "intellij.frontend.customization", "relativeOutputFile": "frontend.jar"}
    ]}
  ]}
""".trimIndent()

private fun writeLayout(file: Path, layout: String): Path {
  file.parent.createDirectories()
  file.writeText(layout)
  return file
}
