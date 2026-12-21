// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.alsoWin.pyproject

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.service
import com.intellij.python.junit5Tests.framework.PyFakeTechnologyFilter
import com.intellij.python.pyproject.model.PyProjectModelSettings
import com.intellij.python.pyproject.model.api.ModelRebuiltListener
import com.intellij.python.pyproject.model.internal.MODEL_REBUILD
import com.intellij.python.pyproject.model.internal.notifyModelRebuilt
import com.intellij.python.pyproject.model.internal.platformBridge.PyProjectModelSyncService
import com.intellij.python.pyproject.model.internal.startPyProjectModelSyncIfNeeded
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.properties.Delegates

@TestApplication
@TestFor(issues = ["PY-94776"])
internal class PyProjectSyncTechnologyTest {
  private val project by
  projectFixture(openProjectTask = OpenProjectTask().copy(isProjectCreatedWithWizard = true), openAfterCreation = true)

  @TestDisposable
  lateinit var disposable: Disposable

  private var usePyprojectTomlOldValue by Delegates.notNull<Boolean>()

  @BeforeEach
  fun setUp() {
    usePyprojectTomlOldValue = project.service<PyProjectModelSettings>().usePyprojectToml
  }

  @AfterEach
  fun tearDown() {
    project.service<PyProjectModelSettings>().usePyprojectToml = usePyprojectTomlOldValue
  }

  @Test
  @RegistryKey("intellij.python.pyproject.model", "[off|on*|ask]")
  fun `the sync starts only after the Python technology is on and keeps running after a disable`(): Unit = timeoutRunBlocking {
    val filter = PyFakeTechnologyFilter.install(pythonApplies = false, disposable)
    PyFakeTechnologyFilter.publishChange(project)
    project.service<PyProjectModelSettings>().usePyprojectToml = true
    val sut = project.service<PyProjectModelSyncService>()
    sut.stop()

    startPyProjectModelSyncIfNeeded(project, "technology test")
    assertFalse(sut.initialized, "The sync must not start while Python is off")

    filter.pythonApplies = true
    PyFakeTechnologyFilter.publishChange(project)
    waitUntil("The sync did not start after the enable") { sut.initialized }

    filter.pythonApplies = false
    PyFakeTechnologyFilter.publishChange(project)
    assertTrue(sut.initialized, "A disable must keep the running sync")
    sut.stop()
  }

  @Test
  @RegistryKey("intellij.python.pyproject.model", "[off|on*|ask]")
  fun `the user setting starts the sync only after the Python technology is on`(): Unit = timeoutRunBlocking {
    val filter = PyFakeTechnologyFilter.install(pythonApplies = false, disposable)
    PyFakeTechnologyFilter.publishChange(project)
    val settings = project.service<PyProjectModelSettings>()
    settings.usePyprojectToml = false
    val sut = project.service<PyProjectModelSyncService>()

    settings.usePyprojectToml = true

    assertFalse(sut.initialized, "The user setting must not start the sync while Python is off")

    filter.pythonApplies = true
    PyFakeTechnologyFilter.publishChange(project)
    waitUntil("The sync did not start after the enable") { sut.initialized }
    sut.stop()
  }

  @Test
  fun `a model rebuild configures no SDK while the Python technology is off`(): Unit = timeoutRunBlocking {
    val filter = PyFakeTechnologyFilter.install(pythonApplies = false, disposable)
    PyFakeTechnologyFilter.publishChange(project)
    val rebuilds = AtomicInteger()
    project.messageBus.connect(disposable).subscribe(MODEL_REBUILD, ModelRebuiltListener { rebuilds.incrementAndGet() })

    notifyModelRebuilt(project, pyProjectsWithOtherTools = emptySet())
    assertEquals(0, rebuilds.get(), "No listener may configure an SDK while Python is off")

    filter.pythonApplies = true
    PyFakeTechnologyFilter.publishChange(project)
    notifyModelRebuilt(project, pyProjectsWithOtherTools = emptySet())
    waitUntil("The listeners got no notification after the enable") { rebuilds.get() == 2 }
  }

  @Test
  fun `the rebuilds while the Python technology is off configure the SDK after the enable`(): Unit = timeoutRunBlocking {
    val filter = PyFakeTechnologyFilter.install(pythonApplies = false, disposable)
    PyFakeTechnologyFilter.publishChange(project)
    val rebuilds = AtomicInteger()
    project.messageBus.connect(disposable).subscribe(MODEL_REBUILD, ModelRebuiltListener { rebuilds.incrementAndGet() })

    notifyModelRebuilt(project, pyProjectsWithOtherTools = emptySet())
    notifyModelRebuilt(project, pyProjectsWithOtherTools = emptySet())
    assertEquals(0, rebuilds.get(), "No listener may configure an SDK while Python is off")

    filter.pythonApplies = true
    PyFakeTechnologyFilter.publishChange(project)
    waitUntil("The listeners got no notification after the enable") { rebuilds.get() == 1 }
  }
}
