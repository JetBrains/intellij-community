// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.compiler.artifacts;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.packaging.artifacts.ModifiableArtifactModel;
import com.intellij.packaging.impl.artifacts.ArtifactBySourceFileFinder;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collection;

import static com.intellij.compiler.artifacts.ArtifactsTestFixture.commitModel;
import static com.intellij.compiler.artifacts.ArtifactsTestFixtureKt.artifactsTestFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertSame;

@TestApplication
public class ArtifactBySourceFileFinderTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<ArtifactsTestFixture> artifactsFixture = artifactsTestFixture(projectFixture);
  private ArtifactsTestFixture myFixture;

  @BeforeEach
  void setUpFixture() {
    myFixture = artifactsFixture.get();
  }

  @Test
  public void testAddRemoveDirectoryCopy() {
    final VirtualFile file = myFixture.createFile("a/b/c.txt");
    assertThat(findArtifacts(file)).isEmpty();

    final Artifact a = myFixture.addArtifact(myFixture.root().dirCopy(file.getParent()));
    assertSame(a, assertThat(findArtifacts(file)).singleElement().actual());

    final ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
    model.getOrCreateModifiableArtifact(a).getRootElement().removeAllChildren();
    commitModel(model);

    assertThat(findArtifacts(file)).isEmpty();
  }

  @Test
  public void testAddRemoveArtifact() {
    final VirtualFile file = myFixture.createFile("a/b/c.txt");
    assertThat(findArtifacts(file)).isEmpty();

    final Artifact a = myFixture.addArtifact(myFixture.root().file(file));
    assertSame(a, assertThat(findArtifacts(file)).singleElement().actual());

    myFixture.deleteArtifact(a);

    assertThat(findArtifacts(file)).isEmpty();
  }

  @Test
  public void testFindFileUnderSourceRoot() {
    final VirtualFile file = myFixture.createFile("src/a.xml");
    final Module module = myFixture.addModule("mmm", file.getParent());
    final Artifact a = myFixture.addArtifact(myFixture.root().module(module));
    assertSame(a, assertThat(findArtifacts(file)).singleElement().actual());
  }

  private Collection<? extends Artifact> findArtifacts(VirtualFile file) {
    return ReadAction.computeBlocking(() -> ArtifactBySourceFileFinder.getInstance(myFixture.getProject()).findArtifacts(file));
  }
}
