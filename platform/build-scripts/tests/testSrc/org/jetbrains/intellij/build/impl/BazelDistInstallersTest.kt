// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.platform.buildData.productInfo.ProductInfoLayoutItem
import com.intellij.platform.buildData.productInfo.ProductInfoLayoutItemKind
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.entry
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.SearchableOptionSetDescriptor
import org.jetbrains.intellij.build.SearchableOptionSetIndexItem
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

private const val APP_INFO_MODULE = "intellij.product.customization"
private const val PLUGIN_MODULE = "intellij.my.plugin"
private const val PLUGIN_ID = "my.plugin"
private const val CONTENT_MODULE = "intellij.my.plugin.optional"

class BazelDistInstallersTest {
  @Test
  fun `the platform token names the OS as Bazel does`() {
    assertThat(bazelDistPlatform(OsFamily.MACOS, JvmArchitecture.aarch64)).isEqualTo("darwin_aarch64")
    assertThat(bazelDistPlatform(OsFamily.LINUX, JvmArchitecture.x64)).isEqualTo("linux_x64")
    assertThat(bazelDistPlatform(OsFamily.WINDOWS, JvmArchitecture.aarch64)).isEqualTo("windows_aarch64")
  }

  @Test
  fun `a scrambled jar replaces the same jar of each other home`(@TempDir tempDir: Path) {
    val homes = listOf("linux", "mac", "windows").map { writeJar(tempDir.resolve("$it/lib/app.jar"), "a/A.class" to "plain").parent.parent }
    for (home in homes) {
      writeJar(home.resolve("lib/other.jar"), "b/B.class" to "other of ${home.fileName}")
    }
    val source = homes.first()
    val hashes = hashHomeJars(source)
    assertThat(hashes.keys).containsExactly("lib/app.jar", "lib/other.jar")
    writeJar(source.resolve("lib/app.jar"), "a/a.class" to "scrambled")

    copyScrambledJars(source = source, sourceHashesBefore = hashes, targets = homes.drop(1), changedPaths = listOf("lib/app.jar"))

    for (home in homes) {
      assertThat(Files.readAllBytes(home.resolve("lib/app.jar"))).isEqualTo(Files.readAllBytes(source.resolve("lib/app.jar")))
      assertThat(readEntry(home.resolve("lib/other.jar"), "b/B.class")).isEqualTo("other of ${home.fileName}")
    }
  }

  @Test
  fun `a scrambled jar whose input differs in another home fails before any copy`(@TempDir tempDir: Path) {
    val source = writeJar(tempDir.resolve("linux/lib/app.jar"), "a/A.class" to "plain").parent.parent
    val same = writeJar(tempDir.resolve("mac/lib/app.jar"), "a/A.class" to "plain").parent.parent
    val other = writeJar(tempDir.resolve("windows/lib/app.jar"), "a/A.class" to "patched").parent.parent
    val hashes = hashHomeJars(source)
    writeJar(source.resolve("lib/app.jar"), "a/a.class" to "scrambled")
    val sameBefore = Files.readAllBytes(same.resolve("lib/app.jar"))

    assertThatThrownBy {
      copyScrambledJars(source = source, sourceHashesBefore = hashes, targets = listOf(same, other), changedPaths = listOf("lib/app.jar"))
    }.hasMessageContaining("The jar lib/app.jar of $other differs")
    assertThat(Files.readAllBytes(same.resolve("lib/app.jar"))).isEqualTo(sameBefore)

    assertThatThrownBy {
      copyScrambledJars(source = source, sourceHashesBefore = hashes, targets = listOf(same), changedPaths = listOf("lib/new.jar"))
    }.hasMessageContaining("The changed jar lib/new.jar is not a jar of $source")
  }

