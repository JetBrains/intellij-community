// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.integrationTests.util

import com.intellij.ide.starter.ide.IDETestContext
import com.intellij.ide.starter.models.IdeInfo
import com.intellij.tools.ide.starter.product.idea.community.IdeaCommunity
import java.util.ServiceLoader

/**
 * The product that the tests of this module start.
 *
 * Without an implementation on the classpath the tests start IDEA Community.
 * A module that runs the same tests in another product depends on this module and registers
 * its implementation in `META-INF/services`. At most one implementation can be on the classpath.
 */
interface LspIntegrationTestEnvironment {
  /** The product that the tests start. The tests add their test-only plugin to it. */
  val ide: IdeInfo

  /** Settings of the IDE that the product needs. Runs once, when the test context is prepared. */
  fun configureIde(context: IDETestContext) {}

  companion object {
    val current: LspIntegrationTestEnvironment by lazy {
      val implementations = ServiceLoader.load(LspIntegrationTestEnvironment::class.java).toList()
      check(implementations.size <= 1) { "More than one LspIntegrationTestEnvironment is on the classpath: $implementations" }
      implementations.firstOrNull() ?: IdeaCommunityEnvironment
    }
  }
}

private object IdeaCommunityEnvironment : LspIntegrationTestEnvironment {
  override val ide: IdeInfo get() = IdeInfo.IdeaCommunity
}
