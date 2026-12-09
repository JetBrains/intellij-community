// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.updateSettings.impl.productMigration.distributionXml
import com.intellij.openapi.util.JDOMUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class IdeUpdatePopupActionsTest {
  @Test
  fun `download of a migration build without a download button is enabled`() {
    val presentation = updateDownload("""<build number="271.1234" version="2027.1">${distributionXml()}</build>""")
    assertTrue(presentation.isEnabledAndVisible)
  }

  @Test
  fun `download of a usual build without a download button is disabled`() {
    val presentation = updateDownload("""<build number="263.200" version="2026.3.1"/>""")
    assertTrue(presentation.isVisible)
    assertFalse(presentation.isEnabled)
  }

  private fun updateDownload(buildXml: String): Presentation {
    // only some systems read the <distribution> element, so the test gives the OS
    val channel = parseUpdateData(JDOMUtil.load("""
      <products>
        <product name="GoLand">
          <code>GO</code>
          <channel id="GO_Release" status="release" licensing="release">${buildXml}</channel>
        </product>
      </products>"""), "GO", distributionOs = "mac")!!.channels.single()
    val action = ActionManager.getInstance().getAction("IdeUpdateToolbarWidget.DownloadUpdate")
    // the same name as the private key of the widget, so DataKey.create gives that key
    val key = DataKey.create<PlatformUpdates.Loaded>("IdeUpdateToolbarWidget.update")
    val context = SimpleDataContext.getSimpleContext(key, PlatformUpdates.Loaded(channel.builds.single(), channel))
    val event = TestActionEvent.createTestEvent(action, context)
    action.update(event)
    return event.presentation
  }
}
