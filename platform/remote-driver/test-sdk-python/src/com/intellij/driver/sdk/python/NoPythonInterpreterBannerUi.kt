package com.intellij.driver.sdk.python

import com.intellij.driver.sdk.ui.components.ComponentData
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.common.IdeaFrameUI
import com.intellij.driver.sdk.ui.components.common.editorTabs

/**
 * The editor banner of a file in the module [moduleName] that has no Python interpreter.
 *
 * `PyInterpreterNotificationProvider` shows the banner with one link for each interpreter fix.
 */
fun IdeaFrameUI.noPythonInterpreterBanner(moduleName: String): NoPythonInterpreterBannerUi =
  editorTabs().x(NoPythonInterpreterBannerUi::class.java) {
    componentWithChild(byType("com.intellij.ui.EditorNotificationPanel"),
                       contains(byVisibleText("No Python interpreter configured for $moduleName")))
  }

class NoPythonInterpreterBannerUi(data: ComponentData) : UiComponent(data) {
  /** The link of the interpreter fix with the name [fixName]. */
  fun fixLink(fixName: String): UiComponent =
    x { and(byType("com.intellij.ui.components.ActionLink"), byAccessibleName(fixName)) }
}
