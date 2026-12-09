// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.util.io.write
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.jetbrains.intellij.build.productLayout.PluginBundleSpec
import org.w3c.dom.Element
import org.w3c.dom.NodeList
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.nio.file.Path
import java.util.Base64
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.readText
import kotlin.io.path.writeText

class PluginRepositoryXmlGeneratorTest {
  @Test
  fun `publishes bundle descriptors beside the mixed repository index`(@TempDir tmpDir: Path) {
    val plugin = PluginRepositorySpec(tmpDir.resolve("auto-uploading/go.zip"), """
      <idea-plugin><id>sample.go</id><name>Go</name><vendor>Team</vendor><version>271.4375</version></idea-plugin>
    """.trimIndent().encodeToByteArray())
    plugin.pluginZip.write(byteArrayOf(1))
    val icon = "<svg xmlns=\"http://www.w3.org/2000/svg\"/>"
    val iconFile = tmpDir.resolve("go.svg").apply { writeText(icon) }
    val bundle = PluginBundleSpec(
      id = "go",
      name = "Go & \"Tools\"",
      vendor = "Team",
      description = "Develop Go applications.",
      included = listOf("sample.go", "sample.tools"),
      recommended = listOf("sample.extra"),
      iconSvg = iconFile,
      productCode = "GO",
      replaces = "GoLand",
    )
    val build = "271.4375"
    val index = generatePluginRepositoryMetaFileForTests(listOf(plugin), tmpDir, build, listOf(bundle))
    val pluginOnlyIndex = generatePluginRepositoryMetaFileForTests(listOf(plugin), tmpDir.resolve("auto-uploading"), build)
    val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
    val root = parser.parse(index.toFile()).documentElement
    val record = root.getElementsByTagName("bundle").item(0) as Element
    Assertions.assertSame(root, record.parentNode)
    Assertions.assertEquals("sample.go", root.getElementsByTagName("id").item(0).textContent)
    Assertions.assertEquals("auto-uploading/go.zip", root.getElementsByTagName("download-url").item(0).textContent)
    Assertions.assertEquals(0, parser.parse(pluginOnlyIndex.toFile()).getElementsByTagName("bundle").length)

    val url = record.getAttribute("download-url")
    Assertions.assertEquals("bundles/go.json", url)
    val json = Json.parseToJsonElement(index.resolveSibling(url).readText()).jsonObject
    for ((attribute, field) in mapOf("id" to "id", "name" to "name", "vendor" to "vendor",
                                     "version" to "version", "since-build" to "since", "until-build" to "until", "replaces" to "replaces")) {
      Assertions.assertEquals(json.getValue(field).jsonPrimitive.content, record.getAttribute(attribute))
    }
    Assertions.assertEquals(bundle.name, record.getAttribute("name"))
    Assertions.assertEquals(bundle.included, record.getElementsByTagName("included-plugin").pluginIds())
    Assertions.assertEquals(bundle.recommended, record.getElementsByTagName("recommended-plugin").pluginIds())
    Assertions.assertEquals(bundle.included, json.getValue("included").jsonArray.map { it.jsonPrimitive.content })
    Assertions.assertEquals(bundle.recommended, json.getValue("recommended").jsonArray.map { it.jsonPrimitive.content })
    Assertions.assertEquals(bundle.description, json.getValue("description").jsonPrimitive.content)
    Assertions.assertEquals("GO", json.getValue("productCode").jsonPrimitive.content)
    val encodedIcon = json.getValue("icon").jsonPrimitive.content
    Assertions.assertTrue(encodedIcon.startsWith("data:image/svg+xml;base64,"))
    Assertions.assertEquals(icon, Base64.getDecoder().decode(encodedIcon.substringAfter(',')).decodeToString())
    for (field in listOf("version", "since", "until")) {
      Assertions.assertEquals(build, json.getValue(field).jsonPrimitive.content)
    }
  }

  // IJPL-148728
  @Test
  fun testDownloadUrlsAreProperlyEncoded(@TempDir tmpDir: Path) {
    val pluginPath = tmpDir.resolve("auto-uploading/JPA Buddy-251.20241018.zip")
    pluginPath.write("hello".toByteArray())

    generatePluginRepositoryMetaFileForTests(
      listOf(
        PluginRepositorySpec(pluginPath, """
          <idea-plugin>
            <id>com.example.empty-plugin</id>
            <name>Empty plugin</name>
            <vendor>Me</vendor>
          </idea-plugin>
        """.trimIndent().toByteArray())
      ),
      tmpDir.resolve("custom-repo"),
      "251.239"
    )

    val pluginsXml = tmpDir.resolve("custom-repo/plugins.xml").toUri().toURL()
    val expectedDownloadUrl = "../auto-uploading/JPA%20Buddy-251.20241018.zip"

    Assertions.assertEquals("""
        <?xml version="1.0" encoding="UTF-8"?>
        <plugin-repository>
          <category name="Misc">
        <idea-plugin size="5">
          <name>Empty plugin</name>
          <id>com.example.empty-plugin</id>
          <version>null</version>
          <idea-version since-build="251.239" until-build="251.239"/>
          <vendor>Me</vendor>
          <download-url>$expectedDownloadUrl</download-url>
          
          
        </idea-plugin>  </category>
        </plugin-repository>

    """.trimIndent(), pluginsXml.readText())

    val downloadUrl = URL(pluginsXml, expectedDownloadUrl)
    Assertions.assertTrue(downloadUrl.readBytes().isNotEmpty(), "Downloading by relative path should work")
    Assertions.assertDoesNotThrow { URI(expectedDownloadUrl) }

    // the following works, yet URL spec prohibits unencoded spaces
    // the assertion is here mostly to be notified if this behavior ever changes (which is unlikely)
    // however, if it does, it may cause a regression
    val literalSpaceDownloadUrl = expectedDownloadUrl.replace("%20", " ")
    Assertions.assertDoesNotThrow {
      val wrongUrl = URL(pluginsXml, literalSpaceDownloadUrl)
      Assertions.assertTrue(wrongUrl.readBytes().isNotEmpty())
    }
    Assertions.assertThrows(URISyntaxException::class.java) {
      URI(literalSpaceDownloadUrl)
    }
  }

  private fun NodeList.pluginIds(): List<String> = List(length) { (item(it) as Element).getAttribute("id") }
}
