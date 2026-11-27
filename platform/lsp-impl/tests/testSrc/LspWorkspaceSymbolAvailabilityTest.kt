// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp

import com.intellij.navigation.ChooseByNameContributor
import com.intellij.navigation.ChooseByNameRegistry
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspIntegrationProvider
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The availability of the LSP Go to Class and Go to Symbol contributors before a client starts.
 * No test here opens a file, so no client runs.
 */
@TestApplication
internal class LspWorkspaceSymbolAvailabilityTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)
    private val project by projectFixture
  }

  private fun lspGotoContributors(): List<ChooseByNameContributor> {
    val registry = ChooseByNameRegistry.getInstance()
    return (registry.classModelContributorList + registry.symbolModelContributors)
      .filter { it.javaClass.name.startsWith("com.intellij.platform.lsp.impl.features.workspaceSymbol.") }
  }

  @Test
  fun `the contributors are unavailable without a running client and without an opted-in integration`() {
    val contributors = lspGotoContributors()
    assertEquals(2, contributors.size, "Expected the goto class and the goto symbol contributors: $contributors")
    assertTrue(contributors.none { it.isAvailableNow(project) })
  }

  @Test
  fun `an integration that serves workspace symbols makes the contributors available before a client starts`() {
    val disposable = Disposer.newDisposable()
    try {
      LspIntegrationProvider.EP_NAME.point.registerExtension(object : LspIntegrationProvider {
        override fun fileOpened(project: Project, file: VirtualFile, clientStarter: LspIntegrationProvider.LspClientStarter) = Unit
        override fun isWorkspaceSymbolSearchAvailable(project: Project): Boolean = true
      }, disposable)
      assertTrue(lspGotoContributors().all { it.isAvailableNow(project) })
    }
    finally {
      Disposer.dispose(disposable)
    }
  }
}
