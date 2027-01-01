// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl.plugins

import kotlinx.serialization.json.Json
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

class PublishedPluginValidationTest {
  @Test
  fun `the report names each violation and keeps the order of the manifest`(@TempDir tempDir: Path) {
    val problems = validate(
      tempDir,
      Plugin(module = "intellij.second", id = "test.second", vendor = "Somebody"),
      Plugin(module = "intellij.good", id = "test.good", vendor = "JetBrains"),
      Plugin(module = "intellij.first", id = "test.first", vendor = "Somebody"),
    )

    assertThat(problems.map { it.identity }).containsExactly("test.secondInvalidPluginDescriptorError", "test.firstInvalidPluginDescriptorError")
    assertThat(problems.first().description).startsWith("test.second, InvalidPluginDescriptorError: ").contains("is published not by JetBrains: Somebody")
  }

  @Test
  fun `a plugin without a descriptor has the path of its zip in the report`(@TempDir tempDir: Path) {
    val problems = validate(tempDir, Plugin(module = "intellij.broken", id = null, vendor = "JetBrains"))

    assertThat(problems).isNotEmpty().allSatisfy { assertThat(it.identity).startsWith("intellij.broken-1.0.zip") }
  }

  @Test
  fun `the Air plugin is not validated`(@TempDir tempDir: Path) {
    assertThat(validate(tempDir, Plugin(module = "intellij.air.plugin", id = "test.air", vendor = "Somebody"))).isEmpty()
  }
}

/** A plugin whose [id] is `null` has no descriptor. */
private class Plugin(@JvmField val module: String, @JvmField val id: String?, @JvmField val vendor: String)

private fun validate(tempDir: Path, vararg plugins: Plugin): List<PublishedPluginProblem> {
  val repository = tempDir.resolve("published/repository")
  for (index in listOf("plugins.xml", "auto-uploading/plugins.xml")) {
    repository.resolve(index).createParentDirectories().writeText("<plugins/>")
  }
  for (plugin in plugins) {
    repository.resolve("${plugin.module}-1.0.zip").writeBytes(pluginZip(plugin))
  }
  tempDir.resolve("published/plugins.tsv").writeText(plugins.joinToString("") { "${it.module}\t${it.module}\t\t${it.module}-1.0.zip\n" })
  val out = tempDir.resolve("out").createDirectories().resolve("problems.json")
  PublishedPluginValidator.main(arrayOf("--published-plugins=${tempDir.resolve("published")}", "--out=$out"))
  return Json.decodeFromString(out.readText())
}

private fun pluginZip(plugin: Plugin): ByteArray {
  val jar = "${plugin.module}/lib/${plugin.module}.jar"
  if (plugin.id == null) {
    return zip(jar to zip("empty.txt" to ByteArray(0)))
  }
  val descriptor = """
    <idea-plugin>
      <id>${plugin.id}</id>
      <name>Sample Checks</name>
      <version>1.0</version>
      <vendor>${plugin.vendor}</vendor>
      <description>The sample checks the rules of the published plugins in a unit test.</description>
      <idea-version since-build="271.1" until-build="271.*"/>
      <depends>com.intellij.modules.platform</depends>
    </idea-plugin>
  """.trimIndent()
  return zip(jar to zip("META-INF/plugin.xml" to descriptor.toByteArray()))
}

private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
  val bytes = ByteArrayOutputStream()
  ZipOutputStream(bytes).use { out ->
    for ((name, content) in entries) {
      out.putNextEntry(ZipEntry(name))
      out.write(content)
      out.closeEntry()
    }
  }
  return bytes.toByteArray()
}
