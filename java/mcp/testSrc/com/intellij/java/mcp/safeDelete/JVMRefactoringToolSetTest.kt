// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.mcp.safeDelete

import com.intellij.mcpserver.testFramework.McpToolsetTestBase
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDirectory
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.pathInProjectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.virtualFileFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class JVMRefactoringToolSetTest : McpToolsetTestBase() {
  private val moduleFixture: TestFixture<Module> = projectFixture.moduleFixture("testModule")

  private val sourceRootFixture: TestFixture<PsiDirectory> =
    moduleFixture.sourceRootFixture(pathFixture = projectFixture.pathInProjectFixture(Path.of("src")))

  private val unusedHostSource = """
    |public class UnusedHost {
    |  void unused() { }
    |
    |  void kept() { }
    |}
    |""".trimMargin()

  private val unusedHost by sourceRootFixture.virtualFileFixture("UnusedHost.java", unusedHostSource)

  private val usedTargetSource = """
    |public class UsedTarget {
    |  static void used() { }
    |}
    |""".trimMargin()

  private val usedTarget by sourceRootFixture.virtualFileFixture("UsedTarget.java", usedTargetSource)

  private val usedCallerSource = """
    |public class UsedCaller {
    |  void call() {
    |    UsedTarget.used();
    |  }
    |}
    |""".trimMargin()

  private val usedCaller by sourceRootFixture.virtualFileFixture("UsedCaller.java", usedCallerSource)

  private val twinHostSource = """
    |public class TwinHost {
    |  void twin() { }
    |
    |  void twin(int count) { }
    |}
    |""".trimMargin()

  private val twinHost by sourceRootFixture.virtualFileFixture("TwinHost.java", twinHostSource)

  private val loneClass by sourceRootFixture.virtualFileFixture("LoneClass.java", "public class LoneClass { }\n")

  @BeforeEach
  fun waitForIndexes() {
    sourceRootFixture.get()
    DumbService.getInstance(project).waitForSmartMode()
  }

  @Test
  fun `unused method is deleted`(): Unit = runBlocking(Dispatchers.Default) {
    val result = callSafeDelete(unusedHost) { put("symbolName", JsonPrimitive("unused")) }
    assertTrue(result.applied)
    assertEquals(listOf("src/UnusedHost.java=modify"), result.files)
    val text = unusedHost.text()
    assertTrue("unused" !in text && "kept" in text, text)
  }

  @Test
  fun `preview writes nothing`(): Unit = runBlocking(Dispatchers.Default) {
    val result = callSafeDelete(unusedHost) {
      put("symbolName", JsonPrimitive("unused"))
      put("preview", JsonPrimitive(true))
    }
    assertTrue(result.ok)
    assertFalse(result.applied)
    assertEquals(listOf("src/UnusedHost.java=modify"), result.files)
    assertEquals(unusedHostSource, unusedHost.text())
  }

  @Test
  fun `used method reports conflicts and changes nothing`(): Unit = runBlocking(Dispatchers.Default) {
    usedCaller
    val result = callSafeDelete(usedTarget) { put("symbolName", JsonPrimitive("used")) }
    assertFalse(result.applied)
    assertEquals("conflicts_found", result.errorKind)
    assertTrue("src/UsedCaller.java" in result.conflictFiles, "${result.conflictFiles}")
    assertEquals(usedTargetSource, usedTarget.text())
  }

  @Test
  fun `force deletes a used method and leaves the usage`(): Unit = runBlocking(Dispatchers.Default) {
    usedCaller
    val result = callSafeDelete(usedTarget) {
      put("symbolName", JsonPrimitive("used"))
      put("force", JsonPrimitive(true))
    }
    assertTrue(result.applied)
    assertFalse("used()" in usedTarget.text(), usedTarget.text())
    assertEquals(usedCallerSource, usedCaller.text())
  }

  @Test
  fun `ambiguous name returns candidates and target index picks one`(): Unit = runBlocking(Dispatchers.Default) {
    val ambiguous = callSafeDelete(twinHost) { put("symbolName", JsonPrimitive("twin")) }
    assertEquals("ambiguous_symbol", ambiguous.errorKind)
    assertEquals(listOf(1, 2), ambiguous.candidateIndices)
    assertEquals(twinHostSource, twinHost.text())

    val picked = callSafeDelete(twinHost) {
      put("symbolName", JsonPrimitive("twin"))
      put("targetIndex", JsonPrimitive(2))
    }
    assertTrue(picked.applied)
    val text = twinHost.text()
    assertTrue("void twin()" in text && "int count" !in text, text)
  }

  @Test
  fun `class alone in its file deletes the file`(): Unit = runBlocking(Dispatchers.Default) {
    val file = loneClass
    val result = callSafeDelete(file) { put("symbolName", JsonPrimitive("LoneClass")) }
    assertTrue(result.applied)
    assertEquals(listOf("src/LoneClass.java=delete"), result.files)
    assertFalse(file.isValid)
  }

  private suspend fun callSafeDelete(file: VirtualFile, arguments: JsonObjectBuilder.() -> Unit): SafeDeleteAnswer {
    var answer: SafeDeleteAnswer? = null
    testMcpTool(
      JVMRefactoringToolSet::safe_delete.name,
      buildJsonObject {
        put("pathInProject", JsonPrimitive("src/${file.name}"))
        arguments()
      },
    ) { result ->
      assertNotEquals(true, result.isError, "Unexpected MCP error: ${result.textContent.text}")
      answer = SafeDeleteAnswer(Json.parseToJsonElement(result.textContent.text).jsonObject)
    }
    return answer ?: error("The tool returned no result")
  }

  private fun VirtualFile.text(): String = String(contentsToByteArray(), Charsets.UTF_8)

  /** The fields of the answer that the tests read; the tool reports paths with the separator of the OS. */
  private class SafeDeleteAnswer(json: JsonObject) {
    val ok: Boolean = json.getValue("ok").jsonPrimitive.boolean
    val applied: Boolean = json.getValue("applied").jsonPrimitive.boolean
    val errorKind: String? = json["error"]?.jsonObject?.get("kind")?.jsonPrimitive?.content
    val files: List<String> = json["files"]?.jsonArray.orEmpty().map {
      FileUtil.toSystemIndependentName(it.jsonObject.getValue("path").jsonPrimitive.content) + "=" +
      it.jsonObject.getValue("change").jsonPrimitive.content
    }
    val conflictFiles: List<String> = json["conflicts"]?.jsonArray.orEmpty().mapNotNull {
      it.jsonObject["filePath"]?.jsonPrimitive?.content?.let(FileUtil::toSystemIndependentName)
    }
    val candidateIndices: List<Int> = json["candidates"]?.jsonArray.orEmpty().map {
      it.jsonObject.getValue("targetIndex").jsonPrimitive.int
    }
  }
}