  @Test
  fun `the data of the installer step reaches each home`(@TempDir tempDir: Path) {
    val homes = listOf("linux", "windows").map { name ->
      val home = tempDir.resolve(name)
      writeJar(home.resolve("plugins/air/lib/modules/cost.jar"), "prices.json" to "{\"old\": 1}", "a/A.class" to "class")
      home.resolve("bin").createDirectories()
      home
    }

    writeStagedHomeData(
      homes = homes,
      data = listOf(
        StagedHomeData.HomeFile(relativePath = "bin/brokenPlugins.db", content = byteArrayOf(2, 0, 1)),
        StagedHomeData.JarEntry(jarRelativePath = "plugins/air/lib/modules/cost.jar", entryName = "prices.json", content = "{\"new\":2}".encodeToByteArray()),
      ),
      tempDir = tempDir.resolve("temp"),
    )

    for (home in homes) {
      assertThat(Files.readAllBytes(home.resolve("bin/brokenPlugins.db"))).containsExactly(2, 0, 1)
      val jar = home.resolve("plugins/air/lib/modules/cost.jar")
      assertThat(readEntry(jar, "prices.json")).isEqualTo("{\"new\":2}")
      assertThat(readEntry(jar, "a/A.class")).isEqualTo("class")
    }
    assertThat(Files.list(tempDir.resolve("temp")).use { it.toList() }).isEmpty()
  }

  @Test
  fun `provided files replace the files of a home directory and keep their modes`(@TempDir tempDir: Path) {
    val provided = tempDir.resolve("provided").createDirectories()
    provided.resolve("ijent-linux").writeText("new linux")
    provided.resolve("ijent-windows.exe").writeText("new windows")
    val linux = tempDir.resolve("linux")
    linux.resolve("lib/ijent").createDirectories().resolve("ijent-linux").writeText("old linux")
    Files.setPosixFilePermissions(linux.resolve("lib/ijent/ijent-linux"), PosixFilePermissions.fromString("rwxr-xr-x"))
    val windows = tempDir.resolve("windows")
    windows.resolve("lib/ijent").createDirectories().resolve("ijent-windows.exe").writeText("old windows")
    val withoutDir = tempDir.resolve("other").createDirectories()

    writeStagedHomeData(
      homes = listOf(linux, windows, withoutDir),
      data = listOf(StagedHomeData.DirectoryFiles(relativeDir = "lib/ijent", sourceDir = provided)),
      tempDir = tempDir.resolve("temp"),
    )

    assertThat(linux.resolve("lib/ijent/ijent-linux")).hasContent("new linux")
    assertThat(Files.getPosixFilePermissions(linux.resolve("lib/ijent/ijent-linux"))).isEqualTo(PosixFilePermissions.fromString("rwxr-xr-x"))
    assertThat(linux.resolve("lib/ijent/ijent-windows.exe")).doesNotExist()
    assertThat(windows.resolve("lib/ijent/ijent-windows.exe")).hasContent("new windows")
    assertThat(withoutDir.resolve("lib")).doesNotExist()

    windows.resolve("lib/ijent/ijent-unknown").writeText("unknown")
    assertThatThrownBy {
      writeStagedHomeData(
        homes = listOf(windows),
        data = listOf(StagedHomeData.DirectoryFiles(relativeDir = "lib/ijent", sourceDir = provided)),
        tempDir = tempDir.resolve("temp"),
      )
    }.hasMessageContaining("has no file ijent-unknown")
  }

  @Test
  fun `the data of the installer step refuses a jar entry that the home does not have`(@TempDir tempDir: Path) {
    val home = writeJar(tempDir.resolve("home/lib/app.jar"), "a/A.class" to "class").parent.parent
    assertThatThrownBy {
      writeStagedHomeData(
        homes = listOf(home),
        data = listOf(StagedHomeData.JarEntry(jarRelativePath = "lib/app.jar", entryName = "prices.json", content = byteArrayOf(1))),
        tempDir = tempDir.resolve("temp"),
      )
    }.hasMessageContaining("has no entry prices.json")
  }

