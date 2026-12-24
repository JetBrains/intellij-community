// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk

import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.util.messages.Topic
import com.jetbrains.python.project.PyProject
import org.jetbrains.annotations.ApiStatus

/**
 * Hears that a Python project got another interpreter. The project can have no module of the platform, see
 * [PyProject.platformModule]. The event fires on the application bus, so a listener gets the projects of each open IDE project.
 *
 * The model of the Python projects publishes it for each change, also for an edit of the stored settings. The model holds
 * the new interpreter before the event. The event comes on a background thread, without a read lock.
 */
@ApiStatus.Internal
interface PythonInterpreterListener {
  /**
   * [pyProject] had [previous] and has [current] now. Either is `null` when the project had or has no interpreter.
   * [previous] is also `null` when the model first learns the interpreter, such as while the IDE project opens.
   */
  fun interpreterChanged(pyProject: PyProject, previous: PythonInterpreter?, current: PythonInterpreter?)

  companion object {
    val TOPIC: Topic<PythonInterpreterListener> = Topic.create("Python interpreter listener", PythonInterpreterListener::class.java)
  }
}
