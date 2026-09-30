// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.jetbrains.intellij.build.CompilationContext
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.LibcImpl
import org.jetbrains.intellij.build.LinuxLibcImpl
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.dependencies.BuildDependenciesExtractOptions
import org.jetbrains.intellij.build.resolveAndExtractToCacheLocation
import java.nio.file.Files
import java.nio.file.Path

/**
 * The standalone JCEF archive that the JCEF plugin layout and the JCEF tests share.
 * The version comes from `jcefBuild` in `community/build/dependencies/dependencies.properties`.
 */
internal object JcefNativeBundle {
  /** The system property that `JBCefDefaultNativeBundleProvider` reads to find the JCEF natives. */
  const val PATH_PROPERTY: String = "jcef.native.bundle.path"

  /**
   * Returns the archive URL for [os] and [arch].
   * `jcef_url` in `community/build/dev_launch_dependencies.bzl` mirrors this shape.
   */
  fun downloadUrl(os: OsFamily, arch: JvmArchitecture, build: String): String {
    val archSuffix = when (arch) {
      JvmArchitecture.x64 -> "x64"
      JvmArchitecture.aarch64 -> "aarch64"
    }
    return "https://cache-redirector.jetbrains.com/intellij-jbr/jcef-${os.jbrArchiveSuffix}-${archSuffix}-${build}.tar.gz"
  }

  /**
   * Extracts the archive into the build-dependencies cache.
   * Returns the directory that holds the JCEF natives, usable as [PATH_PROPERTY].
   */
  fun extract(os: OsFamily, arch: JvmArchitecture, libc: LibcImpl, context: CompilationContext): Path {
    // no JCEF distribution for musl, see https://github.com/JetBrains/JetBrainsRuntime/releases
    check(libc != LinuxLibcImpl.MUSL) { "No JCEF bundle exists for musl" }
    val build = context.dependenciesProperties.property("jcefBuild")

    // extracted into the content-keyed cache rather than straight into the layout: a dev run directory is wiped
    // on every launch (`IdeBuilder`), so an extraction that lands in it is an extraction repeated every launch
    val extracted = resolveAndExtractToCacheLocation(
      url = downloadUrl(os, arch, build),
      communityRoot = context.paths.communityHomeDirRoot,
      session = context.httpSession,
      BuildDependenciesExtractOptions.STRIP_ROOT,
    )

    // Unix ZIP does not have root `jcef` directory
    return extracted.resolve("jcef").takeIf { Files.exists(it) } ?: extracted
  }
}
