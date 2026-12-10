package com.intellij.driver.sdk

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.client.service
import com.intellij.driver.model.LockSemantics
import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.model.RdTarget
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.remote.Component
import com.intellij.openapi.diagnostic.fileLogger
import java.awt.event.InputEvent
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@Remote(value = "com.intellij.openapi.actionSystem.ActionManager")
interface ActionManager {
  fun getAction(actionId: String): AnAction?

  fun tryToExecute(
    action: AnAction,
    inputEvent: InputEvent?,
    contextComponent: Component?,
    place: String?,
    now: Boolean,
  ): ActionCallback

  fun getKeyboardShortcut(actionId: String): KeyboardShortcut?
}

@Remote("com.intellij.openapi.actionSystem.ex.ActionUtil")
interface ActionUtils {
  fun getActions(component: Component): List<AnAction>
}

@Remote(value = "com.intellij.openapi.actionSystem.AnAction")
interface AnAction {
  fun getShortcutSet(): ShortcutSet
  fun getTemplateText(): String
}

@Remote("com.intellij.openapi.actionSystem.ShortcutSet")
interface ShortcutSet {
  fun getShortcuts(): Array<Shortcut>
}

@Remote("com.intellij.openapi.actionSystem.Shortcut")
interface Shortcut

@Remote("com.intellij.openapi.actionSystem.KeyboardShortcut")
interface KeyboardShortcut : Shortcut {
  fun getFirstKeyStroke(): KeyStroke
}

@Remote("javax.swing.KeyStroke")
interface KeyStroke {
  fun getKeyCode(): Int
  fun getModifiers(): Int
}

@Remote(value = "com.intellij.openapi.util.ActionCallback")
interface ActionCallback {
  fun isRejected(): Boolean
  fun getError(): String
}

/**
 * The 'currently focused component' is poorly defined on the backend
 * So some fixed component needs to be passed into [ActionManager.tryToExecute]
 */
fun Driver.invokeGlobalBackendAction(actionId: String, project: Project? = null, now: Boolean = true) {
  val contextProject = project
                       ?: singleOpenProjectOrNull(RdTarget.BACKEND)
                       ?: throw IllegalStateException(noSingleProjectMessage(RdTarget.BACKEND))
  val targetComponent = service<WindowManager>(rdTarget = RdTarget.BACKEND).getIdeFrame(contextProject)?.getComponent() // make sure there's an action in the context
  invokeAction(actionId, now, component = targetComponent, rdTarget = RdTarget.BACKEND)
}

fun UiComponent.invokeActionByShortcut(actionId: String) {
  val shortcut = checkNotNull(driver.service<ActionManager>().getKeyboardShortcut(actionId)) { "Action $actionId has no shortcut or not exists" }
  val keyStroke = shortcut.getFirstKeyStroke()
  robot.pressAndReleaseKey(keyStroke.getKeyCode(), keyStroke.getModifiers())
}

fun Driver.invokeAction(actionId: String, now: Boolean = true, component: Component? = null, place: String? = null, rdTarget: RdTarget? = null) {
  val target = rdTarget ?: if (isRemDevMode) RdTarget.FRONTEND else RdTarget.DEFAULT
  val actionManager = service<ActionManager>(target)
  withContext {
    val action = withContext(OnDispatcher.EDT) {
      actionManager.getAction(actionId)
    }
    checkNotNull(action) { "Action $actionId was not found" }
    fileLogger().info("Invoking action $actionId on $target")
    step("Invoke action ${action.getTemplateText()}") {
      // `tryToExecute` requires EDT, but the rejection check must stay off it: the action may have opened a modal
      // dialog, and an EDT dispatched call would then wait in LaterInvocator until the dialog is closed.
      val actionCallback = withContext(OnDispatcher.EDT, semantics = LockSemantics.READ_ACTION) {
        actionManager.tryToExecute(action, null, component, place, now)
      }
      check(!actionCallback.isRejected()) {
        "Action $actionId was rejected with error: ${actionCallback.getError()}"
      }
    }
  }
}

fun Driver.invokeActionWithRetries(
  actionId: String,
  maxAttempts: Int = 10,
  delay: Duration = 500.milliseconds,
) {
  doWithRetries(maxAttempts = maxAttempts, delay = delay) {
    invokeAction(actionId)
  }
}

private fun doWithRetries(
  maxAttempts: Int,
  delay: Duration,
  action: () -> Unit,
) {
  var currentAttempt = 0
  while (true) {
    try {
      action()
      break
    }
    catch (e: RuntimeException) {
      if (currentAttempt++ > maxAttempts) {
        throw e
      }
      Thread.sleep(delay.inWholeMilliseconds)
    }
  }
}
