// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.maven.importing

import com.intellij.jarRepository.RemoteRepositoriesConfiguration
import com.intellij.jarRepository.RemoteRepositoryDescription
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.idea.maven.project.MavenProject
import org.jetbrains.idea.maven.project.MavenSettingsCache
import org.jetbrains.idea.maven.utils.MavenUtil

@ApiStatus.Internal
class MavenRemoteRepositoriesConfigurator : MavenWorkspaceConfigurator {
  private val COLLECTED_REPOSITORIES = Key.create<MutableSet<RemoteRepositoryDescription>>("COLLECTED_REPOSITORIES")

  override fun beforeModelApplied(context: MavenWorkspaceConfigurator.MutableModelContext) {
    val mavenProjects = context.mavenProjectsWithModules.map { it.mavenProject }
    val repositories = collectRepositoriesForMavenProjects(context.project, mavenProjects)
    COLLECTED_REPOSITORIES.set(context, repositories)
  }

  override fun afterModelApplied(context: MavenWorkspaceConfigurator.AppliedModelContext) {
    COLLECTED_REPOSITORIES.get(context)?.let { applyRepositories(context.project, it) }
  }

  private fun collectRepositoriesForMavenProjects(project: Project,
                                                  mavenProjects: Sequence<MavenProject>): MutableSet<RemoteRepositoryDescription> {
    val settingsFile =  MavenSettingsCache.getInstance(project).getEffectiveUserSettingsFile()

    return mavenProjects.flatMap { mavenProject ->
      mavenProject.remoteRepositories.asSequence().map { repo ->
        val mirror = MavenUtil.getMirror(settingsFile, repo.url, repo.id)
        RemoteRepositoryDescription(mirror?.id ?: repo.id, repo.name ?: repo.id, mirror?.url ?: repo.url).also {
          LOG.trace("Imported remote repository from ${mavenProject.mavenId}: ${it.id}/${it.name} at ${it.url}")
        }
      }
    }.toHashSet()
  }

  private fun applyRepositories(project: Project, mavenRepositories: MutableSet<RemoteRepositoryDescription>) {
    val repoConfig = RemoteRepositoriesConfiguration.getInstance(project)
    mavenRepositories.addAll(repoConfig.repositories)
    repoConfig.repositories = mavenRepositories.toList()
  }

  companion object {
    val LOG = Logger.getInstance(MavenRemoteRepositoriesConfigurator::class.java)
  }
}
