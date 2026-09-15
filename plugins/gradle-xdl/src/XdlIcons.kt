// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl

import com.intellij.icons.AllIcons
import icons.GradleIcons
import javax.swing.Icon

/**
 * Reuses platform and Gradle icons so the plugin needs no generated `Icons` class or `icon-robots` rules.
 * Replace with dedicated XDL artwork once the language ships officially.
 */
object XdlIcons {
  /** XDL is a Gradle language, so its files get the icon every other Gradle script has. */
  val FileType: Icon = GradleIcons.GradleFile

  /** The widget shows the language server, not a file. */
  val Widget: Icon = AllIcons.FileTypes.Config
}