  @Test
  fun `the searchable options go into the jars of their modules in the home`(@TempDir tempDir: Path) {
    val optionSet = searchableOptionSet(tempDir.resolve("options"))
    val content = readBazelDistContent(writeLayout(tempDir.resolve("layout.json"), LAYOUT))

    val result = computeStagedHomeSearchableOptions(
      content = content,
      applicationInfoModule = APP_INFO_MODULE,
      pluginIdOf = { mainModule -> if (mainModule == PLUGIN_MODULE) PLUGIN_ID else error(mainModule) },
      searchableOptionSet = optionSet,
    )

    assertThat(result.mapValues { (_, entries) -> entries.map { it.entryName } }).containsExactly(
      entry("lib/product.jar", listOf("p-com.intellij-searchableOptions.json")),
      entry("plugins/my/lib/modules/optional.jar", listOf("m-$CONTENT_MODULE-searchableOptions.json")),
      entry("plugins/my/lib/my.jar", listOf("p-$PLUGIN_ID-searchableOptions.json")),
    )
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
    assertThat(content.bundledPlugins.single().entries.filter { it.kind == BazelDistContentEntry.Kind.MODULE_LIBRARY }.map { it.name to it.path })
      .containsExactly(PLUGIN_MODULE to "plugins/my/lib/my.jar")
  }

  @Test
  fun `the content of an export starts with the core plugin`(@TempDir tempDir: Path) {
    val layout = """{"plugins": [{"descriptorModule": "$PLUGIN_MODULE", "additionalFrontendOnlyPlugin": false, "entries": [""" +
                 """{"kind": "module", "name": "$PLUGIN_MODULE", "path": "plugins/my/lib/my.jar", "relativeOutputFile": "my.jar"}]}]}"""
    assertThatThrownBy { readBazelDistContent(writeLayout(tempDir.resolve("layout.json"), layout)) }
      .hasMessageContaining("is not the core plugin")
  }

  @Test
  fun `a class path entry of the layout that the home lacks is reported`(@TempDir tempDir: Path) {
    val home = writeJar(tempDir.resolve("mac/lib/app.jar"), "a/A.class" to "a").parent.parent
    writeJar(home.resolve("plugins/my/lib/my-mac.jar"), "b/B.class" to "b")
    val layout = listOf(
      ProductInfoLayoutItem(name = "com.intellij", kind = ProductInfoLayoutItemKind.plugin, classPath = listOf("lib/app.jar")),
      ProductInfoLayoutItem(name = "com.intellij.modules.os.linux", kind = ProductInfoLayoutItemKind.pluginAlias),
      ProductInfoLayoutItem(name = "my", kind = ProductInfoLayoutItemKind.plugin, classPath = listOf("plugins/my/lib/my-linux.jar", "lib/app.jar")),
    )

    assertThat(findMissingLayoutClassPath(home = home, layout = layout)).containsExactly("plugins/my/lib/my-linux.jar")
  }

  @Test
  fun `jars group by content across homes`(@TempDir tempDir: Path) {
    val linuxShared = writeJar(tempDir.resolve("linux/lib/lz4.jar"), "darwin/liblz4.dylib" to "mac binary")
    val macShared = writeJar(tempDir.resolve("mac/lib/lz4.jar"), "darwin/liblz4.dylib" to "mac binary")
    val macOwn = writeJar(tempDir.resolve("mac/plugins/air/lib/air.jar"), "darwin/libair.dylib" to "air")
    val plain = writeJar(tempDir.resolve("mac/lib/app.jar"), "a/A.class" to "a")

    assertThat(listHomeJars(tempDir.resolve("mac"))).containsExactly("lib/app.jar", "lib/lz4.jar", "plugins/air/lib/air.jar")
    assertThat(hasNativeBinaryEntry(macShared)).isTrue()
    assertThat(hasNativeBinaryEntry(plain)).isFalse()
    assertThat(groupFilesByContent(listOf(linuxShared, macOwn, macShared)).values.toList())
      .containsExactly(listOf(linuxShared, macShared), listOf(macOwn))
  }

