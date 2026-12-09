// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.util.BuildNumber
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
internal class PluginBundleDescriptorReaderTest {
  @Test
  fun `reads the Go bundle descriptor`() {
    val bundle = readDescriptor(bundleJson(
      """"since": "271"""",
      """"until": "271.*"""",
      """"included": ["org.jetbrains.plugins.go", "example.go.templates"]""",
      """"recommended": ["example.go.extra"]""",
      """"icon": "$GO_ICON"""",
      """"productCode": "GO"""",
      """"replaces": "GoLand"""",
    ))

    assertThat(bundle.id).isEqualTo(PluginBundleId("com.jetbrains.bundle.go"))
    assertThat(bundle.name).isEqualTo("Go")
    assertThat(bundle.vendor).isEqualTo("JetBrains")
    assertThat(bundle.version).isEqualTo("2027.1")
    assertThat(bundle.description).isEqualTo("Everything GoLand ships for the Unified IDE.")
    assertThat(bundle.buildRange.since).isEqualTo(build("271"))
    assertThat(bundle.buildRange.until).isEqualTo(build("271.*"))
    assertThat(bundle.included).containsExactly(PluginId.getId("org.jetbrains.plugins.go"), PluginId.getId("example.go.templates"))
    assertThat(bundle.recommended).containsExactly(PluginId.getId("example.go.extra"))
    assertThat(bundle.icon).isEqualTo(GO_ICON)
    assertThat(bundle.productCode).isEqualTo("GO")
    assertThat(bundle.replaces).isEqualTo("GoLand")
  }

  @Test
  fun `defaults omitted optional fields`() {
    val bundle = readDescriptor(bundleJson())

    assertThat(bundle.included).isEmpty()
    assertThat(bundle.recommended).isEmpty()
    assertThat(bundle.icon).isNull()
    assertThat(bundle.productCode).isNull()
    assertThat(bundle.replaces).isNull()
    assertThat(bundle.buildRange.since).isNull()
    assertThat(bundle.buildRange.until).isNull()
    assertThat(bundle.isCompatibleWith(build("271.100"))).isTrue()
  }

  @Test
  fun `treats null optional strings as omitted`() {
    val bundle = readDescriptor(bundleJson(
      """"since": null""", """"until": null""", """"icon": null""", """"productCode": null""", """"replaces": null""",
    ))

    assertThat(bundle).isEqualTo(readDescriptor(bundleJson()))
    assertInvalid(bundleJson().replace(""""vendor": "JetBrains"""", """"vendor": null"""), "vendor")
  }

  @Test
  fun `accepts explicit empty plugin lists`() {
    val bundle = readDescriptor(bundleJson(""""included": []""", """"recommended": []"""))

    assertThat(bundle.included).isEmpty()
    assertThat(bundle.recommended).isEmpty()
  }

