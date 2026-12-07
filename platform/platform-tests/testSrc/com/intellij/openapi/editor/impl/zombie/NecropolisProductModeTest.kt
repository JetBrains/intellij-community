// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.zombie

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.productMode.ProductMode
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
internal class NecropolisProductModeTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project: Project get() = projectFixture.get()

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun testLightRemoteModeHasNoNecropolis() {
    setProductMode(ProductMode.LIGHT_REMOTE)
    assertNull(Necropolis.getInstance(project))
  }

  @Test
  fun testLightMonolithModeHasNoNecropolis() {
    setProductMode(ProductMode.LIGHT_MONOLITH)
    assertNull(Necropolis.getInstance(project))
  }

  @Test
  fun testLightModeWithRdConnectionHasNoNecropolis() {
    setProductMode(ProductMode.LIGHT_WITH_RD_CONNECTION)
    assertNull(Necropolis.getInstance(project))
  }

  @Test
  fun testMonolithModeHasNecropolis() {
    setProductMode(ProductMode.MONOLITH)
    assertNotNull(Necropolis.getInstance(project))
  }

  private fun setProductMode(mode: ProductMode) {
    ApplicationManager.getApplication().replaceService(IdeProductMode::class.java, object : IdeProductMode {
      override val currentMode: ProductMode = mode
    }, disposable)
  }
}
