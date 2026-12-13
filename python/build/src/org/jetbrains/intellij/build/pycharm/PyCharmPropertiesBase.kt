// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.pycharm

import kotlinx.collections.immutable.plus
import org.jetbrains.intellij.build.JavaPluginLayout
import org.jetbrains.intellij.build.JetBrainsProductProperties

const val PYDEVD_PACKAGE: String = "pydevd_package"

abstract class PyCharmPropertiesBase(enlargeWelcomeScreen: Boolean) : JetBrainsProductProperties() {
  override val baseFileName: String
    get() = "pycharm"

  init {
    if (enlargeWelcomeScreen) {
      additionalVmOptions += "-Dwelcome.screen.defaultWidth=1000"
      additionalVmOptions += "-Dwelcome.screen.defaultHeight=720"
    }
    useSplash = true
    buildCrossPlatformDistribution = true
    mavenArtifacts.additionalModules = mavenArtifacts.additionalModules.addingAll(listOf(
      "intellij.java.compiler.antTasks",
      "intellij.platform.testFramework.common",
      "intellij.platform.testFramework.junit5",
      "intellij.platform.testFramework.teamCity",
      "intellij.platform.testFramework",
      "intellij.platform.testFramework.structureView",
      "intellij.platform.testFramework.buildView",
    ))

    productLayout.compatiblePluginsToIgnore = productLayout.compatiblePluginsToIgnore.addingAll(
      //workaround (IJPL-209175) for IDEA-366600
      JavaPluginLayout.ALL_MAIN_MODULE_NAMES)
  }

  companion object {
    val SUPPORTED_FILE_EXTENSIONS: List<String> = listOf(
      "py", "ipynb", "yaml", "yml", "md", "txt", "json", "html", "sql", "env",
      "csv", "tsv", "xml", "toml", "sh", "dockerfile",
    )
  }
}
