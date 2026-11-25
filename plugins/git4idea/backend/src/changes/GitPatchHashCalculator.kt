// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.changes

import com.google.common.hash.Hashing
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.changes.patch.PatchHashCalculator
import git4idea.repo.GitObjectFormat
import git4idea.repo.GitRepositoryManager

internal class GitPatchHashCalculator : PatchHashCalculator {
  override fun calculateHash(project: Project, file: FilePath, content: ByteArray?): String? {
    val repository = GitRepositoryManager.getInstance(project).getRepositoryForFileQuick(file) ?: return null
    val objectFormat = repository.objectFormat
    if (content == null) return "0".repeat(objectFormat.hexSize)

    val hashFunction = when (objectFormat) {
      GitObjectFormat.SHA1 -> Hashing.sha1()
      GitObjectFormat.SHA256 -> Hashing.sha256()
    }
    val header = "blob ${content.size}\u0000".toByteArray() //NON-NLS
    return hashFunction.newHasher().putBytes(header).putBytes(content).hash().toString()
  }
}