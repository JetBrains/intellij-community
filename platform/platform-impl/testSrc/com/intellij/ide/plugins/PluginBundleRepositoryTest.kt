// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.ide.plugins.marketplace.parseMarketplaceBundleSearch
import com.intellij.ide.plugins.newui.PluginNodeModelBuilderFactory
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.util.BuildNumber
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.junit5.TestApplication
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.writeText

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
@TestApplication
internal class PluginBundleRepositoryTest {
  @TempDir
  lateinit var directory: Path

  private val build = BuildNumber.fromString("271.100")!!

  @Test
  fun `reads Marketplace results with string bundle and plugin IDs`() {
    val response = """
      [
        {
          "bundleId":"go","name":"Go","version":"1.0",
          "downloadUrl":"https://example.com/go-1.0.json",
          "corePlugins":[{"id":9568,"xmlId":"example.go","name":"Go"},{"id":10,"xmlId":"example.templates"}],
          "recommendedPlugins":[{"id":11,"xmlId":"example.extra"}],
          "replaces":null
        }
      ]
    """.trimIndent()
    val results = response.byteInputStream().use(::parseMarketplaceBundleSearch)
    val entry = PluginBundleRepository.fromMarketplace(results.single())
    assertThat(entry.isMarketplace).isTrue()
    assertThat(entry.id).isEqualTo(PluginBundleId("go"))
    assertThat(entry.included.map { it.idString }).containsExactly("example.go", "example.templates")
    assertThat(entry.recommended.map { it.idString }).containsExactly("example.extra")
    assertThat(entry.descriptorUri).isEqualTo(URI("https://example.com/go-1.0.json"))

    val descriptorFile = directory.resolve("go-1.0.json")
    descriptorFile.writeText(bundleJson())
    val downloaded = PluginBundleRepository.loadDescriptorFile(entry.copy(descriptorUri = descriptorFile.toUri()))
    assertThat(downloaded.descriptor.buildRange.since).isEqualTo(BuildNumber.fromString("271.0"))
    assertThat(downloaded.descriptor.vendor).isEqualTo("JetBrains")
  }

  @Test
  fun `returns plugins and bundles from a mixed repository`() {
    val plugin = """
      <category name="Languages">
        <idea-plugin>
          <id>example.go</id>
          <name>Go</name>
          <version>1.0</version>
          <download-url>go.zip</download-url>
        </idea-plugin>
      </category>
    """.trimIndent()
    val url = writeRepository(bundleRecord("1.0", entries = PLUGIN_ENTRIES), plugin, """<bundle id="invalid"><id>invalid</id></bundle>""")

    val result = loadRepository(url)
    val pluginModel = result.plugins.single()
    assertThat(pluginModel.pluginId).isEqualTo(PluginId.getId("example.go"))
    assertThat(pluginModel.name).isEqualTo("Go")
    assertThat(pluginModel.downloadUrl).isEqualTo("go.zip")
    assertThat(result.bundles.map { it.id }).containsExactly(PluginBundleId("go"))
    assertThat(result.bundleErrors).singleElement().asString().contains("record 2", "name")

    val plugins = RepositoryHelper.loadPluginModels(url, build, null, PluginNodeModelBuilderFactory)
    assertThat(plugins.map { it.pluginId }).containsExactly(pluginModel.pluginId)
  }

