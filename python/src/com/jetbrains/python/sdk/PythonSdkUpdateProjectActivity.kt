// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.registry.Registry
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.sdk.backend.key
import com.intellij.python.sdk.backend.PythonInterpreterUpdateRequest
import com.intellij.python.sdk.backend.PythonInterpreterUpdater
import com.jetbrains.python.packaging.common.PythonPackageManagementListener
import com.jetbrains.python.packaging.management.PythonPackageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

internal class PythonSdkUpdateProjectActivity : ProjectActivity, DumbAware {
  override suspend fun execute(project: Project) {
    val application = ApplicationManager.getApplication()

    val messageBusConnection = project.messageBus.connect()
    messageBusConnection.subscribe(PythonPackageManager.PACKAGE_MANAGEMENT_TOPIC, object : PythonPackageManagementListener {
      override fun packagesChanged(interpreter: PythonInterpreter) {
        // Restarts the daemon when the installed-packages snapshot is (re)populated. Without
        // this, inspections that consult `listInstalledPackagesSnapshot()` (notably
        // [com.jetbrains.python.requirements.inspections.tools.RequirementInspection])
        // can run on file open before the package manager has finished its first load,
        // capture an empty snapshot, and report every declared dependency as
        // "not installed". The previously-existing `outdatedPackagesChanged` hook only
        // fires when the outdated map actually changes — for a freshly opened project with
        // zero outdated packages the map stays empty, no event fires, and the stale
        // inspection results persist until the next file edit.
        DaemonCodeAnalyzer.getInstance(project).restart("PythonSdkUpdateProjectActivity.packagesChanged")
      }

      override fun outdatedPackagesChanged(interpreter: PythonInterpreter) {
        DaemonCodeAnalyzer.getInstance(project).restart("PythonSdkUpdateProjectActivity.outdatedPackagesChanged")
      }

      override fun declaredPackagesChanged(interpreter: PythonInterpreter) {
        // The dependency inspections read the declared packages, which load after the start of the manager.
        DaemonCodeAnalyzer.getInstance(project).restart("PythonSdkUpdateProjectActivity.declaredPackagesChanged")
      }
    })


    if (application.isUnitTestMode) return
    if (dropUpdaterInHeadless()) return  // see PythonHeadlessSdkUpdater
    if (project.isDisposed) return

    PythonInterpreterSessionUpdates.getInstance(project).start()
  }
}

/**
 * Updates each interpreter of the project once in a session, when a snapshot first names it. The first snapshot does not
 * wait for the JPS model, so a later snapshot can bring an interpreter of a module. Its record can hold the facts of
 * another location, such as after a copy of the project, until an update reads them again.
 */
@Service(Service.Level.PROJECT)
internal class PythonInterpreterSessionUpdates(private val project: Project, private val coroutineScope: CoroutineScope) {
  private val started = AtomicBoolean()

  fun start() {
    if (!started.compareAndSet(false, true)) return
    coroutineScope.launch {
      val updated = HashSet<PythonInterpreterKey>()
      EvoPyProjectModel.getInstance(project).snapshotFlow().collect { snapshot ->
        for (interpreter in snapshot.interpreters) {
          if (interpreter.key in updated) continue
          val request = PythonInterpreterUpdateRequest(packages = true, background = false)
          if (PythonInterpreterUpdater.getInstance(project).request(interpreter, request)) updated += interpreter.key
        }
      }
    }
  }

  companion object {
    fun getInstance(project: Project): PythonInterpreterSessionUpdates = project.service()
  }
}

internal fun dropUpdaterInHeadless(): Boolean {
  return ApplicationManager.getApplication().isHeadlessEnvironment && !Registry.`is`("ide.warmup.use.predicates")
}
