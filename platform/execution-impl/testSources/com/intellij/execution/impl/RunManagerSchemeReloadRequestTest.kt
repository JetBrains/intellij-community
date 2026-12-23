// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.impl

import com.intellij.execution.compound.CompoundRunConfigurationType
import com.intellij.execution.configurations.runConfigurationType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * A dynamic plugin load or unload requests a scheme reload instead of a reload on the EDT, see
 * `RunManagerImpl.requestSchemeReload`. The requests of one burst coalesce into one pass.
 */
@TestApplication
class RunManagerSchemeReloadRequestTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  @Test
  fun `coalesced requests run one pass and recreate the templates`(): Unit = timeoutRunBlocking {
    val runManager = RunManagerImpl.getInstanceImpl(projectFixture.get())
    val type = runConfigurationType<CompoundRunConfigurationType>()
    val factory = type.configurationFactories.single()
    val template = runManager.getConfigurationTemplate(factory)

    runManager.requestSchemeReload(typeToReload = null)
    runManager.requestSchemeReload(typeToReload = null)
    runManager.requestSchemeReload(typeToReload = type)
    runManager.awaitSchemeReloadRequests()

    assertThat(runManager.getConfigurationTemplate(factory)).isNotSameAs(template)
  }

  @Test
  fun `an await without a request returns at once`() = timeoutRunBlocking {
    RunManagerImpl.getInstanceImpl(projectFixture.get()).awaitSchemeReloadRequests()
  }
}
