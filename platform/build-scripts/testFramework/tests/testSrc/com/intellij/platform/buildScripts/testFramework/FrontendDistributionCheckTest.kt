// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.testFramework

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.SoftAssertions
import org.jetbrains.intellij.build.ContentModuleFilter
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class FrontendDistributionCheckTest {
  private val refuseBackend = object : ContentModuleFilter {
    override fun isOptionalModuleIncluded(moduleName: String, pluginMainModuleName: String?): Boolean = !moduleName.endsWith(".backend")
  }

  @Test
  fun `refused module with a body and without a jar is correct`() {
    assertThat(checkPlugin(body = "<![CDATA[<idea-plugin/>]]>", jars = setOf("demo.jar", "demo.frontend.jar"))).isEmpty()
  }

  @Test
  fun `refused module without a body is an error`() {
    assertThat(checkPlugin(body = "", jars = setOf("demo.jar"))).singleElement().asString().contains("'demo.backend'", "no embedded body")
  }

  @Test
  fun `jar of a refused module is an error`() {
    assertThat(checkPlugin(body = "<![CDATA[<idea-plugin/>]]>", jars = setOf("demo.backend.jar")))
      .singleElement().asString().contains("still holds demo.backend.jar")
  }

  @Test
  fun `built-in modules without the client alias are an error`(@TempDir dir: Path) {
    val file = dir.resolve("builtinModules.json")
    Files.writeString(file, """{"layout": [{"name": "com.intellij.modules.platform", "kind": "pluginAlias"}], "fileExtensions": []}""")
    assertThatThrownBy { verifyBuiltInModules(file) }.hasMessageContaining("com.intellij.jetbrains.client")
  }

  @Test
  fun `forbidden built-in module is an error`(@TempDir dir: Path) {
    val file = dir.resolve("builtinModules.json")
    Files.writeString(file, """{"layout": [{"name": "com.intellij.modules.lang", "kind": "pluginAlias"}], "fileExtensions": []}""")
    assertThatThrownBy { verifyBuiltInModules(file, required = emptyList(), forbidden = listOf("com.intellij.modules.lang")) }
      .hasMessageContaining("com.intellij.modules.lang")
  }

  private fun checkPlugin(body: String, jars: Set<String>): List<String?> {
    val pluginXml = """<idea-plugin><content><module name="demo.frontend"/><module name="demo.backend">$body</module></content></idea-plugin>"""
    val softly = SoftAssertions()
    val checked = checkRefusedModules(mainModule = "demo", pluginXml = pluginXml.toByteArray(), jarNames = jars, filter = refuseBackend, softly = softly)
    assertThat(checked).isEqualTo(1)
    return softly.errorsCollected().map { it.message }
  }
}
