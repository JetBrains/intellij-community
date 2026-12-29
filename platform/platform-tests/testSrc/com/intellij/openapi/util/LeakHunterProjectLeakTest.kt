// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.util

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.project.impl.ProjectImpl
import com.intellij.testFramework.LeakHunter
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Field
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Predicate
import kotlin.time.Duration.Companion.minutes

/** The project checks of [LeakHunter] walk the heap only when a project is left after a full garbage collection. */
@TestApplication
class LeakHunterProjectLeakTest {
  private val examinedFields = AtomicInteger()
  private val countFields = Predicate<Field> {
    examinedFields.incrementAndGet()
    true
  }

  @AfterEach
  fun releaseProject() {
    val project = leakedProject as? ProjectImpl
    leakedProject = null
    if (project != null && project.isTemporarilyDisposed) {
      // the first close of a light project only marks it as disposed, and the second one disposes it
      runInEdtAndWait {
        ProjectManagerEx.getInstanceEx().forceCloseProject(project)
      }
    }
  }

  @Test
  fun `a closed project that a static field holds is a leak`(@TempDir directory: Path) {
    leakedProject = openAndCloseProject(directory.resolve("leaked"))

    for (check in listOf<() -> Unit>(
      { LeakHunter.checkProjectLeak() },
      { LeakHunter.checkNonDefaultProjectLeak() },
      { LeakHunter.checkNonDefaultProjectLeakWithIgnoredEntries(emptyList()) },
    )) {
      assertThat(assertThrows<AssertionError> { check() }).hasMessageContaining("Found a leaked instance of")
    }
  }

  @Test
  fun `a collected project needs no heap walk`(@TempDir directory: Path) {
    openAndCloseProject(directory.resolve("collected"))

    LeakHunter.checkProjectLeak(countFields)

    assertThat(examinedFields).hasValue(0)
  }

  @Test
  fun `the default project needs no heap walk`() {
    assertThat(ProjectManagerEx.getInstanceEx().defaultProject.isDefault).isTrue()

    LeakHunter.checkProjectLeak(countFields)

    assertThat(examinedFields).hasValue(0)
  }

  @Test
  fun `a light project is a leak only for the checks that include it`(@TempDir directory: Path) {
    val project = openAndCloseProject(directory.resolve(ProjectImpl.LIGHT_PROJECT_NAME))
    assertThat((project as ProjectImpl).isLight).isTrue()
    leakedProject = project

    LeakHunter.checkProjectLeak(countFields)
    assertThat(examinedFields).hasValue(0)

    assertThrows<AssertionError> { LeakHunter.checkNonDefaultProjectLeak() }
  }

  private fun openAndCloseProject(directory: Path): Project = timeoutRunBlocking(1.minutes) {
    val manager = ProjectManagerEx.getInstanceEx()
    val project = checkNotNull(manager.openProjectAsync(Files.createDirectories(directory), OpenProjectTask { isNewProject = true }))
    manager.forceCloseProjectAsync(project)
    project
  }

  private companion object {
    @JvmStatic
    var leakedProject: Project? = null
  }
}