  @Test
  fun `selects the latest compatible version for each bundle ID`() {
    val url = writeRepository(
      bundleRecord("1.0", attributes = """until-build="271.100""""),
      bundleRecord("1.10", attributes = """since-build="271" until-build="271.9999" replaces="GoLand"""", entries = PLUGIN_ENTRIES),
      bundleRecord("1.9"),
      bundleRecord("1.11", attributes = """since-build="272""""),
      bundleRecord("2.0", attributes = """until-build="271.99""""),
      bundleRecord("3.0", bundleId = "ruby", downloadUrl = "https://example.com/ruby.json"),
      "<category>${bundleRecord("4.0")}</category>",
    )

    val result = loadRepository(url)
    assertThat(result.bundleErrors).isEmpty()
    assertThat(result.plugins).isEmpty()
    assertThat(result.bundles.map { it.id to it.version }).containsExactly(
      PluginBundleId("go") to "1.10",
      PluginBundleId("ruby") to "3.0",
    )
    val entry = result.bundles.first()
    assertThat(entry.name).isEqualTo("Go")
    assertThat(entry.vendor).isEqualTo("JetBrains")
    assertThat(entry.replaces).isEqualTo("GoLand")
    assertThat(entry.included.map { it.idString }).containsExactly("example.go", "example.templates")
    assertThat(entry.recommended.map { it.idString }).containsExactly("example.extra")
    assertThat(result.bundles.last().descriptorUri).isEqualTo(URI("https://example.com/ruby.json"))
    assertThat(result.bundles.last().included).isEmpty()
    assertThat(result.bundles.last().recommended).isEmpty()
    assertThat(RepositoryHelper.loadPluginModels(url, build, null, PluginNodeModelBuilderFactory)).isEmpty()
  }

  @Test
  @Suppress("HttpUrlsUsage")
  fun `reports invalid bundle records and continues reading`() {
    val xml = repositoryXml(
      bundleRecord("2.0", entries = """<included-plugin/><recommended-plugin id="example.go"/>"""),
      bundleRecord("3.0", entries = """<included-plugin id="example.go"/><recommended-plugin id="example.go"/>"""),
      bundleRecord("4.0", downloadUrl = "ftp://example.com/go.json"),
      bundleRecord("5.0", attributes = """since-build="272" until-build="271.*""""),
      bundleRecord("6.0", downloadUrl = "file with spaces.json"),
      bundleRecord("7.0", bundleId = "team/go"),
      bundleRecord("8.0", bundleId = ""),
      bundleRecord("1.0"),
    ).toByteArray()
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/repo.xml") { exchange ->
      exchange.sendResponseHeaders(200, xml.size.toLong())
      exchange.responseBody.use { it.write(xml) }
    }
    val url = "http://127.0.0.1:${server.address.port}/repo.xml?channel=eap"

    val warnings = mutableListOf<String>()
    server.start()
    val result = try {
      LoggedErrorProcessor.executeWith(object : LoggedErrorProcessor() {
        override fun processWarn(category: String, message: String, t: Throwable?): Boolean {
          if (category == "#${RepositoryHelper::class.java.name}" && message.startsWith("Invalid bundle records")) {
            warnings.add(message)
            return false
          }
          return true
        }
      }).use { loadRepository(url) }
    }
    finally {
      server.stop(0)
    }
    assertThat(result.bundles.map { it.version }).containsExactly("1.0")
    assertThat(result.bundleErrors).hasSize(7)
    assertThat(result.bundleErrors[0]).contains("record 1", "included-plugin[0]")
    assertThat(result.bundleErrors[1]).contains("record 2", "Duplicate plugin ID")
    assertThat(result.bundleErrors[2]).contains("record 3", "download-url")
    assertThat(result.bundleErrors[3]).contains("record 4", "since", "until")
    assertThat(result.bundleErrors[4]).contains("record 5", "download-url")
    assertThat(result.bundleErrors[5]).contains("record 6", "Bundle id")
    assertThat(result.bundleErrors[6]).contains("record 7", "attribute 'id'")
    assertThat(warnings).containsExactly("Invalid bundle records in repository '$url'\n${result.bundleErrors.joinToString("\n")}")
  }

  @Test
  fun `loads a descriptor on demand from a local repository`() {
    val url = writeRepository(
      bundleRecord("1.0", attributes = """since-build="271" until-build="271.9999"""", entries = PLUGIN_ENTRIES),
    )

    val entry = loadRepository(url).bundles.single()
    val descriptorFile = directory.resolve("go-1.0.json")
    assertThat(entry.repositoryUrl).isEqualTo(url)
    assertThat(entry.descriptorUri).isEqualTo(descriptorFile.toUri())

    val content = bundleJson().replace("\n", "\r\n").toByteArray()
    Files.write(descriptorFile, content)
    val downloaded = PluginBundleRepository.loadDescriptorFile(entry)
    val descriptor = downloaded.descriptor
    assertThat(descriptor.id).isEqualTo(entry.id)
    assertThat(descriptor.description).isEqualTo("Go tools")
    assertThat(descriptor.icon).isEqualTo("data:image/png;base64,AA==")
    assertThat(descriptor.productCode).isEqualTo("GO")

    assertThat(PluginBundleRegistry(directory).registerIfAbsent(downloaded)).isTrue()
    val saved = Files.newDirectoryStream(directory.resolve("plugin-bundles")).use { it.single() }
    assertThat(Files.readAllBytes(saved)).isEqualTo(content)
  }

  @Test
  fun `rejects invalid descriptors and mismatches with repository records`() {
    val url = writeRepository(
      bundleRecord("1.0", attributes = """since-build="271" until-build="271.*"""", entries = PLUGIN_ENTRIES),
    )
    val entry = loadRepository(url).bundles.single()
    val descriptorFile = directory.resolve("go-1.0.json")
    val valid = bundleJson()
    val mismatches = listOf(
      "id" to valid.replace("\"go\"", "\"ruby\""),
      "version" to valid.replace("\"1.0\"", "\"2.0\""),
      "build range" to valid.replace("\"271.*\"", "\"272.*\""),
      "included" to valid.replace("\"example.go\", \"example.templates\"", "\"example.templates\", \"example.go\""),
      "recommended" to valid.replace("\"example.extra\"", "\"example.other\""),
    )
    for ((field, descriptor) in mismatches) {
      descriptorFile.writeText(descriptor)
      assertThatThrownBy { PluginBundleRepository.loadDescriptorFile(entry) }
        .isInstanceOf(IOException::class.java)
        .hasMessageContaining("'$field'")
    }

    descriptorFile.writeText("{")
    assertThatThrownBy { PluginBundleRepository.loadDescriptorFile(entry) }
      .isInstanceOf(IOException::class.java)
      .hasMessageContaining("Invalid descriptor")
  }

  @Test
  @Suppress("HttpUrlsUsage")
  fun `resolves descriptor links from the configured repository URL`() {
    val requests = CopyOnWriteArrayList<URI>()
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val origin = "http://127.0.0.1:${server.address.port}"
    server.createContext("/repo.xml") { exchange ->
      requests.add(exchange.requestURI)
      exchange.responseHeaders.add("Location", "/releases/repo.xml?channel=stable")
      exchange.sendResponseHeaders(302, -1)
      exchange.close()
    }
    val xml = repositoryXml(
      bundleRecord("1.0", downloadUrl = "bundles/go.json"),
      """<plugin id="example.go" url="go.zip" version="1.0"/>""",
      bundleRecord("1.0", bundleId = "ruby", downloadUrl = "?descriptor=ruby"),
    ).toByteArray()
    server.createContext("/releases/repo.xml") { exchange ->
      requests.add(exchange.requestURI)
      exchange.sendResponseHeaders(200, xml.size.toLong())
      exchange.responseBody.use { it.write(xml) }
    }
    val json = """{"id":"go","name":"Go","vendor":"JetBrains","version":"1.0","description":""}""".toByteArray()
    server.createContext("/bundles/go.json") { exchange ->
      requests.add(exchange.requestURI)
      exchange.sendResponseHeaders(200, json.size.toLong())
      exchange.responseBody.use { it.write(json) }
    }

    server.start()
    try {
      val repositoryUrl = "$origin/repo.xml?channel=stable"
      val content = loadRepository(repositoryUrl)
      assertThat(content.plugins.map { it.pluginId }).containsExactly(PluginId.getId("example.go"))
      val entry = content.bundles.first()
      assertThat(entry.repositoryUrl).isEqualTo(repositoryUrl)
      assertThat(entry.descriptorUri).isEqualTo(URI("$origin/bundles/go.json"))
      assertThat(content.bundles.last().descriptorUri).isEqualTo(URI("$origin/repo.xml?descriptor=ruby"))
      assertThat(requests.map { it.path }).containsExactly("/repo.xml", "/releases/repo.xml")
      assertThat(requests.first().query.split('&')).contains("channel=stable", "build=271.100")
      assertThat(PluginBundleRepository.loadDescriptorFile(entry).descriptor.id).isEqualTo(entry.id)
      assertThat(requests.last()).isEqualTo(URI("/bundles/go.json"))
    }
    finally {
      server.stop(0)
    }
  }

  private fun loadRepository(url: String): RepositoryHelper.CustomRepositoryContent =
    RepositoryHelper.loadCustomRepository(url, build, null, PluginNodeModelBuilderFactory)

  private fun writeRepository(vararg contents: String): String {
    val file = directory.resolve("repo.xml")
    file.writeText(repositoryXml(*contents))
    return file.toUri().toString()
  }
}

private val PLUGIN_ENTRIES = """
  <included-plugin id="example.go"/>
  <included-plugin id="example.templates"/>
  <recommended-plugin id="example.extra"/>
""".trimIndent()

private fun repositoryXml(vararg contents: String): String = contents.joinToString("\n", "<plugin-repository>\n", "\n</plugin-repository>")

private fun bundleRecord(
  version: String,
  bundleId: String = "go",
  attributes: String = "",
  downloadUrl: String = "$bundleId-$version.json",
  entries: String = "",
): String = """
  <bundle id="$bundleId" name="Go" vendor="JetBrains" version="$version" download-url="$downloadUrl" $attributes>
    $entries
  </bundle>
""".trimIndent()

private fun bundleJson(): String = """
  {
    "id": "go",
    "name": "Go",
    "vendor": "JetBrains",
    "version": "1.0",
    "description": "Go tools",
    "since": "IU-271.0",
    "until": "271.*",
    "included": ["example.go", "example.templates"],
    "recommended": ["example.extra"],
    "icon": "data:image/png;base64,AA==",
    "productCode": "GO"
  }
""".trimIndent()
