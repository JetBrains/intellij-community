// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(SettingsInternalApi::class)

package com.intellij.configurationStore.xml

import com.intellij.configurationStore.__platformSerializer
import com.intellij.testFramework.assertions.Assertions
import com.intellij.util.xmlb.BeanBinding
import com.intellij.util.xmlb.JdomAdapter
import com.intellij.util.xmlb.RootBinding
import com.intellij.util.xmlb.SerializationFilter
import com.intellij.util.xmlb.SettingsInternalApi
import com.intellij.util.xmlb.__json
import org.assertj.core.api.Assertions.assertThat
import org.intellij.lang.annotations.Language
import org.jdom.Element

fun assertSerializer(
  binding: RootBinding,
  bean: Any,
  @Language("XML") expected: String,
  filter: SerializationFilter? = null,
  description: String = "Serialization failure",
): Element {
  val element = if (binding is BeanBinding) binding.serialize(bean = bean, filter = filter, createElementIfEmpty = true)!! else binding.serialize(bean = bean, filter = filter)!!
  Assertions.assertThat(element).`as`(description).isEqualTo(expected)
  return element
}

fun <T : Any> testSerializer(
  @Language("XML") expectedXml: String,
  @Language("JSON") expectedJson: String,
  bean: T,
  filter: SerializationFilter? = null,
  @Language("JSON") expectedJsonByXml: String? = expectedJson,
): T {
  val serializer = __platformSerializer()
  val binding = serializer.getRootBinding(bean.javaClass) as RootBinding

  val expectedTrimmed = expectedXml.trimIndent()
  val element = assertSerializer(bean = bean, binding = binding, expected = expectedTrimmed, filter = filter)

  // test deserializer
  @Suppress("UNCHECKED_CAST")
  val o = binding.deserialize(context = null, element = element, adapter = JdomAdapter) as T
  assertSerializer(bean = o, binding = binding, expected = expectedTrimmed, filter = filter, description = "Deserialization failure")

  val jsonTree = binding.toJson(bean, filter)
  val expectedTree = __json.parseToJsonElement(expectedJson)
  val expectedNormalizedJson = __json.encodeToString(expectedTree)
  assertThat(__json.encodeToString(jsonTree)).isEqualTo(expectedNormalizedJson)

  val deserializedBean = binding.fromJson(currentValue = null, element = expectedTree)!!
  assertThat(__json.encodeToString(binding.toJson(deserializedBean, filter))).`as`("deserialized bean toJson failure").isEqualTo(expectedNormalizedJson)

  assertThat(__json.encodeToString(binding.deserializeToJson(element)))
    .isEqualTo(if (expectedJsonByXml === expectedJson) expectedNormalizedJson else __json.encodeToString(__json.parseToJsonElement(expectedJsonByXml!!)))
  return o
}
