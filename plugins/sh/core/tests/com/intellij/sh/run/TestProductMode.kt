// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.productMode.ProductMode
import com.intellij.testFramework.replaceService

/**
 * Makes [IdeProductMode] give [mode] until the dispose of [disposable]. The mode of the test application depends on the runner.
 * A change of [TestProductMode.currentMode] in the returned service changes the mode.
 */
internal fun setProductMode(mode: ProductMode, disposable: Disposable): TestProductMode {
  val service = TestProductMode(mode)
  ApplicationManager.getApplication().replaceService(IdeProductMode::class.java, service, disposable)
  return service
}

internal class TestProductMode(override var currentMode: ProductMode) : IdeProductMode
