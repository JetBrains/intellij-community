// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.roots

import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.VcsMappingListener

/**
 * Makes the detected roots of [VcsRootDetectorImpl] stale when the mapped roots change.
 * A content root can move to another repository with no VCS directory change, and then [VcsRootScanner] does not scan again.
 */
internal class VcsRootDetectorMappingListener(private val project: Project) : VcsMappingListener {
  override fun directoryMappingChanged() {
    (project.serviceIfCreated<VcsRootDetector>() as? VcsRootDetectorImpl)?.markDetectedRootsStale()
  }
}
