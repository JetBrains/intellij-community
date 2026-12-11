// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.maven.server;

import org.apache.maven.artifact.InvalidRepositoryException;
import org.apache.maven.artifact.repository.ArtifactRepository;
import org.apache.maven.model.Repository;
import org.apache.maven.plugin.LegacySupport;
import org.apache.maven.repository.RepositorySystem;
import org.codehaus.plexus.PlexusContainer;
import org.codehaus.plexus.component.repository.exception.ComponentLookupException;
import org.eclipse.aether.RepositorySystemSession;

import java.util.Collections;
import java.util.List;

final class Maven3ProjectUtils {
  private Maven3ProjectUtils() { }

  /**
   * Builds an artifact repository and applies the mirror, proxy and authentication settings of the current session.
   * A copy of {@code org.apache.maven.project.ProjectUtils.buildArtifactRepository}, which Maven 3.10.3 removed.
   */
  static ArtifactRepository buildArtifactRepository(Repository repo, PlexusContainer container) throws InvalidRepositoryException {
    RepositorySystem repositorySystem;
    RepositorySystemSession session;
    try {
      repositorySystem = container.lookup(RepositorySystem.class);
      session = container.lookup(LegacySupport.class).getRepositorySession();
    }
    catch (ComponentLookupException e) {
      throw new IllegalStateException(e);
    }

    ArtifactRepository repository = repositorySystem.buildArtifactRepository(repo);
    if (session != null) {
      List<ArtifactRepository> repositories = Collections.singletonList(repository);
      repositorySystem.injectMirror(session, repositories);
      repositorySystem.injectProxy(session, repositories);
      repositorySystem.injectAuthentication(session, repositories);
    }
    return repository;
  }
}
