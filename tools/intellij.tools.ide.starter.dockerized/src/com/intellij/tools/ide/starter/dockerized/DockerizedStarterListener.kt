// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.ide.starter.dockerized

import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.config.useDockerContainer
import com.intellij.ide.starter.di.DISnapshot
import com.intellij.ide.starter.di.di
import com.intellij.ide.starter.ide.IdeDistributionFactory
import com.intellij.ide.starter.runner.IDEProcess
import com.intellij.ide.starter.runner.LocalIDEProcess
import org.junit.platform.launcher.TestExecutionListener
import org.kodein.di.DI
import org.kodein.di.bindProvider
import org.kodein.di.bindSingleton

/**
 * Makes Starter run the IDE in a Docker container when `USE_DOCKER_CONTAINER=true` is set, and on the test machine otherwise.
 *
 * [DockerizedStarterListener] calls this for every test run that has this module on the classpath.
 * Code that builds its own DI on top calls it too, so the result doesn't depend on the order of the listeners.
 *
 * It overrides the bindings of [IdeDistributionFactory] and [IDEProcess], and it replaces the DI snapshot.
 * So code that binds its own [IDEProcess] or [IdeDistributionFactory] binds it after this call, with `overrides = true`.
 */
fun initStarterDockerizedDI() {
  di = DI {
    extend(di)
    bindSingleton<IdeDistributionFactory>(overrides = true) { ExtendedIdeDistributionFactory }
    bindProvider<IDEProcess>(overrides = true) {
      if (ConfigurationStorage.useDockerContainer()) DockerIDEProcess() else LocalIDEProcess()
    }
  }
  DISnapshot.initSnapshot(di, overwrite = true)
}

class DockerizedStarterListener : TestExecutionListener {
  companion object {
    init {
      initStarterDockerizedDI()
    }
  }
}
