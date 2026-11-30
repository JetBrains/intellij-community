// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.integrationTests.util

import com.intellij.ide.starter.ci.CIServer
import com.intellij.ide.starter.ci.teamcity.TeamCityCIServer
import com.intellij.ide.starter.di.di
import org.junit.platform.launcher.TestExecutionListener
import org.kodein.di.DI
import org.kodein.di.bindSingleton

/**
 * Registers the TeamCity CI server in the DI of Starter. Starter publishes the IDE logs and reports the IDE errors as failed tests
 * through that server. The default server does neither, and the TeamCity one does nothing off TeamCity.
 *
 * The binding is made before the first test class starts. `TestCleanupListener` of Starter restores the DI of the start of a class
 * when the class ends, and the IDE of [SharedLspIde] closes only after the last class.
 */
class TeamCityCIServerListener : TestExecutionListener {
  private companion object {
    init {
      di = DI {
        extend(di)
        bindSingleton<CIServer>(overrides = true) { TeamCityCIServer() }
      }
    }
  }
}
