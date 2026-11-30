// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.workspace

import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic
import org.jetbrains.annotations.ApiStatus
import java.util.EventListener

/**
 * Hears that a project joins or leaves the members of a workspace, see [Workspace.projects].
 * Subscribe on `workspace.messageBus`.
 *
 * The workspace publishes an event after the change, so [Workspace.projects] already gives the new list.
 * The workspace publishes the events in the order of the changes, under its lock. So a listener only queues work.
 * A workspace of one project publishes no event, because its one member never changes.
 * A member that is in [Workspace.projects] before a subscription gives no event to that subscriber.
 */
@ApiStatus.Experimental
interface WorkspaceMembersListener : EventListener {
  /** [project] joined the members. It is open. */
  fun memberAdded(project: Project) {}

  /** [project] left the members. It closes, or it stays open and leaves the workspace. */
  fun memberRemoved(project: Project) {}

  companion object {
    @JvmField
    val TOPIC: Topic<WorkspaceMembersListener> = Topic(WorkspaceMembersListener::class.java, Topic.BroadcastDirection.NONE)
  }
}
