// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.wsl

import com.intellij.platform.ide.impl.wsl.ProductionWslIjentManager
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly

/**
 * Provides access to the installed and active [distributions][WSLDistribution].
 * Skips the test if none are available, unless [assume] is `false`.
 *
 * This is the JUnit 6 form of [WslRule]. The fixture is slow to initialize, so keep it in a static field (a companion in Kotlin).
 * The test class needs the application, for example `@TestApplication`.
 */
@TestOnly
@JvmOverloads
fun wslFixture(assume: Boolean = true): TestFixture<WslFixture> = testFixture {
  val fixture = WslFixture.create(assume)
  initialized(fixture) {
    val service = WslIjentManager.getInstance()
    if (service is ProductionWslIjentManager) {
      service.dropCache()
    }
  }
}
