// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.mcp.safeDelete

import com.intellij.java.mcp.safeDelete.JVMRefactoringToolSet
import com.intellij.mcpserver.testFramework.McpToolsetTestBase
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.DumbService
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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Tests `safe_delete` of java-mcp on Kotlin files: the tool takes the Kotlin ModPlan safe delete provider. */
class KotlinJVMRefactoringToolSetTest : McpToolsetTestBase() {
    private val moduleFixture: TestFixture<Module> = projectFixture.moduleFixture("testModule")

    private val sourceRootFixture: TestFixture<PsiDirectory> =
        moduleFixture.sourceRootFixture(pathFixture = projectFixture.pathInProjectFixture(Path.of("src")))

    private val hostSource = """
        |class Host {
        |    fun unused() {}
        |
        |    fun used() {}
        |
        |    fun caller() {
        |        used()
        |    }
        |}
        |""".trimMargin()

    private val host by sourceRootFixture.virtualFileFixture("Host.kt", hostSource)

    @BeforeEach
    fun waitForIndexes() {
        sourceRootFixture.get()
        DumbService.getInstance(project).waitForSmartMode()
    }

    @Test
    fun `unused function is deleted`(): Unit = runBlocking(Dispatchers.Default) {
        val result = callSafeDelete(host, "unused")
        assertTrue(result.getValue("applied").jsonPrimitive.boolean, "$result")
        val text = host.text()
        assertTrue("unused" !in text && "fun used()" in text, text)
    }

    @Test
    fun `used function reports conflicts and changes nothing`(): Unit = runBlocking(Dispatchers.Default) {
        val result = callSafeDelete(host, "used")
        assertFalse(result.getValue("applied").jsonPrimitive.boolean, "$result")
        assertEquals("conflicts_found", result["error"]?.jsonObject?.get("kind")?.jsonPrimitive?.content, "$result")
        assertEquals(hostSource, host.text())
    }

    private suspend fun callSafeDelete(file: VirtualFile, symbolName: String): JsonObject {
        var answer: JsonObject? = null
        testMcpTool(
            JVMRefactoringToolSet::safe_delete.name,
            buildJsonObject {
                put("pathInProject", JsonPrimitive("src/${file.name}"))
                put("symbolName", JsonPrimitive(symbolName))
            },
        ) { result ->
            assertNotEquals(true, result.isError, "Unexpected MCP error: ${result.textContent.text}")
            answer = Json.parseToJsonElement(result.textContent.text).jsonObject
        }
        return answer ?: error("The tool returned no result")
    }

    private fun VirtualFile.text(): String = String(contentsToByteArray(), Charsets.UTF_8)
}
