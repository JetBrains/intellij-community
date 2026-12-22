// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.python.pyproject.model.evolution.findEvoPyProjectIfReady
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.util.ThreeState
import com.jetbrains.python.testing.autoDetectTests.PyAutoDetectionConfigurationFactory

internal class PyModuleTestRunnerQueryImpl : PyModuleTestRunnerQuery {
  override fun isPyTestEnabled(module: Module): Boolean =
    isPyTestEnabled(TestRunnerService.getInstance(module), module.project) { module.findEvoPyProjectIfReady()?.interpreter }

  override fun isPyTestEnabled(anchor: PsiElement): Boolean {
    val evoPyProject = anchor.findEvoPyProjectIfReady(mainForOrphans = false) ?: return false
    // The test runner is a setting of the Python project.
    val service = TestRunnerService.getInstance(evoPyProject.pyProject)
    return isPyTestEnabled(service, anchor.project) { evoPyProject.interpreter }
  }

  private fun isPyTestEnabled(service: TestRunnerService, project: Project, interpreter: () -> PythonInterpreter?): Boolean {
    val factory = service.selectedFactory
    // Must be true even if SDK is not set
    if (factory.id == PyTestFactory.id) return true

    // Called from code insight, which cannot suspend, so it peeks at the snapshot.
    val detectedInterpreter = interpreter() ?: return false
    val factoryId = (if (factory is PyAutoDetectionConfigurationFactory) factory.getFactory(detectedInterpreter, project) else factory).id
    return factoryId == PyTestFactory.id
  }

  override fun isTestCaseClassRequired(anchor: PsiElement, explicit: ThreeState): Boolean {
    if (explicit != ThreeState.UNSURE) {
      return explicit.toBoolean()
    }
    // Called from code insight, which cannot suspend, so it peeks at the snapshot.
    val evoPyProject = anchor.findEvoPyProjectIfReady(mainForOrphans = false) ?: return true
    val interpreter = evoPyProject.interpreter ?: return true
    // The test runner is a setting of the Python project.
    val service = TestRunnerService.getInstance(evoPyProject.pyProject)
    return service.selectedFactory.onlyClassesAreSupported(anchor.project, interpreter)
  }
}
