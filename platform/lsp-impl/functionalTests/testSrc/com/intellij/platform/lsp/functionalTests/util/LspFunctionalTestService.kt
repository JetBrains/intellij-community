// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.functionalTests.util

import com.intellij.driver.client.Remote

/**
 * The application service of the test-only plugin in the IDE under test, see `LspFunctionalTestService` in
 * `community/platform/lsp-impl/functionalTests/idePlugin` for what each function does.
 */
@Remote("com.intellij.platform.lsp.functionalTests.idePlugin.LspFunctionalTestService",
        plugin = "com.intellij.platform.lsp.functionalTests")
internal interface LspFunctionalTestService {
  fun configureServer(commandLine: String, extensions: String)
  fun setClientCustomization(name: String)
  fun stopServers()
  fun isProblemFile(path: String): Boolean
}

/** The names of `FakeLspClientCustomization` in the plugin. */
internal object ClientCustomization {
  const val DEFAULT: String = "DEFAULT"
  const val SEMANTIC_TOKENS_DISABLED: String = "SEMANTIC_TOKENS_DISABLED"
}
