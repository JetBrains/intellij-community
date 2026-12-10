// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.copyright

import com.intellij.ide.actionsOnSave.ActionsOnSaveConfigurable
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * The 'Actions on Save' page reads [CopyrightManager] on the EDT.
 * So the page must create it in [ActionsOnSaveConfigurable.prepareInBackground] (WEB-78877).
 */
@TestApplication
internal class CopyrightActionsOnSavePageTest {
  private companion object {
    val projectFixture = projectFixture()
  }

  private val project get() = projectFixture.get()

  @Test
  fun `prepareInBackground creates the copyright manager`() {
    assertNull(project.getServiceIfCreated(CopyrightManager::class.java),
               "precondition: the copyright manager was already created during test setup")

    ActionsOnSaveConfigurable(project).prepareInBackground()

    assertNotNull(project.getServiceIfCreated(CopyrightManager::class.java),
                  "the page must create the copyright manager on a background thread (WEB-78877)")
  }
}
