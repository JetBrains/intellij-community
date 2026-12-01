// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.impl

import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic
import org.jetbrains.annotations.ApiStatus

/**
 * Hears a request to open a project that is open already. The platform opens nothing for such a request. It brings the
 * window of the project to the front, and then it tells the listeners.
 *
 * A listener shows the project in a frame that holds more than this project. The call comes on the thread of the request.
 */
@ApiStatus.Internal
fun interface AlreadyOpenProjectListener {
  fun openRequested(project: Project)

  companion object {
    @Topic.AppLevel
    @JvmField
    val TOPIC: Topic<AlreadyOpenProjectListener> = Topic(AlreadyOpenProjectListener::class.java, Topic.BroadcastDirection.NONE)
  }
}
