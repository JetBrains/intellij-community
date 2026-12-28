// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.evolution

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.diagnostic.runAndLogException
import com.intellij.python.sdk.backend.PythonInterpreter
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProjectIdentity
import com.jetbrains.python.project.asPyProjectCandidate
import com.jetbrains.python.project.identity
import com.jetbrains.python.sdk.PythonInterpreterListener
import kotlinx.coroutines.flow.Flow

private val logger = fileLogger()

/** A project of a snapshot, what it names as its interpreter, and the [interpreter] behind that [reference]. */
private class Known(val pyProject: PyProject, val reference: StoredInterpreterReference?, val interpreter: PythonInterpreter)

/**
 * The only publisher of [PythonInterpreterListener]. It compares each of [snapshots] with the one before it, so the event
 * does not depend on the host of the projects or on the writer.
 *
 * A project whose environment is gone gets no event. It gets one from `null` when it has an interpreter again.
 *
 * A test can give its own [publish] to get the events of [snapshots] alone.
 */
internal suspend fun publishInterpreterChanges(
  snapshots: Flow<EvoPyProjectModel.Snapshot>,
  publish: (pyProject: PyProject, previous: PythonInterpreter?, current: PythonInterpreter?) -> Unit = ::publishToListeners,
) {
  var known = HashMap<PyProjectIdentity, Known>()
  snapshots.collect { snapshot ->
    val before = known
    val after = HashMap<PyProjectIdentity, Known>()
    known = after
    for (evoPyProject in snapshot.evoPyProjects) {
      val pyProject = evoPyProject.pyProject
      val identity = pyProject.identity
      val previous = before.remove(identity)
      val reference = snapshot.source.nodeOf(pyProject)?.interpreter
      val interpreter = evoPyProject.interpreter
      if (interpreter != null) {
        after[identity] = Known(pyProject, reference, interpreter)
        if (previous?.interpreter != interpreter) publish(pyProject, previous?.interpreter, interpreter)
      }
      else if (reference == null) {
        if (previous != null) publish(pyProject, previous.interpreter, null)
      }
      else if (previous != null && previous.reference != reference) {
        // The registry can still build the new interpreter. The event comes with the snapshot that holds it.
        after[identity] = previous
      }
    }
    // The interpreter can be the only thing that makes a module a Python project, so its removal removes the project too.
    // A project without a module can be back in the next snapshot, after a rebuild of the model.
    // The model loses a removed module before the platform disposes it, so `isDisposed` is no answer here.
    for (previous in before.values) {
      if (previous.pyProject.platformModule?.asPyProjectCandidate() != null) publish(previous.pyProject, previous.interpreter, null)
    }
  }
}

private fun publishToListeners(pyProject: PyProject, previous: PythonInterpreter?, current: PythonInterpreter?) {
  logger.runAndLogException {
    ApplicationManager.getApplication().messageBus.syncPublisher(PythonInterpreterListener.TOPIC).interpreterChanged(pyProject, previous, current)
  }
}
