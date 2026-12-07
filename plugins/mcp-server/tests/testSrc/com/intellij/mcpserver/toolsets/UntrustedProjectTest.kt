@file:Suppress("TestFunctionName")

package com.intellij.mcpserver.toolsets

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.mcpserver.GeneralMcpToolsetTestBase
import com.intellij.mcpserver.toolsets.general.ReadToolset
import com.intellij.testFramework.junit5.SystemProperty
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class UntrustedProjectTest : GeneralMcpToolsetTestBase() {

  @Test
  @SystemProperty(TrustedProjects.TRUST_HEADLESS_DISABLED_PROPERTY, "false")
  fun tool_call_fails_for_untrusted_project() = runBlocking(Dispatchers.Default) {
    TrustedProjects.setProjectTrusted(project, false)
    try {
      testMcpTool(
        ReadToolset::read_file.name,
        buildJsonObject {
          put("file_path", JsonPrimitive("src/Main.java"))
        }
      ) { result ->
        assertThat(result.isError).isTrue()
        assertThat(result.textContent.text).contains("safe mode")
      }
    }
    finally {
      // the explicit trusted state is application-level and would leak to other tests
      TrustedProjects.setProjectTrusted(project, true)
    }
  }

  @Test
  fun tool_call_works_for_trusted_project() = runBlocking(Dispatchers.Default) {
    testMcpTool(
      ReadToolset::read_file.name,
      buildJsonObject {
        put("file_path", JsonPrimitive("src/Main.java"))
      }
    ) { result ->
      assertThat(result.isError).isNotEqualTo(true)
    }
  }
}