  @Test
  fun `checks inclusive plugin build bounds`() {
    val bounded = readDescriptor(bundleJson(""""since": "271.100"""", """"until": "271.200""""))
    assertThat(bounded.isCompatibleWith(build("271.99"))).isFalse()
    assertThat(bounded.isCompatibleWith(build("271.100"))).isTrue()
    assertThat(bounded.isCompatibleWith(build("271.200"))).isTrue()
    assertThat(bounded.isCompatibleWith(build("271.201"))).isFalse()

    val lowerOnly = readDescriptor(bundleJson(""""since": "271""""))
    assertThat(lowerOnly.isCompatibleWith(build("270.100"))).isFalse()
    assertThat(lowerOnly.isCompatibleWith(build("272.100"))).isTrue()

    val upperOnly = readDescriptor(bundleJson(""""until": "271.*""""))
    assertThat(upperOnly.isCompatibleWith(build("270.100"))).isTrue()
    assertThat(upperOnly.isCompatibleWith(build("271.SNAPSHOT"))).isTrue()
    assertThat(upperOnly.isCompatibleWith(build("272.100"))).isFalse()
  }

  @Test
  fun `normalizes legacy repository upper bounds`() {
    val bundle = readDescriptor(bundleJson(""""until": "271.9999""""))

    assertThat(bundle.buildRange.until).isEqualTo(build("271.*"))
    assertThat(bundle.isCompatibleWith(build("271.SNAPSHOT"))).isTrue()
    assertThat(bundle.isCompatibleWith(build("272.100"))).isFalse()
  }

  @Test
  fun `rejects malformed JSON and invalid descriptor fields`() {
    assertThatThrownBy { readDescriptor("{") }.isInstanceOf(IllegalArgumentException::class.java)
    assertThatThrownBy { readDescriptor("${bundleJson()} {}") }.isInstanceOf(IllegalArgumentException::class.java)
    assertInvalid("[]", "JSON object")
    assertInvalid("{}", "id")
    assertInvalid("""{"id": 1}""", "id")
    assertInvalid(bundleJson(""""included": "org.jetbrains.plugins.go""""), "included")
    assertInvalid(bundleJson(""""recommended": [{"id": "example.go.extra"}]"""), "recommended[0]")
    assertInvalid(bundleJson(""""included": [""]"""), "included[0]")
    assertInvalid(bundleJson(""""since": "latest""""), "since")
    assertInvalid(bundleJson(""""until": "latest""""), "until")
    assertInvalid(bundleJson(""""since": "272"""", """"until": "271.*""""), "since")
  }

  @Test
  fun `validates the bundle ID pattern`() {
    val json = bundleJson()
    for (id in listOf("../go", "team/go", "go tools", "go:tools", "gö")) {
      assertInvalid(json.replace("com.jetbrains.bundle.go", id), "Bundle id")
    }
    val descriptor = readDescriptor(json.replace("com.jetbrains.bundle.go", "Go.tools_2-1"))
    assertThat(descriptor.id).isEqualTo(PluginBundleId("Go.tools_2-1"))
  }

  @Test
  fun `rejects duplicate plugin entries`() {
    assertInvalid(bundleJson(""""included": ["example.plugin", "example.plugin"]"""), "included[1]")
    assertInvalid(bundleJson(""""recommended": ["example.plugin", "example.plugin"]"""), "recommended[1]")
    assertInvalid(bundleJson(""""included": ["example.plugin"]""", """"recommended": ["example.plugin"]"""), "recommended[0]")
  }

  @Test
  fun `rejects invalid embedded icons`() {
    assertInvalid(bundleJson(""""icon": "https://example.com/go.svg""""), "icon")
    assertInvalid(bundleJson(""""icon": "data:text/plain,Go""""), "icon")
    assertInvalid(bundleJson(""""icon": "data:image/svg+xml;base64,invalid?""""), "icon")
    assertInvalid(bundleJson(""""icon": "data:image/svg+xml;base64,""""), "icon")
  }

  private fun assertInvalid(json: String, messagePart: String) {
    assertThatThrownBy { readDescriptor(json) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining(messagePart)
  }

  private fun readDescriptor(json: String): PluginBundleDescriptor = json.byteInputStream().use(PluginBundleDescriptorReader::read)

  private fun bundleJson(vararg fields: String): String = (listOf(REQUIRED_FIELDS.trimIndent()) + fields)
    .joinToString(prefix = "{\n", separator = ",\n", postfix = "\n}")

  private fun build(value: String): BuildNumber = requireNotNull(BuildNumber.fromString(value))

  companion object {
    private const val REQUIRED_FIELDS = """
      "id": "com.jetbrains.bundle.go",
      "name": "Go",
      "vendor": "JetBrains",
      "version": "2027.1",
      "description": "Everything GoLand ships for the Unified IDE."
    """
    private const val GO_ICON = "data:image/svg+xml;base64," +
                                "PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHdpZHRoPSIxIiBoZWlnaHQ9IjEiLz4="
  }
}
