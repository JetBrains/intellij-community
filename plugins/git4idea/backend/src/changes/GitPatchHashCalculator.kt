// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.changes

import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.changes.patch.BlobIndexUtil
import com.intellij.openapi.vcs.changes.patch.PatchHashCalculator
import com.intellij.util.io.DigestUtil
import git4idea.repo.GitObjectFormat
import git4idea.repo.GitRepositoryManager

internal class GitPatchHashCalculator : PatchHashCalculator {
  override fun calculateHash(project: Project, file: FilePath, content: ByteArray?): String? {
    val repository = GitRepositoryManager.getInstance(project).getRepositoryForFileQuick(file) ?: return null
    val objectFormat = repository.objectFormat
    if (content == null) return "0".repeat(objectFormat.hexSize)

    val digest = when (objectFormat) {
      GitObjectFormat.SHA1 -> DigestUtil.sha1()
      GitObjectFormat.SHA256 -> DigestUtil.sha256()
    }
    return BlobIndexUtil.getBlobHash(content, digest)
  }
}