// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.repo

import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.channels.EelDelicateApi
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.setEelDescriptor
import git4idea.config.GitVcsSettings
import git4idea.test.GitPlatformTestContext
import java.io.File

/**
 * Gives the project an environment that does not contain the repository root.
 * Sets the Git path of the project to a file that is not a Git executable.
 * Disables the registry keys for Eel, so that the project uses this path.
 */
@OptIn(EelDelicateApi::class)
internal fun GitPlatformTestContext.withProjectOfAnotherGit(action: () -> Unit) {
  val disposable = Disposer.newDisposable()
  val settings = GitVcsSettings.getInstance(project)
  val oldPathToGit = settings.pathToGit
  try {
    for (key in listOf("git.use.eel.for.local.projects", "git.use.eel.for.wsl.projects", "git.use.eel.for.container.projects")) {
      Registry.get(key).setValue(false, disposable)
    }
    project.setEelDescriptor(object : EelDescriptor {
      override val name: String = "git-test-environment-of-the-project"
      override val osFamily = LocalEelDescriptor.osFamily
    })
    settings.pathToGit = File(projectPath, "no-git-here").path
    action()
  }
  finally {
    settings.pathToGit = oldPathToGit
    project.setEelDescriptor(LocalEelDescriptor)
    Disposer.dispose(disposable)
  }
}
