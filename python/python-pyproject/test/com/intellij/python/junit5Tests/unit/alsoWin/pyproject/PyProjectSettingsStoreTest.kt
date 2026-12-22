// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.alsoWin.pyproject

import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.project.PyProjectSettingsKey
import com.jetbrains.python.project.asPyProjectCandidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Tests the store that a [PyProjectSettingsKey] gives for a module, with the host that keeps the projects in modules. */
@TestApplication
@Subsystems.IDE
@Layers.Functional
internal class PyProjectSettingsStoreTest {
  private val pathFixture = tempPathFixture()

  private val projectFixture = projectFixture(pathFixture)

  private val moduleFixture = projectFixture.moduleFixture(pathFixture, addPathToSourceRoot = true)

  /** A module that the project saves, without a content root. */
  private val rootlessModuleFixture = projectFixture.moduleFixture(tempPathFixture())

  /** A module that the project does not save, so it cannot store settings. */
  private val unsavedModuleFixture = projectFixture.moduleFixture("unsaved")

  /** The settings for new projects. The application keeps such a state in production. */
  private val template = StoreTestSettings().apply { value = "template" }

  private val key = PyProjectSettingsKey("PyProjectSettingsStoreTest", StoreTestSettings::class.java, ::StoreTestSettings) { template }

  @Test
  fun `a missing module gives the settings for new projects, and a change of them stays`() {
    key.storeOf(null).update { it.value = "changed" }

    assertThat(key.storeOf(null).read()).isSameAs(template)
    assertThat(template.value).isEqualTo("changed")
  }

  @Test
  fun `a module that cannot store settings gives the settings for new projects`() {
    assertThat(key.storeOf(unsavedModuleFixture.get()).read()).isSameAs(template)
  }

  @Test
  fun `a module without a content root reads the default state and keeps no write`() {
    val store = key.storeOf(rootlessModuleFixture.get())

    store.update { it.value = "written" }

    assertThat(store.read().value).isEqualTo("default")
    assertThat(template.value).describedAs("the write does not go to the settings for new projects").isEqualTo("template")
  }

  @Test
  fun `a module with a content root stores its state, and the settings for new projects do not replace it`(): Unit = timeoutRunBlocking {
    val module = moduleFixture.get()
    val pyProject = checkNotNull(module.asPyProjectCandidate())
    assertThat(key.hasStoredState(pyProject)).isFalse()
    assertThat(key.storeOf(module).read().value).describedAs("a module with no stored state reads the default state").isEqualTo("default")

    // The module keeps the state in its component, and that write takes a write action.
    withContext(Dispatchers.EDT) {
      key.applyTemplate(pyProject)
      assertThat(key.storeOf(pyProject).read().value).describedAs("a module without a state gets the template").isEqualTo("template")
      key.storeOf(module).update { it.value = "written" }
      key.applyTemplate(pyProject)
    }

    assertThat(key.hasStoredState(pyProject)).isTrue()
    assertThat(key.storeOf(pyProject).read().value).describedAs("a module that stores a state keeps it").isEqualTo("written")
    assertThat(template.value).isEqualTo("template")
  }
}

/** The state of the key of [PyProjectSettingsStoreTest]. */
internal class StoreTestSettings {
  var value: String = "default"
}
