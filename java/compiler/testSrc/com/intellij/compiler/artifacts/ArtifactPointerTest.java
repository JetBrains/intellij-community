package com.intellij.compiler.artifacts;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.packaging.artifacts.ArtifactManager;
import com.intellij.packaging.artifacts.ArtifactPointer;
import com.intellij.packaging.artifacts.ArtifactPointerManager;
import com.intellij.packaging.artifacts.ModifiableArtifact;
import com.intellij.packaging.artifacts.ModifiableArtifactModel;
import com.intellij.packaging.impl.artifacts.ArtifactPointerManagerImpl;
import com.intellij.packaging.impl.artifacts.PlainArtifactType;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.intellij.compiler.artifacts.ArtifactsTestFixture.commitModel;
import static com.intellij.compiler.artifacts.ArtifactsTestFixtureKt.artifactsTestFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ArtifactPointerTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<ArtifactsTestFixture> artifactsFixture = artifactsTestFixture(projectFixture);
  private ArtifactsTestFixture myFixture;

  @BeforeEach
  void setUpFixture() {
    myFixture = artifactsFixture.get();
  }

  @Test
  public void testCreateFromName() {
    final Artifact artifact = myFixture.addArtifact("art");
    final ArtifactPointer pointer = getPointerManager().createPointer("art");
    assertSame(artifact, ReadAction.computeBlocking(() -> pointer.getArtifact()));
    assertSame(artifact, ReadAction.computeBlocking(() -> pointer.findArtifact(myFixture.getArtifactManager())));
    assertSame(pointer, getPointerManager().createPointer(artifact));
    assertEquals("art", pointer.getArtifactName());
  }

  @Test
  public void testCreateFromArtifact() {
    final Artifact artifact = myFixture.addArtifact("aaa");
    final ArtifactPointer pointer = getPointerManager().createPointer(artifact);
    assertSame(artifact, ReadAction.computeBlocking(() -> pointer.getArtifact()));
    assertEquals("aaa", pointer.getArtifactName());
    assertSame(pointer, getPointerManager().createPointer("aaa"));
  }

  @Test
  public void testRenameArtifact() {
    final Artifact artifact = myFixture.addArtifact("art1");
    final ArtifactPointer pointer = getPointerManager().createPointer("art1");
    assertSame(artifact, ReadAction.computeBlocking(() -> pointer.getArtifact()));
    assertEquals("art1", pointer.getArtifactName());

    final Artifact newArtifact = myFixture.rename(artifact, "art2");
    assertSame(newArtifact, ReadAction.computeBlocking(() -> pointer.getArtifact()));
    assertEquals("art2", pointer.getArtifactName());
    assertSame(pointer, getPointerManager().createPointer("art2"));
  }

  @Test
  public void testCreateArtifactAfterPointer() {
    final ArtifactPointer pointer = getPointerManager().createPointer("xxx");
    assertNull(ReadAction.computeBlocking(() -> pointer.getArtifact()));

    final Artifact artifact = myFixture.addArtifact("xxx");
    assertSame(artifact, ReadAction.computeBlocking(() -> pointer.getArtifact()));
    assertSame(pointer, getPointerManager().createPointer("xxx"));
    assertSame(pointer, getPointerManager().createPointer(artifact));
  }

  @Test
  public void testDeleteArtifact() {
    final Artifact artifact = myFixture.addArtifact("abc");
    final ArtifactPointer pointer = getPointerManager().createPointer(artifact);
    assertSame(artifact, ReadAction.computeBlocking(() -> pointer.getArtifact()));

    myFixture.deleteArtifact(artifact);
    assertNull(ReadAction.computeBlocking(() -> pointer.getArtifact()));
  }

  @Test
  public void testRemoveAndAdd() {
    final Artifact artifact = myFixture.addArtifact("abc");
    final ArtifactPointer pointer = getPointerManager().createPointer(artifact);
    assertSame(artifact, ReadAction.computeBlocking(() -> pointer.getArtifact()));

    myFixture.deleteArtifact(artifact);

    assertNull(ReadAction.computeBlocking(() -> pointer.getArtifact()));

    final Artifact artifact2 = myFixture.addArtifact("abc");
    assertSame(artifact2, ReadAction.computeBlocking(() -> pointer.getArtifact()));
    assertSame(pointer, getPointerManager().createPointer(artifact2));
  }

  @Test
  public void testReloadArtifact() {
    final Artifact oldArtifact = myFixture.addArtifact("xxx");
    final ArtifactPointer pointer = getPointerManager().createPointer(oldArtifact);

    ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
    model.removeArtifact(oldArtifact);
    final ModifiableArtifact newArtifact = model.addArtifact("xxx", PlainArtifactType.getInstance());
    commitModel(model);

    assertSame(pointer, getPointerManager().createPointer(newArtifact));
    assertSame(pointer, getPointerManager().createPointer("xxx"));
    assertSame(newArtifact, ReadAction.computeBlocking(() -> pointer.getArtifact()));

    model = myFixture.getArtifactManager().createModifiableModel();
    model.removeArtifact(newArtifact);
    final ModifiableArtifact newArtifact2 = model.addArtifact("xxx", PlainArtifactType.getInstance());
    commitModel(model);

    assertSame(pointer, getPointerManager().createPointer(newArtifact2));
    assertSame(pointer, getPointerManager().createPointer("xxx"));
    assertSame(newArtifact2, ReadAction.computeBlocking(() -> pointer.getArtifact()));
  }

  @Test
  public void testRenameModifiable() {
    final Artifact a = myFixture.addArtifact("a");
    final ArtifactPointer p = getPointerManager().createPointer(a);

    final ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
    assertSame(a, ReadAction.computeBlocking(() -> p.getArtifact()));
    final ModifiableArtifact modifiable = model.getOrCreateModifiableArtifact(a);
    assertSame(modifiable, ReadAction.computeBlocking(() -> p.findArtifact(model)));
    modifiable.setName("b");
    assertSame(a, ReadAction.computeBlocking(() -> p.getArtifact()));
    assertSame(modifiable, ReadAction.computeBlocking(() -> p.findArtifact(model)));
    assertEquals("a", p.getArtifactName());
    assertEquals("b", p.getArtifactName(model));

    commitModel(model);
    assertSame(a, ReadAction.computeBlocking(() -> p.getArtifact()));
    assertEquals("b", p.getArtifactName());
  }

  @Test
  public void testModifyArtifact() {
    final Artifact artifact = myFixture.addArtifact("a");
    ArtifactPointer pointer = getPointerManager().createPointer(artifact);

    final ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
    assertSame(artifact, ReadAction.computeBlocking(() -> pointer.getArtifact()));

    final ModifiableArtifact modifiable = model.getOrCreateModifiableArtifact(artifact);
    assertSame(artifact, ReadAction.computeBlocking(() -> pointer.getArtifact()));
    assertSame(modifiable, ReadAction.computeBlocking(() -> pointer.findArtifact(model)));
    assertSame(artifact, ReadAction.computeBlocking(() -> pointer.getArtifact()));

    assertSame(pointer, getPointerManager().createPointer(artifact));
    assertSame(pointer, getPointerManager().createPointer("a"));

    commitModel(model);

    assertSame(artifact, ReadAction.computeBlocking(() -> pointer.getArtifact()));
    Map.Entry<String, ? extends ArtifactPointer> mapping = assertThat(getPointerManager().getResolvedPointers()).singleElement().actual();
    assertEquals(artifact.getName(), mapping.getKey());
    assertSame(artifact, ReadAction.computeBlocking(() -> mapping.getValue().getArtifact()));
    assertSame(pointer, mapping.getValue());
  }

  @Test
  public void testSurviveAfterCommit() {
    ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
    model.addArtifact("a", PlainArtifactType.getInstance());
    commitModel(model);

    Artifact artifact = ReadAction.computeBlocking(() -> ArtifactManager.getInstance(myFixture.getProject()).findArtifact("a"));
    ArtifactPointer pointer = getPointerManager().createPointer(artifact);
    assertSame(artifact, ReadAction.computeBlocking(() -> pointer.getArtifact()));
    assertSame(artifact, ReadAction.computeBlocking(() -> pointer.findArtifact(myFixture.getArtifactManager())));

    ModifiableArtifactModel model2 = myFixture.getArtifactManager().createModifiableModel();
    model2.getOrCreateModifiableArtifact(artifact).setName("b");
    assertEquals("b", pointer.getArtifactName(model2));
    commitModel(model2);

    assertSame(pointer, getPointerManager().createPointer(artifact));
    Map.Entry<String, ? extends ArtifactPointer> mapping = assertThat(getPointerManager().getResolvedPointers()).singleElement().actual();
    assertEquals("b", mapping.getKey());
    assertEquals("b", artifact.getName());
    assertSame(artifact, ReadAction.computeBlocking(() -> mapping.getValue().getArtifact()));
    assertSame(pointer, mapping.getValue());
    assertSame(pointer, getPointerManager().createPointer("b"));

    final Artifact b = ReadAction.computeBlocking(() -> myFixture.getArtifactManager().findArtifact("b"));
    assertNotNull(b);
    assertSame(b, ReadAction.computeBlocking(() -> pointer.getArtifact()));
    assertEquals("b", pointer.getArtifactName());

    myFixture.rename(b, "c");
    assertSame(b, ReadAction.computeBlocking(() -> pointer.getArtifact()));
    assertEquals("c", pointer.getArtifactName());
  }
  
  @Test
  public void testSurviveAfterReload() {
    final Artifact artifact = myFixture.addArtifact("a");
    final ArtifactPointer pointer = getPointerManager().createPointer(artifact);
    assertSame(artifact, ReadAction.computeBlocking(() -> pointer.getArtifact()));

    myFixture.deleteArtifact(artifact);
    assertNull(ReadAction.computeBlocking(() -> pointer.getArtifact()));

    final Artifact newArtifact = myFixture.addArtifact("a");
    assertSame(newArtifact, ReadAction.computeBlocking(() -> pointer.getArtifact()));
  }

  @Test
  public void testDisposePointer() {
    final ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
    final ModifiableArtifact artifact = model.addArtifact("a", PlainArtifactType.getInstance());
    final ArtifactPointer pointer = getPointerManager().createPointer(artifact, model);
    assertSame(artifact, ReadAction.computeBlocking(() -> pointer.getArtifact()));
    model.dispose();
    assertNull(ReadAction.computeBlocking(() -> pointer.getArtifact()));
    assertTrue(getPointerManager().getResolvedPointers().isEmpty());
  }

  @Test
  public void testDisposePointerForModifiableCopyAfterCommit() {
    Artifact a = myFixture.addArtifact("a");
    ModifiableArtifactModel model = myFixture.getArtifactManager().createModifiableModel();
    ModifiableArtifact modifiable = model.getOrCreateModifiableArtifact(a);
    ArtifactPointer pointer = getPointerManager().createPointer(modifiable);
    assertSame(modifiable, ReadAction.computeBlocking(() -> pointer.getArtifact()));
    commitModel(model);
    assertSame(a, ReadAction.computeBlocking(() -> pointer.getArtifact()));
    Map.Entry<String, ? extends ArtifactPointer> mapping = assertThat(getPointerManager().getResolvedPointers()).singleElement().actual();
    assertEquals(a.getName(), mapping.getKey());
    assertSame(a, ReadAction.computeBlocking(() -> mapping.getValue().getArtifact()));
    assertSame(pointer, mapping.getValue());
  }

  private ArtifactPointerManagerImpl getPointerManager() {
    return (ArtifactPointerManagerImpl)ArtifactPointerManager.getInstance(myFixture.getProject());
  }
}
