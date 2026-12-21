// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.jetbrains.intellij.build.NativeBinaryDownloader
import java.nio.file.Files
import java.nio.file.Path

fun tar(
  archive: Path,
  rootDir: String,
  directories: List<Path>,
  executableFilePatterns: Collection<String>,
  buildDateInSeconds: Long,
) {
  for (dir in directories) {
    require(Files.isDirectory(dir)) { "$dir is not a directory" }
  }
  tarGzWithDistInstaller(
    tool = NativeBinaryDownloader.getDistTool("dist-installer"),
    archive = archive,
    rootDir = rootDir,
    directories = directories,
    executableGlobs = executableFilePatterns,
    buildDateInSeconds = buildDateInSeconds,
  )
}

fun unTar(archive: Path, destination: Path, rootDirToBeStripped: String? = null) {
  untarWithDistInstaller(
    tool = NativeBinaryDownloader.getDistTool("dist-installer"),
    archive = archive,
    out = destination,
    stripPrefix = rootDirToBeStripped,
  )
}
