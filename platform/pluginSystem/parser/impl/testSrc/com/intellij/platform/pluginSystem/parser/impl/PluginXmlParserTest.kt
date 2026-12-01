// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.pluginSystem.parser.impl

import com.intellij.platform.pluginSystem.parser.impl.elements.ModuleLoadingRuleValue
import com.intellij.util.xml.dom.NoOpXmlInterner
import com.intellij.util.xml.dom.XmlInterner
import org.assertj.core.api.Assertions
import org.junit.jupiter.api.Test

class PluginXmlParserTest {

  @Test
  fun `plugin xml with BOM is parsed correctly`() {
    val xml = """
      <idea-plugin>
        <id>test.plugin</id>
        <name>Test Plugin</name>
      </idea-plugin>
    """.trimIndent()

    // UTF-8 BOM: 0xEF 0xBB 0xBF
    val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    val xmlWithBom = bom + xml.toByteArray()

    val descriptor = parseBytes(xmlWithBom)

    Assertions.assertThat(descriptor.id).isEqualTo("test.plugin")
    Assertions.assertThat(descriptor.name).isEqualTo("Test Plugin")
  }

  @Test
  fun `content module required-if-available attribute parsing`() {
    val xml = """
      <idea-plugin>
        <content>
          <module name="test.module.1" loading="optional" required-if-available="some.dependency"/>
          <module name="test.module.2" loading="required"/>
          <module name="test.module.3" required-if-available="another.dependency"/>
          <module name="test.module.4" required-if-available=""/>
        </content>
      </idea-plugin>
    """.trimIndent()

    val descriptor = parse(xml)

    Assertions.assertThat(descriptor.contentModules).hasSize(4)

    // Test first module with required-if-available attribute
    val module1 = descriptor.contentModules[0]
    Assertions.assertThat(module1.name).isEqualTo("test.module.1")
    Assertions.assertThat(module1.loadingRule).isEqualTo(ModuleLoadingRuleValue.OPTIONAL)
    Assertions.assertThat(module1.requiredIfAvailable).isEqualTo("some.dependency")

    // Test second module without required-if-available attribute
    val module2 = descriptor.contentModules[1]
    Assertions.assertThat(module2.name).isEqualTo("test.module.2")
    Assertions.assertThat(module2.loadingRule).isEqualTo(ModuleLoadingRuleValue.REQUIRED)
    Assertions.assertThat(module2.requiredIfAvailable).isNull()

    // Test third module with required-if-available but default loading
    val module3 = descriptor.contentModules[2]
    Assertions.assertThat(module3.name).isEqualTo("test.module.3")
    Assertions.assertThat(module3.loadingRule).isEqualTo(ModuleLoadingRuleValue.OPTIONAL)
    Assertions.assertThat(module3.requiredIfAvailable).isEqualTo("another.dependency")

    // Test fourth module with empty value in required-if-available
    val module4 = descriptor.contentModules[3]
    Assertions.assertThat(module4.name).isEqualTo("test.module.4")
    Assertions.assertThat(module4.loadingRule).isEqualTo(ModuleLoadingRuleValue.OPTIONAL)
    Assertions.assertThat(module4.requiredIfAvailable).isNull()
  }

  @Test
  fun `technology elements are parsed in the declaration order`() {
    val xml = """
      <idea-plugin>
        <technology id="rust" name="Rust" description="The Rust language and Cargo" icon="/icons/rust.svg"/>
        <technology id="go"/>
        <technology name="Nameless" icon=""/>
      </idea-plugin>
    """.trimIndent()

    val technologies = parse(xml).technologies

    Assertions.assertThat(technologies).hasSize(3)
    val rust = technologies[0]
    Assertions.assertThat(rust.id).isEqualTo("rust")
    Assertions.assertThat(rust.name).isEqualTo("Rust")
    Assertions.assertThat(rust.description).isEqualTo("The Rust language and Cargo")
    Assertions.assertThat(rust.icon).isEqualTo("/icons/rust.svg")
    val go = technologies[1]
    Assertions.assertThat(go.id).isEqualTo("go")
    Assertions.assertThat(go.name).isNull()
    Assertions.assertThat(go.description).isNull()
    Assertions.assertThat(go.icon).isNull()
    val withoutId = technologies[2]
    Assertions.assertThat(withoutId.id).isNull()
    Assertions.assertThat(withoutId.name).isEqualTo("Nameless")
    Assertions.assertThat(withoutId.icon).isNull()
  }

  @Test
  fun `the installPluginIds attribute is split into trimmed ids`() {
    val xml = """
      <idea-plugin>
        <technology id="jvm" installPluginIds="com.a; com.b;"/>
        <technology id="go" installPluginIds=""/>
        <technology id="rust"/>
      </idea-plugin>
    """.trimIndent()

    val technologies = parse(xml).technologies

    Assertions.assertThat(technologies[0].installPluginIds).containsExactly("com.a", "com.b")
    Assertions.assertThat(technologies[1].installPluginIds).isEmpty()
    Assertions.assertThat(technologies[2].installPluginIds).isEmpty()
  }

  @Test
  fun `a descriptor without technology elements has no technologies`() {
    Assertions.assertThat(parse("<idea-plugin><id>test.plugin</id></idea-plugin>").technologies).isEmpty()
  }

  @Test
  fun `a technology-neutral element marks the descriptor`() {
    val xml = """
      <idea-plugin>
        <technology-neutral/>
        <technology id="rust"/>
      </idea-plugin>
    """.trimIndent()

    val descriptor = parse(xml)

    Assertions.assertThat(descriptor.isTechnologyNeutral).isTrue()
    Assertions.assertThat(descriptor.technologies).hasSize(1)
  }

  @Test
  fun `a descriptor without a technology-neutral element is not marked`() {
    Assertions.assertThat(parse("<idea-plugin><technology id=\"rust\"/></idea-plugin>").isTechnologyNeutral).isFalse()
  }

  @Test
  fun `workspace elements go to the workspace container`() {
    val xml = """
      <idea-plugin>
        <extensions defaultExtensionNs="com.intellij">
          <workspaceService serviceImplementation="a.Service"/>
        </extensions>
        <workspaceListeners>
          <listener class="a.Listener" topic="a.Topic"/>
        </workspaceListeners>
      </idea-plugin>
    """.trimIndent()

    val descriptor = parse(xml)

    val workspace = descriptor.workspaceElementsContainer
    Assertions.assertThat(workspace.services.map { it.serviceImplementation }).containsExactly("a.Service")
    Assertions.assertThat(workspace.listeners.map { it.listenerClassName to it.topicClassName })
      .containsExactly("a.Listener" to "a.Topic")
    Assertions.assertThat(workspace.components).isEmpty()
    Assertions.assertThat(descriptor.extensions).isEmpty()
    for (container in listOf(descriptor.appElementsContainer, descriptor.projectElementsContainer, descriptor.moduleElementsContainer)) {
      Assertions.assertThat(container.services).isEmpty()
      Assertions.assertThat(container.listeners).isEmpty()
      Assertions.assertThat(container.extensionPoints).isEmpty()
      Assertions.assertThat(container.components).isEmpty()
    }
  }

  private fun parse(xml: String): RawPluginDescriptor {
    return parseBytes(xml.toByteArray())
  }

  private fun parseBytes(bytes: ByteArray): RawPluginDescriptor {
    val context = object : PluginDescriptorReaderContext {
      override val interner: XmlInterner = NoOpXmlInterner
      override val isMissingIncludeIgnored: Boolean = true
    }
    return parsePluginXml(bytes, "test-plugin.xml", context, null).build()
  }
}