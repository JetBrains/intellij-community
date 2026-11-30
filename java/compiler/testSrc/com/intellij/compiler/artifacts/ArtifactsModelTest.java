// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.compiler.artifacts;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.project.Project;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.packaging.artifacts.ArtifactListener;
import com.intellij.packaging.artifacts.ArtifactManager;
import com.intellij.packaging.artifacts.ModifiableArtifact;
import com.intellij.packaging.artifacts.ModifiableArtifactModel;
import com.intellij.packaging.elements.CompositePackagingElement;
import com.intellij.packaging.impl.artifacts.PlainArtifactType;
import com.intellij.packaging.impl.elements.ArtifactRootElementImpl;
import com.intellij.packaging.impl.elements.DirectoryPackagingElement;
import com.intellij.packaging.impl.elements.LibraryPackagingElement;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.compiler.artifacts.ArtifactsTestFixtureKt.artifactsTestFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class ArtifactsModelTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<ArtifactsTestFixture> artifactsFixture = artifactsTestFixture(projectFixture);
  private ArtifactsTestFixture myFixture;

  @BeforeEach
  void setUpFixture() {
    myFixture = artifactsFixture.get();
  }

  @Test
  public void testAddArtifact() {
    assertThat(getArtifacts()).isEmpty();

    final long count = getModificationCount();
    final ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
    final ModifiableArtifact artifact = model.addArtifact("new art", PlainArtifactType.getInstance());
    artifact.setBuildOnMake(true);
    artifact.setOutputPath("/myout");
    artifact.setName("xxx");

    final MyArtifactListener listener = subscribe();
    assertThat(getArtifacts()).isEmpty();
    commit(model);
    final Artifact newArt = assertThat(getArtifacts()).singleElement().actual();
    assertEquals("xxx", newArt.getName());
    assertTrue(newArt.isBuildOnMake());
    assertEquals("/myout", newArt.getOutputPath());
    assertEquals("added:xxx;", listener.clearMessages());
    assertTrue(getModificationCount() > count);
  }

  @Test
  public void testAccessArtifactElementsThatAreUnderModification() {
    assertThat(getArtifacts()).isEmpty();

    var artifact = myFixture.addArtifact("MyArtifact", new ArtifactRootElementImpl());

    ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
    ModifiableArtifact modifiableArtifact = model.getOrCreateModifiableArtifact(artifact);
    modifiableArtifact.getRootElement().getChildren();  // This is important to access prev root element
    modifiableArtifact.setRootElement(new ArtifactRootElementImpl());

    var found = model.getArtifactsByType(PlainArtifactType.getInstance()).stream().findFirst().get();
    CompositePackagingElement<?> root = found.getRootElement();

    root.getChildren();
  }

  @Test
  public void testAccessArtifactElementsThatAreUnderModification2() {
    assertThat(getArtifacts()).isEmpty();

    ArtifactRootElementImpl myRoot = new ArtifactRootElementImpl();
    myRoot.addFirstChild(new DirectoryPackagingElement("dir"));
    var artifact = myFixture.addArtifact("MyArtifact", myRoot);

    ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
    ModifiableArtifact modifiableArtifact = model.getOrCreateModifiableArtifact(artifact);
    ((CompositePackagingElement<?>)modifiableArtifact.getRootElement().getChildren().get(0)).getChildren();  // This is important to access prev root element
    modifiableArtifact.setRootElement(new ArtifactRootElementImpl());

    var found = model.getArtifactsByType(PlainArtifactType.getInstance()).stream().findFirst().get();
    CompositePackagingElement<?> root = found.getRootElement();

    ((CompositePackagingElement<?>)root.getChildren().get(0)).getChildren();
  }

  private long getModificationCount() {
    return myFixture.getArtifactManager().getModificationTracker().getModificationCount();
  }

  @Test
  public void testRemoveArtifact() {
    Artifact artifact = myFixture.addArtifact("aaa");
    assertSame(artifact, assertThat(getArtifacts()).singleElement().actual());

    final ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
    model.removeArtifact(artifact);
    final MyArtifactListener listener = subscribe();
    commit(model);

    assertThat(getArtifacts()).isEmpty();
    assertEquals("removed:aaa;", listener.clearMessages());
  }

  @Test
  public void testRemoveArtifactWithExistingModifiableArtifact() {
    Artifact artifact = myFixture.addArtifact("aaa");
    assertSame(artifact, assertThat(getArtifacts()).singleElement().actual());

    final ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();

    // Just create an instance of modifiable artifact
    model.getOrCreateModifiableArtifact(artifact);

    model.removeArtifact(artifact);
    final MyArtifactListener listener = subscribe();
    commit(model);

    assertThat(getArtifacts()).isEmpty();
    assertEquals("removed:aaa;", listener.clearMessages());
  }

  @Test
  public void testChangeAndRemoveArtifact() {
    doTestChangeAndRemove(false);
  }

  @Test
  public void testChangeAndRemoveOriginalArtifact() {
    doTestChangeAndRemove(true);
  }

  private void doTestChangeAndRemove(final boolean removeOriginal) {
    final Artifact artifact = myFixture.addArtifact("aaa");
    final ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
    final ModifiableArtifact modifiable = model.getOrCreateModifiableArtifact(artifact);
    modifiable.setName("bbb");
    model.removeArtifact(removeOriginal ? artifact : modifiable);


    final MyArtifactListener listener = subscribe();
    commit(model);
    assertThat(getArtifacts()).isEmpty();
    assertEquals("removed:aaa;", listener.clearMessages());
  }

  private static void commit(ModifiableArtifactModel model) {
    WriteAction.runAndWait(() -> model.commit());
  }

  @Test
  public void testChangeArtifact() {
    Artifact artifact = myFixture.addArtifact("xxx");

    long count = getModificationCount();
    ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
    assertFalse(model.isModified());
    assertSame(artifact, model.getArtifactByOriginal(artifact));

    ModifiableArtifact modifiable = model.getOrCreateModifiableArtifact(artifact);
    assertNotNull(modifiable);
    assertEquals("xxx", modifiable.getName());
    assertNotSame(modifiable, artifact);

    modifiable.setOutputPath("/aaa");
    modifiable.setName("qqq");
    assertThat(artifact.getOutputPath()).isEqualTo(myFixture.getProject().getBasePath() + "/out/artifacts/xxx");
    assertEquals("xxx", artifact.getName());

    assertSame(modifiable, model.getOrCreateModifiableArtifact(artifact));
    assertSame(modifiable, model.getOrCreateModifiableArtifact(modifiable));
    assertSame(modifiable, assertThat(model.getArtifacts()).singleElement().actual());
    assertSame(modifiable, model.findArtifact("qqq"));
    assertNull(model.findArtifact("xxx"));
    assertSame(modifiable, model.getArtifactByOriginal(artifact));
    assertTrue(model.isModified());

    MyArtifactListener listener = subscribe();
    commit(model);
    assertEquals("changed:xxx->qqq;", listener.clearMessages());
    Artifact newArtifact = assertThat(getArtifacts()).singleElement().actual();
    assertEquals("qqq", newArtifact.getName());
    assertEquals("/aaa", newArtifact.getOutputPath());
    assertSame(newArtifact, artifact);
    assertTrue(getModificationCount() > count);
  }

  @Test
  public void testReplaceArtifact() {
    // This test checks if the recreation of the artifact with the same name doesn't replace the new artifact with the new one
    Artifact artifact = myFixture.addArtifact("aaa");
    assertSame(artifact, assertThat(getArtifacts()).singleElement().actual());

    final ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();

    // Just create a modifiable artifact
    model.getOrCreateModifiableArtifact(artifact);

    model.removeArtifact(artifact);

    ModifiableArtifact newModifiableArtifact = model.addArtifact("aaa", PlainArtifactType.getInstance());
    newModifiableArtifact.setBuildOnMake(true);
    commit(model);

    assertTrue(newModifiableArtifact.isBuildOnMake());
  }

  @Test
  public void testReplaceArtifactWithCheckingModifiableArtifactData() {
    // This test checks if the recreation of the artifact with the same name doesn't replace the new artifact with the new one
    Artifact artifact = myFixture.addArtifact("A");
    assertSame(artifact, assertThat(getArtifacts()).singleElement().actual());
    final ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
    // Just create a modifiable artifact
    ModifiableArtifact newArtifact = model.getOrCreateModifiableArtifact(artifact);
    model.removeArtifact(artifact);
    ModifiableArtifact newModifiableArtifact = model.addArtifact("A", PlainArtifactType.getInstance());
    newModifiableArtifact.setBuildOnMake(true);
    newModifiableArtifact.setOutputPath("B");
    commit(model);
    assertEquals("B", newModifiableArtifact.getOutputPath());
    assertTrue(newModifiableArtifact.isBuildOnMake());
    assertFalse(newArtifact.isBuildOnMake());
    assertNotEquals("B", newArtifact.getOutputPath());
  }

  @Test
  public void  testLibraryElementHasPresentationWithoutStorage() {
    try {
      new LibraryPackagingElement("level", "libName", "name").createPresentation(
        new TestPackagingEditorContext(new TestArtifactsStructureConfigurableContext(myFixture.getProject()), null));
    }
    catch (Exception e) {
      e.printStackTrace();
      fail("Exception is not expected");
    }
  }

  private Artifact[] getArtifacts() {
    return ReadAction.computeBlocking(() -> myFixture.getArtifactManager().getArtifacts());
  }

  private MyArtifactListener subscribe() {
    final MyArtifactListener listener = new MyArtifactListener();
    myFixture.getProject().getMessageBus().connect().subscribe(ArtifactManager.TOPIC, listener);
    return listener;
  }

  private static class MyArtifactListener implements ArtifactListener {
    private final StringBuilder myMessages = new StringBuilder();

    @Override
    public void artifactAdded(@NotNull Artifact artifact) {
      myMessages.append("added:").append(artifact.getName()).append(";");
    }

    @Override
    public void artifactRemoved(@NotNull Artifact artifact) {
      myMessages.append("removed:").append(artifact.getName()).append(";");
    }

    @Override
    public void artifactChanged(@NotNull Artifact artifact, @NotNull String oldName) {
      myMessages.append("changed:").append(oldName).append("->").append(artifact.getName()).append(";");
    }

    public String clearMessages() {
      final String messages = myMessages.toString();
      myMessages.setLength(0);
      return messages;
    }
  }
}
