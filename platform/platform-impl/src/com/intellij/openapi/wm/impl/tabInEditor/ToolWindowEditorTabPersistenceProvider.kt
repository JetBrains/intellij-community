// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.tabInEditor

import com.intellij.openapi.project.Project
import com.intellij.ui.content.Content
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jdom.Element
import org.jetbrains.annotations.ApiStatus

/**
 * Converts the [Content] of a tool window tab hosted in an editor tab to and from XML, so that the platform can carry
 * it in the editor state of the tab and restore the tab after a restart.
 *
 * Register an implementation using the `com.intellij.toolWindowEditorTabPersistenceProvider`
 * extension point. The extension is keyed by tool window ID: the extension `key`
 * must match the ID of the tool window.
 * A tool window without a [ToolWindowEditorTabPersistenceProvider] can still move its tabs
 * into the editor. Those tabs are not restored.
 */
@ApiStatus.Experimental
@ApiStatus.Internal
interface ToolWindowEditorTabPersistenceProvider {

  /**
   * Whether [serialize] can produce state this provider is able to restore [content] from.
   */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun canSerialize(content: Content): Boolean

  /**
   * Serializes [content] into an [Element].
   *
   * Contract: Only called for a [content] that [canSerialize] accepted.
   */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun serialize(content: Content): Element

  /**
   * Recreates the content described by [element], or returns `null` when it cannot be restored.
   */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun deserialize(project: Project, element: Element): Content?

  /**
   * Filters the [states] of editor tabs that close before [deserialize] restores their content, and returns the states whose tabs
   * are allowed to close. It can ask the user. Then the platform calls [releasePendingState] for each state of a closed tab.
   *
   * **Contract:** all [states] belong to [project] and to the tool window of this provider.
   */
  @RequiresEdt
  fun filterPendingStatesToClose(project: Project, states: List<Element>): List<Element> = states

  /**
   * Releases what [element] refers to, when its editor tab closes before [deserialize] restores the content.
   * The platform calls it where it releases the content of a restored tab, also at the project close.
   */
  @RequiresEdt
  fun releasePendingState(project: Project, element: Element) {}
}
