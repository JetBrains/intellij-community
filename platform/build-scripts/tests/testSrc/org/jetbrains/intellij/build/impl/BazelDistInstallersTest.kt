// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.platform.runtime.repository.RuntimeModuleId
import com.intellij.platform.runtime.repository.RuntimeModuleLoadingRule
import com.intellij.platform.runtime.repository.RuntimeModuleVisibility
import com.intellij.platform.runtime.repository.impl.IncludedRuntimeModuleImpl
import com.intellij.platform.runtime.repository.impl.RuntimePluginHeaderImpl
import com.intellij.platform.runtime.repository.serialization.RawRuntimeModuleDescriptor
import com.intellij.platform.runtime.repository.serialization.RuntimeModuleRepositorySerialization
import kotlinx.collections.immutable.persistentListOf
import org.apache.commons.compress.archivers.zip.ZipFile
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.entry
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildLifetime
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.BuildPaths.Companion.COMMUNITY_ROOT
import org.jetbrains.intellij.build.BuildPaths.Companion.ULTIMATE_HOME
import org.jetbrains.intellij.build.BuiltinModulesFileData
import org.jetbrains.intellij.build.IdeaCommunityProperties
import org.jetbrains.intellij.build.JetBrainsRuntimeDistribution
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.LibcImpl
import org.jetbrains.intellij.build.LinuxLibcImpl
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.PLUGIN_XML_RELATIVE_PATH
import org.jetbrains.intellij.build.ResolvedDownload
import org.jetbrains.intellij.build.classPath.PluginBuildDescriptor
import org.jetbrains.intellij.build.classPath.PluginBuildResult
import org.jetbrains.intellij.build.executeStep
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleLibraryFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleOutputEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ProjectLibraryEntry
import org.jetbrains.intellij.build.impl.sbom.SoftwareBillOfMaterialsImpl
import org.jetbrains.intellij.build.impl.sbom.resolveDistributionFileChecksums
import org.jetbrains.intellij.build.impl.sbom.resolveRuntimeArchiveChecksums
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.jps.model.JpsElementFactory
import org.jetbrains.jps.model.java.JpsJavaDependencyScope
import org.jetbrains.jps.model.java.JpsJavaExtensionService
import org.jetbrains.jps.model.java.JpsJavaLibraryType
import org.jetbrains.jps.model.java.JpsJavaModuleType
import org.jetbrains.jps.model.library.JpsOrderRootType
import org.jetbrains.jps.util.JpsPathUtil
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
  fun `jar checksums table is parsed and validated`(@TempDir tempDir: Path) {
    val file = tempDir.resolve("jar-checksums.json")
    val sha256 = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
    val sha1 = "a94a8fe5ccb19ba61c4c0873d391e987982fbbd3"
    file.writeText("""
      {
        "version": 1,
        "jars": {
          "lib/app.jar": {"sha256": "${sha256.uppercase()}", "sha1": "${sha1.uppercase()}"}
        }
      }
    """.trimIndent())

    val checksums = readJarChecksums(file)
    assertThat(checksums).containsOnlyKeys("lib/app.jar")
    assertThat(checksums["lib/app.jar"]!!.sha256sum).isEqualTo(sha256)
    assertThat(checksums["lib/app.jar"]!!.sha1sum).isEqualTo(sha1)

    file.writeText("""{"version": 2, "jars": {}}""")
    assertThatThrownBy { readJarChecksums(file) }.hasMessageContaining("Unsupported jar checksums version")

    file.writeText("""{"version": 1, "jars": {"lib/app.jar": {"sha256": "short", "sha1": "$sha1"}}}""")
    assertThatThrownBy { readJarChecksums(file) }.hasMessageContaining("Invalid SHA-256")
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
    val manifest = tempDir.resolve("inputs.json")
    manifest.writeText("""
      {
        "artifacts": "_main/build/light_installer_artifacts",
        "crossPlatformZip": "_main/build/light_installer_cross_platform_zip.zip",
        "exports": [
          {"platform": "darwin_aarch64", "content": "_main/build/darwin.json", "jarChecksums": "_main/build/darwin.jar-checksums.json", "productInfo": "_main/build/darwin-product-info-with-runtime.json", "productInfoWithoutRuntime": "_main/build/darwin-product-info.json", "macZip": "_main/build/darwin.mac.zip", "macZipWithoutRuntime": "_main/build/darwin-no-jdk.mac.zip", "runtimeChecksums": "+platform_downloads+jbr_runtime_darwin_aarch64_extracted/archive-checksums.json"},
          {"platform": "linux_x64", "content": "_main/build/linux.json", "jarChecksums": "_main/build/linux.jar-checksums.json", "productInfo": "_main/build/linux-product-info-with-runtime.json", "productInfoWithoutRuntime": "_main/build/linux-product-info.json", "linuxArchive": "_main/build/linux.tar.gz", "runtimeChecksums": "+platform_downloads+jbr_runtime_linux_x64_extracted/archive-checksums.json"},
          {"platform": "windows_x64", "content": "_main/build/win.json", "jarChecksums": "_main/build/win.jar-checksums.json", "productInfo": "_main/build/win-product-info-with-runtime.json", "productInfoWithoutRuntime": "_main/build/win-product-info.json", "windowsZip": "_main/build/win.zip", "windowsZipWithoutRuntime": "_main/build/win-no-jbr.zip", "windowsExe": "_main/build/win.exe", "windowsUninstaller": "_main/build/win.Uninstall.exe"}
        ],
        "publishedPlugins": "_main/build/light_installer_published_plugins",
        "skippedSteps": ["search_index", "windows_exe_installer"]
      }
    """.trimIndent())

    val inputs = readBazelDistInstallerInputs(manifest) { runfiles.resolve(it) }

    assertThat(inputs.exports.map { bazelDistPlatform(it.os, it.arch) }).containsExactly("windows_x64", "darwin_aarch64", "linux_x64")
    val (win, mac, linux) = inputs.exports
    assertThat(mac.jarChecksums).isEqualTo(runfiles.resolve("_main/build/darwin.jar-checksums.json"))
    assertThat(mac.productInfo).isEqualTo(runfiles.resolve("_main/build/darwin-product-info-with-runtime.json"))
    assertThat(mac.linuxArchive).isNull()
    assertThat(mac.macZip).isEqualTo(runfiles.resolve("_main/build/darwin.mac.zip"))
    assertThat(mac.macZipWithoutRuntime).isEqualTo(runfiles.resolve("_main/build/darwin-no-jdk.mac.zip"))
    assertThat(mac.runtimeChecksums).isEqualTo(runfiles.resolve("+platform_downloads+jbr_runtime_darwin_aarch64_extracted/archive-checksums.json"))
    assertThat(mac.productInfoWithoutRuntime).isEqualTo(runfiles.resolve("_main/build/darwin-product-info.json"))
    assertThat(linux.jarChecksums).isEqualTo(runfiles.resolve("_main/build/linux.jar-checksums.json"))
    assertThat(linux.productInfo).isEqualTo(runfiles.resolve("_main/build/linux-product-info-with-runtime.json"))
    assertThat(linux.linuxArchive).isEqualTo(runfiles.resolve("_main/build/linux.tar.gz"))
    assertThat(linux.runtimeChecksums).isEqualTo(runfiles.resolve("+platform_downloads+jbr_runtime_linux_x64_extracted/archive-checksums.json"))
    assertThat(win.windowsZip).isEqualTo(runfiles.resolve("_main/build/win.zip"))
    assertThat(win.runtimeChecksums).isNull()
    assertThat(win.windowsZipWithoutRuntime).isEqualTo(runfiles.resolve("_main/build/win-no-jbr.zip"))
    assertThat(win.windowsExe).isEqualTo(runfiles.resolve("_main/build/win.exe"))
    assertThat(win.windowsUninstaller).isEqualTo(runfiles.resolve("_main/build/win.Uninstall.exe"))
    assertThat(inputs.crossPlatformZip).isEqualTo(runfiles.resolve("_main/build/light_installer_cross_platform_zip.zip"))
    assertThat(inputs.artifacts).isEqualTo(runfiles.resolve("_main/build/light_installer_artifacts"))
    assertThat(inputs.publishedPlugins).isEqualTo(runfiles.resolve("_main/build/light_installer_published_plugins"))
    assertThat(inputs.skippedSteps).containsExactly("search_index", "windows_exe_installer")

    manifest.writeText("""{"exports": [{"platform": "linux_x64", "content": "c", "productInfo": "p", "productInfoWithoutRuntime": "d", "linuxArchive": "a"}]}""")
    assertThatThrownBy { readBazelDistInstallerInputs(manifest) { runfiles.resolve(it) } }.hasMessageContaining("has no 'jarChecksums'")

    manifest.writeText("""{"exports": [{"platform": "linux_x64", "content": "c", "jarChecksums": "j", "productInfo": "p"}]}""")
    assertThatThrownBy { readBazelDistInstallerInputs(manifest) { runfiles.resolve(it) } }.hasMessageContaining("has no 'productInfoWithoutRuntime'")

    manifest.writeText("""{"exports": [{"platform": "linux_x64", "content": "c", "jarChecksums": "j", "productInfo": "p", "productInfoWithoutRuntime": "d"}]}""")
    assertThatThrownBy { readBazelDistInstallerInputs(manifest) { runfiles.resolve(it) } }.hasMessageContaining("has no 'linuxArchive'")

    manifest.writeText("""{"exports": [], "publishedPlugins": "_main/published"}""")
    assertThat(readBazelDistInstallerInputs(manifest) { runfiles.resolve(it) }.publishedPlugins).isEqualTo(runfiles.resolve("_main/published"))
  }

  @Test
  fun `the build fails when Bazel and the build scripts select different platforms or steps`(@TempDir tempDir: Path) {
    fun inputs(vararg platforms: Pair<OsFamily, JvmArchitecture>, skippedSteps: List<String> = emptyList()): BazelDistInstallerInputs {
      return BazelDistInstallerInputs(
        exports = platforms.map { (os, arch) ->
          BazelDistExport(
            os = os,
            arch = arch,
            libc = LinuxLibcImpl.GLIBC,
            content = tempDir,
            productInfo = tempDir,
            productInfoWithoutRuntime = tempDir,
            jarChecksums = tempDir,
          )
        },
        skippedSteps = skippedSteps,
      )
    }

    fun check(inputs: BazelDistInstallerInputs) {
      checkBazelInstallerSelection(
        inputs = inputs,
        isRequested = { os, arch -> os == OsFamily.LINUX && arch == JvmArchitecture.x64 },
        stepsToSkip = setOf(BuildOptions.SEARCHABLE_OPTIONS_INDEX_STEP, BuildOptions.SOURCES_ARCHIVE_STEP),
      )
    }

    val linux = OsFamily.LINUX to JvmArchitecture.x64
    check(inputs(linux, skippedSteps = listOf(BuildOptions.SEARCHABLE_OPTIONS_INDEX_STEP)))
    check(inputs(linux))

    assertThatThrownBy { check(inputs(linux, OsFamily.WINDOWS to JvmArchitecture.x64, OsFamily.LINUX to JvmArchitecture.aarch64)) }
      .hasMessageContaining("windows_x64, linux_aarch64")
      .hasMessageContaining("--//build:installer_target_os")
      .hasMessageContaining("--//build:installer_target_arch")
    assertThatThrownBy { check(inputs(linux, skippedSteps = listOf(BuildOptions.NON_BUNDLED_PLUGINS_STEP))) }
      .hasMessageContaining(BuildOptions.NON_BUNDLED_PLUGINS_STEP)
      .hasMessageContaining("--//build:installer_skip_steps")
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

  @Test
  fun `cross-platform portable zip generates cross-platform runtime module repository and replaces cross-platform plugins`(@TempDir tempDir: Path) {
    BuildLifetime().use { lifetime ->
      val properties = object : IdeaCommunityProperties(COMMUNITY_ROOT.communityRoot) {
        init {
          buildCrossPlatformDistribution = true
          productLayout.pluginLayouts = lazyOf(persistentListOf())
        }
      }
      val options = BuildOptions().apply {
        outRootDir = tempDir.resolve("out")
        generateRuntimeModuleRepository = true
      }
      val context = createBuildContext(
        projectHome = COMMUNITY_ROOT.communityRoot,
        productProperties = properties,
        setupTracer = false,
        options = options,
        lifetime = lifetime,
      )

      val distResults = createCrossPlatformTestDistResults(tempDir, context)

      val crossPlatformPluginsDir = tempDir.resolve("cross-platform-plugins").createDirectories()
      val jnaDir = crossPlatformPluginsDir.resolve("jna")
      val jnaJar = jnaDir.resolve("lib/jna-plugin-cross.jar")
      jnaJar.parent.createDirectories()
      jnaJar.writeText("cross-platform jna jar")
      for (arch in listOf(JvmArchitecture.x64, JvmArchitecture.aarch64)) {
        val jnaNative = jnaDir.resolve("lib/jna/${arch.dirName}/libjnidispatch.bin")
        jnaNative.parent.createDirectories()
        jnaNative.writeText("cross-platform-jna-${arch.dirName}")
      }

      val jnaPluginXml = """
        <idea-plugin>
          <id>com.intellij.modules.jna</id>
          <dependencies>
            <plugin id="com.intellij.modules.platform"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent().encodeToByteArray()
      context.distributionState().platformLayout.descriptorCacheContainer.forPlugin(jnaDir).put(PLUGIN_XML_RELATIVE_PATH, jnaPluginXml)

      val jnaLayout = PluginLayout.plugin("intellij.jna.plugin") {
        it.directoryName = "jna"
      }
      val jnaBuildResult = PluginBuildResult(
        mainModule = "intellij.jna.plugin",
        dir = jnaDir,
        os = null,
        arch = null,
        distribution = listOf(
          ModuleOutputEntry(
            path = jnaJar,
            owner = ModuleItem(moduleName = "intellij.jna.plugin", relativeOutputFile = "jna-plugin-cross.jar", reason = null),
            size = 10,
            hash = 0L,
            relativeOutputFile = "jna-plugin-cross.jar",
            reason = null,
          )
        ),
      )
      val crossPlatformPlugins = crossPlatformPluginsDir to listOf(PluginBuildDescriptor(jnaLayout, jnaBuildResult))

      val builtinModules = BuiltinModulesFileData(plugins = mutableListOf("com.intellij.java"), fileExtensions = mutableListOf("java"))
      val targetFile = buildCrossPlatformZip(
        distResults = distResults,
        context = context,
        builtinModules = builtinModules,
        bootClassPathJarNames = listOf("platform-loader.jar", "app.jar"),
        crossPlatformPlugins = crossPlatformPlugins,
      )
      assertThat(Files.isRegularFile(targetFile)).isTrue()
      assertThat(targetFile.fileName.toString()).matches("""ideaIC-.*\.portable\.zip""")

      @Suppress("DEPRECATION")
      ZipFile(targetFile.toFile()).use { zip ->
        val entries = zip.entries.asSequence().map { it.name }.toSet()
        assertThat(entries).contains(
          "bin/idea.bat",
          "bin/idea.sh",
          "bin/idea.svg",
          "bin/win/idea.properties",
          "bin/mac/idea.properties",
          "bin/linux/idea.properties",
          "bin/win/idea64.exe.vmoptions",
          "bin/mac/idea.vmoptions",
          "bin/linux/idea64.vmoptions",
          "bin/linux/amd64/fsnotifier",
          "bin/linux/aarch64/fsnotifier",
          "bin/win/amd64/fsnotifier",
          "bin/mac/aarch64/fsnotifier",
          "lib/app.jar",
          "plugins/jna/lib/jna-plugin-cross.jar",
          "plugins/jna/lib/jna/amd64/libjnidispatch.bin",
          "plugins/jna/lib/jna/aarch64/libjnidispatch.bin",
          "modules/module-descriptors.dat",
          "modules/module-descriptors.jar",
          "dependencies.txt",
          "product-info.json",
        )
        assertThat(entries).doesNotContain("core-classpath.txt", "fingerprint.txt", "bin/linux/amd64/idea.svg")
        assertThat(entries.none { it.startsWith("plugins/jna/lib/os-only-") }).isTrue()
        assertThat(entries.none { it.startsWith("jbr/") || it.startsWith("jre/") }).isTrue()
        assertThat(entries.none { it.startsWith("help/") }).isTrue()

        val shEntry = zip.getEntry("bin/idea.sh")
        assertThat(shEntry.unixMode and 0x49).isNotEqualTo(0)

        val fsnotifierEntry = zip.getEntry("bin/linux/amd64/fsnotifier")
        assertThat(fsnotifierEntry.unixMode and 0x49).isNotEqualTo(0)

        val productInfoJson = zip.getInputStream(zip.getEntry("product-info.json")).readAllBytes().decodeToString()
        assertThat(productInfoJson).contains("\"launch\"")
        assertThat(productInfoJson).contains("\"app.jar\"")
        assertThat(productInfoJson).contains("\"com.intellij.java\"")
        assertThat(productInfoJson).doesNotContain("\"javaExecutablePath\"")

        val extractedDir = tempDir.resolve("extracted-modules").createDirectories()
        val datFile = extractedDir.resolve("module-descriptors.dat")
        val jarFile = extractedDir.resolve("module-descriptors.jar")
        datFile.writeBytes(zip.getInputStream(zip.getEntry("modules/module-descriptors.dat")).readAllBytes())
        jarFile.writeBytes(zip.getInputStream(zip.getEntry("modules/module-descriptors.jar")).readAllBytes())

        val jnaModuleId = RuntimeModuleId.legacyJpsModule("intellij.jna.plugin")
        val bootstrapModuleId = RuntimeModuleId.legacyJpsModule("intellij.platform.bootstrap")
        for (repo in listOf(
          RuntimeModuleRepositorySerialization.loadFromCompactFile(datFile),
          RuntimeModuleRepositorySerialization.loadFromJar(jarFile),
        )) {
          val jnaDescriptor = repo.findDescriptor(jnaModuleId)
          assertThat(jnaDescriptor).isNotNull()
          assertThat(jnaDescriptor!!.resourcePaths).containsExactly("../plugins/jna/lib/jna-plugin-cross.jar")
          assertThat(jnaDescriptor.dependencyIds.map { it.name })
            .contains("com.intellij.modules.platform")
            .noneMatch { it.startsWith("com.intellij.modules.os.") || it.startsWith("com.intellij.modules.arch.") }
          assertThat(repo.findDescriptor(bootstrapModuleId)).isNotNull()
        }
      }
    }
  }

  @Test
  fun `cross-platform portable zip picks canonical target-OS copies for re-signed shared native binaries and rejects non-native conflicts`(@TempDir tempDir: Path) {
    BuildLifetime().use { lifetime ->
      val properties = object : IdeaCommunityProperties(COMMUNITY_ROOT.communityRoot) {
        init {
          buildCrossPlatformDistribution = true
          productLayout.pluginLayouts = lazyOf(persistentListOf())
        }
      }
      val options = BuildOptions().apply {
        outRootDir = tempDir.resolve("out")
        generateRuntimeModuleRepository = true
      }
      val context = createBuildContext(
        projectHome = COMMUNITY_ROOT.communityRoot,
        productProperties = properties,
        setupTracer = false,
        options = options,
        lifetime = lifetime,
      )

      val distResults = createCrossPlatformTestDistResults(tempDir, context)
      val machO64LeMagic = byteArrayOf(0xCF.toByte(), 0xFA.toByte(), 0xED.toByte(), 0xFE.toByte(), 0x0C, 0x00, 0x00, 0x01)
      val elfMagic = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 0x02, 0x01, 0x01, 0x00)

      for (result in distResults) {
        val tag = "${result.builder.targetOs.osId}-${result.arch.name}"
        val helpers = result.outDir.resolve("plugins/python-ce/helpers").createDirectories()
        helpers.resolve("attach.dylib").writeBytes(machO64LeMagic + "dylib-$tag".encodeToByteArray())
        helpers.resolve("libtest.jnilib").writeBytes(machO64LeMagic + "jnilib-$tag".encodeToByteArray())
        helpers.resolve("attach_amd64.dll").writeText("dll-$tag")
        helpers.resolve("inject_dll_amd64.exe").writeText("exe-$tag")
        helpers.resolve("attach_linux_amd64.so").writeBytes(elfMagic + "linux-so-$tag".encodeToByteArray())
        helpers.resolve("pydevd_cython_darwin_311.so").writeBytes(machO64LeMagic + "mac-so-$tag".encodeToByteArray())
        helpers.resolve("macho-helper").writeBytes(machO64LeMagic + "macho-helper-$tag".encodeToByteArray())
      }

      val builtinModules = BuiltinModulesFileData(plugins = mutableListOf("com.intellij.java"), fileExtensions = mutableListOf("java"))
      val targetFile = buildCrossPlatformZip(
        distResults = distResults,
        context = context,
        builtinModules = builtinModules,
        bootClassPathJarNames = listOf("platform-loader.jar", "app.jar"),
        crossPlatformPlugins = null to emptyList(),
      )

      @Suppress("DEPRECATION")
      ZipFile(targetFile.toFile()).use { zip ->
        fun readBytes(path: String): ByteArray = zip.getInputStream(zip.getEntry(path)).readAllBytes()
        assertThat(readBytes("plugins/python-ce/helpers/attach.dylib")).isEqualTo(machO64LeMagic + "dylib-mac-aarch64".encodeToByteArray())
        assertThat(readBytes("plugins/python-ce/helpers/libtest.jnilib")).isEqualTo(machO64LeMagic + "jnilib-mac-aarch64".encodeToByteArray())
        assertThat(readBytes("plugins/python-ce/helpers/attach_amd64.dll").decodeToString()).isEqualTo("dll-windows-x64")
        assertThat(readBytes("plugins/python-ce/helpers/inject_dll_amd64.exe").decodeToString()).isEqualTo("exe-windows-x64")
        assertThat(readBytes("plugins/python-ce/helpers/attach_linux_amd64.so")).isEqualTo(elfMagic + "linux-so-linux-x64".encodeToByteArray())
        assertThat(readBytes("plugins/python-ce/helpers/pydevd_cython_darwin_311.so")).isEqualTo(machO64LeMagic + "mac-so-mac-aarch64".encodeToByteArray())
        assertThat(readBytes("plugins/python-ce/helpers/macho-helper")).isEqualTo(machO64LeMagic + "macho-helper-mac-aarch64".encodeToByteArray())
      }

      val conflictTxtPath = "plugins/python-ce/helpers/data.txt"
      for (result in distResults) {
        result.outDir.resolve(conflictTxtPath).writeText("data-${result.builder.targetOs.osId}")
      }
      Files.deleteIfExists(targetFile)
      assertThatThrownBy {
        buildCrossPlatformZip(
          distResults = distResults,
          context = context,
          builtinModules = builtinModules,
          bootClassPathJarNames = listOf("platform-loader.jar", "app.jar"),
          crossPlatformPlugins = null to emptyList(),
        )
      }.hasMessageContaining("conflicting content for").hasMessageContaining(conflictTxtPath)

      for (result in distResults) {
        Files.delete(result.outDir.resolve(conflictTxtPath))
        val jar = result.outDir.resolve("plugins/python-ce/lib/conflict.jar")
        jar.parent.createDirectories()
        java.util.zip.ZipOutputStream(Files.newOutputStream(jar)).use { zos ->
          zos.putNextEntry(java.util.zip.ZipEntry("data.txt"))
          zos.write("jar-${result.builder.targetOs.osId}".toByteArray())
          zos.closeEntry()
        }
      }
      Files.deleteIfExists(targetFile)
      assertThatThrownBy {
        buildCrossPlatformZip(
          distResults = distResults,
          context = context,
          builtinModules = builtinModules,
          bootClassPathJarNames = listOf("platform-loader.jar", "app.jar"),
          crossPlatformPlugins = null to emptyList(),
        )
      }.hasMessageContaining("conflicting content for").hasMessageContaining("plugins/python-ce/lib/conflict.jar")
    }
  }

  private fun createCrossPlatformTestDistResults(tempDir: Path, context: BuildContext): List<DistributionForOsTaskResult> {
    val executableName = "idea"
    val executableName64 = "idea64"
    return SUPPORTED_DISTRIBUTIONS.map { (os, arch, libc) ->
      val distDir = tempDir.resolve("${os.osId}_${arch.name}_$libc").createDirectories()
      distDir.resolve("bin").createDirectories()
      distDir.resolve("bin/idea.properties").writeText("idea.is.internal=true")
      distDir.resolve("bin/${executableName}.svg").writeText("<svg/>")
      distDir.resolve("bin/fsnotifier").writeText("fsnotifier binary")
      when (os) {
        OsFamily.WINDOWS -> {
          distDir.resolve("bin/${executableName}.bat").writeText("@echo off")
          distDir.resolve("bin/${executableName64}.exe.vmoptions").writeText("-Xmx2048m")
        }
        OsFamily.MACOS -> {
          distDir.resolve("bin/${executableName}.vmoptions").writeText("-Xmx2048m")
        }
        OsFamily.LINUX -> {
          distDir.resolve("bin/${executableName}.sh").writeText("#!/bin/sh")
          distDir.resolve("bin/${executableName64}.vmoptions").writeText("-Xmx2048m")
        }
        OsFamily.OHOS -> Unit
      }
      distDir.resolve("lib").createDirectories()
      distDir.resolve("lib/app.jar").writeText("app")
      distDir.resolve("plugins/jna/lib/jna/${arch.dirName}").createDirectories()
      distDir.resolve("plugins/jna/lib/jna/${arch.dirName}/libjnidispatch.bin").writeText("jna-${arch.dirName}")
      distDir.resolve("plugins/jna/lib/os-only-${os.osId}-${arch.name}.bin").writeText("jna-${os.osId}-${arch.name}")
      distDir.resolve("plugins/pty4j/lib/pty4j").createDirectories()
      distDir.resolve("plugins/pty4j/lib/pty4j/libpty.bin").writeText("pty")
      distDir.resolve("plugins/platform-compose/lib/skiko-awt-runtime-all").createDirectories()
      distDir.resolve("plugins/platform-compose/lib/skiko-awt-runtime-all/libskiko.bin").writeText("skiko")

      val bootstrapId = RuntimeModuleId.legacyJpsModule("intellij.platform.bootstrap")
      val jnaId = RuntimeModuleId.legacyJpsModule("intellij.jna.plugin")
      val kotlinStdlibId = RuntimeModuleId.projectLibrary("kotlin-stdlib")
      val osDepId = RuntimeModuleId.pluginDescriptorModule("com.intellij.modules.os.${os.osId}")
      val archDepId = RuntimeModuleId.pluginDescriptorModule("com.intellij.modules.arch.${arch.marketplaceName}")
      val platformDepId = RuntimeModuleId.pluginDescriptorModule("com.intellij.modules.platform")
      val descriptors = listOf(
        RawRuntimeModuleDescriptor.create(bootstrapId, RuntimeModuleVisibility.PUBLIC, listOf("../lib/app.jar"), listOf(kotlinStdlibId)),
        RawRuntimeModuleDescriptor.create(kotlinStdlibId, RuntimeModuleVisibility.PUBLIC, listOf("../lib/app.jar"), emptyList()),
        RawRuntimeModuleDescriptor.create(
          jnaId,
          RuntimeModuleVisibility.PUBLIC,
          listOf("../plugins/jna/lib/jna-os-only.jar"),
          listOf(kotlinStdlibId, osDepId, archDepId, platformDepId),
        ),
      )
      val pluginHeaders = listOf(
        RuntimePluginHeaderImpl(
          "com.intellij",
          bootstrapId,
          listOf(
            IncludedRuntimeModuleImpl(bootstrapId, RuntimeModuleLoadingRule.EMBEDDED, null),
            IncludedRuntimeModuleImpl(kotlinStdlibId, RuntimeModuleLoadingRule.EMBEDDED, null),
          ),
        ),
        RuntimePluginHeaderImpl(
          "com.intellij.modules.jna",
          jnaId,
          listOf(IncludedRuntimeModuleImpl(jnaId, RuntimeModuleLoadingRule.EMBEDDED, null)),
        ),
      )
      val modulesDir = distDir.resolve("modules").createDirectories()
      RuntimeModuleRepositorySerialization.saveToCompactFile(
        descriptors,
        pluginHeaders,
        "intellij.platform.bootstrap",
        modulesDir.resolve("module-descriptors.dat"),
        3,
      )
      RuntimeModuleRepositorySerialization.saveToJar(
        descriptors,
        pluginHeaders,
        "intellij.platform.bootstrap",
        modulesDir.resolve("module-descriptors.jar"),
        3,
      )

      distDir.resolve("product-info.json").writeText("""{"name": "IntelliJ IDEA", "version": "2026.1"}""")
      distDir.resolve("core-classpath.txt").writeText("lib/platform-loader.jar\nlib/app.jar\n")
      distDir.resolve("fingerprint.txt").writeText("fp-${os.osId}-${arch.name}")
      distDir.resolve("jbr/bin").createDirectories()
      distDir.resolve("jbr/bin/java").writeText("java")
      distDir.resolve("jre/bin").createDirectories()
      distDir.resolve("jre/bin/java").writeText("java")
      distDir.resolve("help").createDirectories()
      distDir.resolve("help/help.jar").writeText("help")

      val builder = getOsDistributionBuilder(os = os, libcImpl = libc, context = context)!!
      DistributionForOsTaskResult(builder = builder, arch = arch, libc = libc, outDir = distDir)
    }
  }

  @Test
  fun `cross-platform distribution helpers read Bazel metadata and skip incomplete or disabled builds`(@TempDir tempDir: Path) {
    val productInfo = tempDir.resolve("product-info.json")
    productInfo.writeText(
      """
      {
        "launch": [
          {
            "os": "Linux",
            "bootClassPathJarNames": ["platform-loader.jar", "util.jar", "app.jar"]
          }
        ]
      }
      """.trimIndent()
    )
    assertThat(readBootClassPathJarNames(productInfo)).containsExactly("platform-loader.jar", "util.jar", "app.jar")

    BuildLifetime().use { lifetime ->
      val properties = object : IdeaCommunityProperties(COMMUNITY_ROOT.communityRoot) {
        init {
          buildCrossPlatformDistribution = true
        }
      }
      val options = BuildOptions().apply {
        outRootDir = tempDir.resolve("out")
        buildStepsToSkip = setOf(BuildOptions.CROSS_PLATFORM_DISTRIBUTION_STEP)
      }
      val context = createBuildContext(
        projectHome = COMMUNITY_ROOT.communityRoot,
        productProperties = properties,
        setupTracer = false,
        options = options,
        lifetime = lifetime,
      )

      val artifactDir = context.paths.artifactDir.createDirectories()
      artifactDir.resolve("IC-builtinModules.json").writeText(
        """{"plugins":["com.intellij.java"],"layout":[],"fileExtensions":["java"]}"""
      )
      val builtinModules = readBazelBuiltinModules(context)
      assertThat(builtinModules?.plugins).containsExactly("com.intellij.java")
      assertThat(builtinModules?.fileExtensions).containsExactly("java")

      val allDistributions = SUPPORTED_DISTRIBUTIONS.map { (os, arch, libc) ->
        val builder = getOsDistributionBuilder(os = os, libcImpl = libc, context = context)!!
        DistributionForOsTaskResult(builder = builder, arch = arch, libc = libc, outDir = tempDir)
      }
      assertThat(hasAllSupportedDistributions(allDistributions)).isTrue()
      assertThat(hasAllSupportedDistributions(allDistributions.take(1))).isFalse()

      var stepExecuted = false
      context.executeStep(spanBuilder("build cross-platform distribution"), BuildOptions.CROSS_PLATFORM_DISTRIBUTION_STEP) {
        stepExecuted = true
      }
      assertThat(stepExecuted).isFalse()

      val skipBuiltinContext = createBuildContext(
        projectHome = COMMUNITY_ROOT.communityRoot,
        productProperties = properties,
        setupTracer = false,
        options = BuildOptions().apply {
          outRootDir = tempDir.resolve("out")
          buildStepsToSkip = setOf(BuildOptions.PROVIDED_MODULES_LIST_STEP)
        },
        lifetime = lifetime,
      )
      assertThat(readBazelBuiltinModules(skipBuiltinContext)).isNull()
    }
  }

  @Test
  fun `resolveContentFileEntries matches project and module libraries deterministically and handles null libraryFile`(@TempDir tempDir: Path) {
    val model = JpsElementFactory.getInstance().createModel()
    val project = model.project

    val projectSharedJar = tempDir.resolve("proj/shared-1.0.jar").apply { parent.createDirectories(); writeBytes(byteArrayOf(1)) }
    val multiRootA = tempDir.resolve("multi/a-1.0.jar").apply { parent.createDirectories(); writeBytes(byteArrayOf(2)) }
    val multiRootB = tempDir.resolve("multi/b-1.0.jar").apply { parent.createDirectories(); writeBytes(byteArrayOf(3)) }
    val alphaSharedJar = tempDir.resolve("alpha/shared-1.0.jar").apply { parent.createDirectories(); writeBytes(byteArrayOf(4)) }
    val betaSharedJar = tempDir.resolve("beta/shared-1.0.jar").apply { parent.createDirectories(); writeBytes(byteArrayOf(5)) }

    val projSharedLib = project.addLibrary("kotlin-stdlib", JpsJavaLibraryType.INSTANCE)
    projSharedLib.addRoot(JpsPathUtil.pathToUrl(projectSharedJar.toString()), JpsOrderRootType.COMPILED)

    val multiRootLib = project.addLibrary("multi-root-lib", JpsJavaLibraryType.INSTANCE)
    multiRootLib.addRoot(JpsPathUtil.pathToUrl(multiRootA.toString()), JpsOrderRootType.COMPILED)
    multiRootLib.addRoot(JpsPathUtil.pathToUrl(multiRootB.toString()), JpsOrderRootType.COMPILED)

    val alphaModule = project.addModule("mod.alpha", JpsJavaModuleType.INSTANCE)
    val alphaLib = alphaModule.libraryCollection.addLibrary("alpha-lib", JpsJavaLibraryType.INSTANCE)
    alphaLib.addRoot(JpsPathUtil.pathToUrl(alphaSharedJar.toString()), JpsOrderRootType.COMPILED)
    alphaModule.dependenciesList.addLibraryDependency(alphaLib).also {
      JpsJavaExtensionService.getInstance().getOrCreateDependencyExtension(it).scope = JpsJavaDependencyScope.COMPILE
    }
    alphaModule.dependenciesList.addLibraryDependency(projSharedLib).also {
      JpsJavaExtensionService.getInstance().getOrCreateDependencyExtension(it).scope = JpsJavaDependencyScope.COMPILE
    }

    val betaModule = project.addModule("mod.beta", JpsJavaModuleType.INSTANCE)
    val betaLib = betaModule.libraryCollection.addLibrary("beta-lib", JpsJavaLibraryType.INSTANCE)
    betaLib.addRoot(JpsPathUtil.pathToUrl(betaSharedJar.toString()), JpsOrderRootType.COMPILED)
    betaModule.dependenciesList.addLibraryDependency(betaLib).also {
      JpsJavaExtensionService.getInstance().getOrCreateDependencyExtension(it).scope = JpsJavaDependencyScope.COMPILE
    }

    val outputProvider = JpsModuleOutputProvider(
      project = project,
      useTestCompilationOutput = false,
    )
    val virtualHome = tempDir.resolve("non-existent-home")
    val content = BazelDistContent(
      core = BazelDistPlugin(
        mainModule = "mod.alpha",
        entries = listOf(
          BazelDistContentEntry(BazelDistContentEntry.Kind.MODULE, "mod.alpha", "lib/app.jar"),
          BazelDistContentEntry(BazelDistContentEntry.Kind.MODULE, "mod.beta", "lib/app.jar"),
          BazelDistContentEntry(BazelDistContentEntry.Kind.PROJECT_LIBRARY, "lib.kotlin-stdlib", "lib/app.jar", libraryFile = "shared-1.0.jar"),
          BazelDistContentEntry(BazelDistContentEntry.Kind.PROJECT_LIBRARY, "lib.multi-root-lib", "lib/multi.jar", libraryFile = null),
          BazelDistContentEntry(BazelDistContentEntry.Kind.MODULE_LIBRARY, "mod.beta", "lib/app.jar", libraryFile = "shared-1.0.jar"),
          BazelDistContentEntry(BazelDistContentEntry.Kind.MODULE_LIBRARY, "mod.alpha", "lib/app.jar", libraryFile = "shared-1.0.jar"),
        ),
      ),
      bundledPlugins = emptyList(),
    )

    val resolved = resolveContentFileEntries(content, virtualHome, project, outputProvider)

    val projEntries = resolved.filterIsInstance<ProjectLibraryEntry>()
    assertThat(projEntries.map { it.data.libraryName to it.libraryFile }).containsExactly(
      "kotlin-stdlib" to projectSharedJar,
      "multi-root-lib" to multiRootA,
      "multi-root-lib" to multiRootB,
    )
    val modEntries = resolved.filterIsInstance<ModuleLibraryFileEntry>()
    assertThat(modEntries.map { it.moduleName to it.libraryFile }).containsExactly(
      "mod.beta" to betaSharedJar,
      "mod.alpha" to alphaSharedJar,
    )

    val unresolvedContent = BazelDistContent(
      core = BazelDistPlugin(
        mainModule = "mod.alpha",
        entries = listOf(
          BazelDistContentEntry(BazelDistContentEntry.Kind.PROJECT_LIBRARY, "lib.unknown", "lib/app.jar", libraryFile = "missing.jar"),
        ),
      ),
      bundledPlugins = emptyList(),
    )
    assertThatThrownBy { resolveContentFileEntries(unresolvedContent, virtualHome, project, outputProvider) }
      .hasMessageContaining("Cannot resolve project library 'lib.unknown'")
  }

  @Test
  fun `SBOM uses precomputed jar checksums without reading dist files and fails clearly on missing jar key`(@TempDir tempDir: Path) {
    val virtualHome = tempDir.resolve("does-not-exist-on-disk")
    val distAll = tempDir.resolve("dist-all-does-not-exist")
    val tempSubdir = tempDir.resolve("tmp")
    assertThat(Files.exists(virtualHome)).isFalse()

    val appJar = virtualHome.resolve("lib/app.jar")
    val dummyLibraryFile = tempDir.resolve("dummy-lib.jar").apply { writeBytes(byteArrayOf(0)) }
    val entries = listOf(
      ProjectLibraryEntry(
        path = appJar,
        data = ProjectLibraryData(libraryName = "kotlin-stdlib", reason = null, owner = null),
        libraryFile = dummyLibraryFile,
        canonicalLibraryPath = null,
        hash = 0,
        size = 0,
        relativeOutputFile = "app.jar",
      )
    )
    val sha256 = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
    val sha1 = "a94a8fe5ccb19ba61c4c0873d391e987982fbbd3"

    var diskCalls = 0
    val resolved = resolveDistributionFileChecksums(
      distributionFiles = entries,
      distributionDir = virtualHome,
      distAllDir = distAll,
      tempDir = tempSubdir,
      precomputedJarChecksums = mapOf("lib/app.jar" to SoftwareBillOfMaterialsImpl.JarChecksums(sha256sum = sha256, sha1sum = sha1)),
      computeFromDisk = {
        diskCalls++
        error("must not read dist files from disk when precomputedJarChecksums are provided")
      },
    ).toMap()

    assertThat(diskCalls).isEqualTo(0)
    val checksum = checkNotNull(resolved[appJar])
    assertThat(checksum.relativePath.toString().replace('\\', '/')).isEqualTo("lib/app.jar")
    assertThat(checksum.sha256sum).isEqualTo(sha256)
    assertThat(checksum.sha1sum).isEqualTo(sha1)
    assertThat(Files.exists(virtualHome)).isFalse()

    assertThatThrownBy {
      resolveDistributionFileChecksums(
        distributionFiles = entries,
        distributionDir = virtualHome,
        distAllDir = distAll,
        tempDir = tempSubdir,
        precomputedJarChecksums = mapOf("lib/other.jar" to SoftwareBillOfMaterialsImpl.JarChecksums(sha256sum = sha256, sha1sum = sha1)),
        computeFromDisk = { error("must not read dist files from disk") },
      )
    }.hasMessageContaining("Missing precomputed jar checksum for 'lib/app.jar'")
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
