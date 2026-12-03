// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.json.networknt.wrapper

import com.intellij.json.JsonFileType
import com.intellij.json.psi.JsonFile
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.jsonSchema.extension.JsonLikePsiWalker
import com.networknt.schema.path.NodePath
import com.networknt.schema.path.PathType
import org.assertj.core.api.Assertions.assertThat
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Test

@TestApplication
class PsiLocationIndexTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  private fun buildIndex(@Language("JSON") json: String): PsiLocationIndex {
    val psiFile = myFixture.configureByText(JsonFileType.INSTANCE, json) as JsonFile
    return runReadActionBlocking {
      val rootElement = psiFile.topLevelValue!!
      val walker = JsonLikePsiWalker.getWalker(rootElement)!!
      PsiLocationIndex.build(walker, rootElement)
    }
  }

  @Test
  fun `test empty object builds index with root`() {
    val index = buildIndex("{}")
    assertThat(index.resolve(NodePath(PathType.JSON_POINTER))).isNotNull
  }

  @Test
  fun `test flat properties are indexed`() {
    val index = buildIndex("""{"name": "Alice", "age": 30}""")
    runReadActionBlocking {
      val root = NodePath(PathType.JSON_POINTER)
      assertThat(index.resolve(root)).isNotNull

      val namePath = root.append("name")
      assertThat(index.resolve(namePath)).isNotNull
      assertThat(index.resolve(namePath)!!.text).isEqualTo("\"Alice\"")

      val agePath = root.append("age")
      assertThat(index.resolve(agePath)).isNotNull
      assertThat(index.resolve(agePath)!!.text).isEqualTo("30")
    }
  }

  @Test
  fun `test nested objects are indexed`() {
    val index = buildIndex("""{"address": {"city": "NYC", "zip": "10001"}}""")
    runReadActionBlocking {
      val root = NodePath(PathType.JSON_POINTER)

      val addressPath = root.append("address")
      assertThat(index.resolve(addressPath)).isNotNull

      val cityPath = addressPath.append("city")
      assertThat(index.resolve(cityPath)).isNotNull
      assertThat(index.resolve(cityPath)!!.text).isEqualTo("\"NYC\"")
    }
  }

  @Test
  fun `test array elements are indexed`() {
    val index = buildIndex("""{"items": [10, 20, 30]}""")
    runReadActionBlocking {
      val root = NodePath(PathType.JSON_POINTER)

      val itemsPath = root.append("items")
      assertThat(index.resolve(itemsPath)).isNotNull

      val item0 = itemsPath.append(0)
      assertThat(index.resolve(item0)).isNotNull
      assertThat(index.resolve(item0)!!.text).isEqualTo("10")

      val item2 = itemsPath.append(2)
      assertThat(index.resolve(item2)).isNotNull
      assertThat(index.resolve(item2)!!.text).isEqualTo("30")
    }
  }

  @Test
  fun `test nested array of objects`() {
    val index = buildIndex("""{"items": [{"name": "a"}, {"name": "b"}]}""")
    runReadActionBlocking {
      val root = NodePath(PathType.JSON_POINTER)

      val item0Name = root.append("items").append(0).append("name")
      assertThat(index.resolve(item0Name)).isNotNull
      assertThat(index.resolve(item0Name)!!.text).isEqualTo("\"a\"")

      val item1Name = root.append("items").append(1).append("name")
      assertThat(index.resolve(item1Name)).isNotNull
      assertThat(index.resolve(item1Name)!!.text).isEqualTo("\"b\"")
    }
  }

  @Test
  fun `test resolvePropertyName returns key element`() {
    val index = buildIndex("""{"name": "Alice"}""")
    runReadActionBlocking {
      val root = NodePath(PathType.JSON_POINTER)

      val nameElement = index.resolvePropertyName(root, "name")
      assertThat(nameElement).isNotNull
      assertThat(nameElement!!.text).isEqualTo("\"name\"")
    }
  }

  @Test
  fun `test resolvePropertyValue returns value element`() {
    val index = buildIndex("""{"name": "Alice"}""")
    runReadActionBlocking {
      val root = NodePath(PathType.JSON_POINTER)

      val valueElement = index.resolvePropertyValue(root, "name")
      assertThat(valueElement).isNotNull
      assertThat(valueElement!!.text).isEqualTo("\"Alice\"")
    }
  }

  @Test
  fun `test missing path returns null`() {
    val index = buildIndex("""{"name": "Alice"}""")
    val root = NodePath(PathType.JSON_POINTER)

    assertThat(index.resolve(root.append("nonexistent"))).isNull()
    assertThat(index.resolvePropertyName(root, "nonexistent")).isNull()
    assertThat(index.resolvePropertyValue(root, "nonexistent")).isNull()
  }

  @Test
  fun `test deeply nested path`() {
    val index = buildIndex("""{"a": {"b": {"c": {"d": "deep"}}}}""")
    runReadActionBlocking {
      val root = NodePath(PathType.JSON_POINTER)

      val deepPath = root.append("a").append("b").append("c").append("d")
      assertThat(index.resolve(deepPath)).isNotNull
      assertThat(index.resolve(deepPath)!!.text).isEqualTo("\"deep\"")
    }
  }

  @Test
  fun `test mixed arrays and objects`() {
    val index = buildIndex("""
      {
        "users": [
          {"name": "Alice", "tags": ["admin", "user"]},
          {"name": "Bob", "tags": ["user"]}
        ]
      }
    """.trimIndent())
    runReadActionBlocking {
      val root = NodePath(PathType.JSON_POINTER)

      // users[0].tags[1]
      val tag = root.append("users").append(0).append("tags").append(1)
      assertThat(index.resolve(tag)).isNotNull
      assertThat(index.resolve(tag)!!.text).isEqualTo("\"user\"")

      // users[1].name
      val bobName = root.append("users").append(1).append("name")
      assertThat(index.resolve(bobName)).isNotNull
      assertThat(index.resolve(bobName)!!.text).isEqualTo("\"Bob\"")
    }
  }
}