  @Test
  fun `the plugin index has three fields per line`(@TempDir tempDir: Path) {
    val index = tempDir.resolve("index.tsv")
    index.writeText("intellij.python.plugin\tpython\t//build:light_update_from_sources_plugin_intellij.python.plugin\n\n")
    val rows = readPluginIndex(index)
    assertThat(rows.map { listOf(it.module, it.directory, it.label) })
      .containsExactly(listOf("intellij.python.plugin", "python", "//build:light_update_from_sources_plugin_intellij.python.plugin"))

    index.writeText("intellij.nativeDebug.plugin\tnativeDebug\t//build:pool_darwin_aarch64\tdarwin_aarch64\n")
    assertThat(readPluginIndex(index).map { listOf(it.directory, it.platform) }).containsExactly(listOf("nativeDebug", "darwin_aarch64"))

    index.writeText("intellij.python.plugin\tpython\n")
    assertThatThrownBy { readPluginIndex(index) }.hasMessageContaining("has 2 fields, not 3 or 4")
  }

  @Test
  fun `the descriptor of a plugin zip comes from its main jar`(@TempDir tempDir: Path) {
    val mainJar = writeJar(tempDir.resolve("jars/go.jar"), "META-INF/plugin.xml" to "<idea-plugin><version>271.1.0</version></idea-plugin>")
    val otherJar = writeJar(tempDir.resolve("jars/other.jar"), "a/A.class" to "a")
    val moduleJar = writeJar(tempDir.resolve("jars/module.jar"), "META-INF/plugin.xml" to "<idea-plugin/>")
    val zip = tempDir.resolve("go.zip")
    ZipOutputStream(Files.newOutputStream(zip)).use { out ->
      for ((name, file) in listOf("go/lib/go.jar" to mainJar, "go/lib/other.jar" to otherJar, "go/lib/modules/module.jar" to moduleJar)) {
        out.putNextEntry(ZipEntry(name))
        out.write(Files.readAllBytes(file))
        out.closeEntry()
      }
    }

    assertThat(readPluginXmlOfPluginZip(zip = zip, directory = "go").decodeToString()).contains("<version>271.1.0</version>")
  }

  private fun searchableOptionSet(baseDir: Path): SearchableOptionSetDescriptor {
    baseDir.createDirectories()
    val items = mapOf(
      "com.intellij" to "p-com.intellij-searchableOptions.json",
      PLUGIN_ID to "p-$PLUGIN_ID-searchableOptions.json",
      CONTENT_MODULE to "m-$CONTENT_MODULE-searchableOptions.json",
    )
    for (file in items.values) {
      baseDir.resolve(file).writeText(file)
    }
    return SearchableOptionSetDescriptor(
      index = items.mapValues { (_, file) -> listOf(SearchableOptionSetIndexItem(file = file, size = file.length, hash = file.hashCode().toLong())) },
      baseDir = baseDir,
    )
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
      {"kind": "moduleLibrary", "name": "$PLUGIN_MODULE", "path": "plugins/my/lib/my.jar", "relativeOutputFile": "my.jar"},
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

private fun writeJar(file: Path, vararg entries: Pair<String, String>): Path {
  file.parent.createDirectories()
  ZipOutputStream(Files.newOutputStream(file)).use { out ->
    for ((name, content) in entries) {
      // a fixed time, so the same entries give the same bytes
      out.putNextEntry(ZipEntry(name).also { it.time = 0 })
      out.write(content.encodeToByteArray())
      out.closeEntry()
    }
  }
  return file
}

private fun readEntry(jar: Path, name: String): String {
  ZipFile(jar.toFile()).use { zip ->
    return zip.getInputStream(checkNotNull(zip.getEntry(name)) { "$jar has no $name" }).readAllBytes().decodeToString()
  }
}
