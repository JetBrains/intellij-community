// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.discovery

import com.jetbrains.python.venvReader.Directory
import java.nio.file.Path

/**
 * What [PyProjectDiscovery] reads from the host before it searches.
 *
 * [roots] are the directories to search. No root is a descendant of another root.
 * The search skips each directory in [excludedPaths].
 * It also skips a nested directory in [sourceRootPaths], such as the test data of a project.
 */
internal data class HostInput(
  val roots: Set<Directory>,
  val excludedPaths: Set<Path>,
  val sourceRootPaths: Set<Path>,
)

/** Reads the [HostInput]. Each mode has its own implementation, because each mode stores the project roots differently. */
internal interface HostInputReader {
  /** Reads all parts of the [HostInput] from one state of the host. */
  suspend fun read(): HostInput
}
