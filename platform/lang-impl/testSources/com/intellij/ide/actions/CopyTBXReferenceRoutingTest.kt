// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions

import com.intellij.openapi.application.JBProtocolCommand
import com.intellij.testFramework.junit5.SystemProperty
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.PlatformUtils
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
internal class CopyTBXReferenceRoutingTest {
  @Test
  @SystemProperty(propertyKey = PlatformUtils.PLATFORM_PREFIX_KEY, propertyValue = PlatformUtils.IDEA_CE_PREFIX)
  fun `IDEA uses its Toolbox name even without a command handler`() {
    assertToolRouting("idea", "pycharm")
  }

  @Test
  @SystemProperty(propertyKey = PlatformUtils.PLATFORM_PREFIX_KEY, propertyValue = PlatformUtils.PYCHARM_PREFIX)
  fun `PyCharm uses its existing Toolbox name without an alias`() {
    assertToolRouting("pycharm", "Python", "idea")
  }

  @Test
  @SystemProperty(propertyKey = PlatformUtils.PLATFORM_PREFIX_KEY, propertyValue = PlatformUtils.WEB_PREFIX)
  fun `WebStorm uses the name from the reference map`() {
    assertToolRouting("web-storm", "webstorm")
  }

  @Test
  @SystemProperty(propertyKey = PlatformUtils.PLATFORM_PREFIX_KEY, propertyValue = "UnknownProduct")
  fun `an unmapped product accepts only generic links with a handler`() {
    assertFalse(JBProtocolCommand.runsInThisIde("UnknownProduct/navigate/reference"))
    assertFalse(JBProtocolCommand.runsInThisIde("idea/navigate/reference"))
    assertTrue(JBProtocolCommand.runsInThisIde("open/navigate/reference"))
  }

  private fun assertToolRouting(localTool: String, vararg externalTools: String) {
    assertTrue(JBProtocolCommand.runsInThisIde("$localTool/missing_command"))
    assertFalse(JBProtocolCommand.runsInThisIde("$localTool/download?url=https://matterhorn.labs.jb.gg/project.zip"))
    for (tool in externalTools) {
      assertFalse(JBProtocolCommand.runsInThisIde("$tool/navigate/reference"))
    }
  }
}
