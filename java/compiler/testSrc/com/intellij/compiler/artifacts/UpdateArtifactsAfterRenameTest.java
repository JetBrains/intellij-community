// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.compiler.artifacts;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.ModifiableModuleModel;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.module.ModuleWithNameAlreadyExists;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.packaging.artifacts.ArtifactManager;
import com.intellij.packaging.artifacts.ModifiableArtifact;
import com.intellij.packaging.artifacts.ModifiableArtifactModel;
import com.intellij.packaging.elements.PackagingElementFactory;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static com.intellij.compiler.artifacts.ArtifactsTestFixture.assertLayout;
import static com.intellij.compiler.artifacts.ArtifactsTestFixture.renameFile;
import static com.intellij.compiler.artifacts.ArtifactsTestFixtureKt.artifactsTestFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;

@TestApplication
public class UpdateArtifactsAfterRenameTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<ArtifactsTestFixture> artifactsFixture = artifactsTestFixture(projectFixture);
  private ArtifactsTestFixture myFixture;

  @BeforeEach
  void setUpFixture() {
    myFixture = artifactsFixture.get();
  }

  @Test
  public void testRenameFile() {
    final VirtualFile file = myFixture.createFile("a.txt");
    final Artifact artifact = myFixture.addArtifact(myFixture.root().dir("xxx").file(file));
    renameFile(file, "b.txt");
    assertLayout(artifact, "<root>\n" +
                           " xxx/\n" +
                           "  file:" + myFixture.getProjectBasePath() + "/b.txt");
  }

  @Test
  public void testRenameDirectory() {
    final VirtualFile dir = myFixture.createFile("dir/a.txt").getParent();
    final Artifact artifact = myFixture.addArtifact(myFixture.root().dirCopy(dir));
    renameFile(dir, "xxx");
    assertLayout(artifact, "<root>\n" +
                           " dir:" + myFixture.getProjectBasePath() + "/xxx");
  }

  @Test
  public void testRenameDirectoryForTwoArtifacts() {
    final VirtualFile dir = myFixture.createFile("dir/a.txt").getParent();
    final Artifact artifact = myFixture.addArtifact(myFixture.root().dirCopy(dir));
    final Artifact artifact2 = myFixture.addArtifact(myFixture.root().dirCopy(dir));
    renameFile(dir, "xxx");
    assertLayout(artifact, "<root>\n" +
                           " dir:" + myFixture.getProjectBasePath() + "/xxx");
    assertLayout(artifact2, "<root>\n" +
                            " dir:" + myFixture.getProjectBasePath() + "/xxx");
  }

  @Test
  public void testRenameDirectoryForTwoArtifactsAndSecondRename() {
    final VirtualFile dir = myFixture.createFile("dir/a.txt").getParent();
    final Artifact artifact = myFixture.addArtifact(myFixture.root().dirCopy(dir));
    final Artifact artifact2 = myFixture.addArtifact(myFixture.root().dirCopy(dir));
    renameFile(dir, "xxx");
    assertLayout(artifact, "<root>\n" +
                           " dir:" + myFixture.getProjectBasePath() + "/xxx");
    assertLayout(artifact2, "<root>\n" +
                            " dir:" + myFixture.getProjectBasePath() + "/xxx");
    renameFile(dir, "yyy");
    assertLayout(artifact, "<root>\n" +
                           " dir:" + myFixture.getProjectBasePath() + "/yyy");
    assertLayout(artifact2, "<root>\n" +
                            " dir:" + myFixture.getProjectBasePath() + "/yyy");
  }

  @Test
  public void testRenameDirectoryForTwoArtifactsAndAddingRoots() {
    final VirtualFile dir = myFixture.createFile("dir/a.txt").getParent();
    final VirtualFile dir2 = myFixture.createFile("dir2/b.txt").getParent();
    final Artifact artifact = myFixture.addArtifact(myFixture.root().dirCopy(dir));
    renameFile(dir, "xxx");
    assertLayout(artifact, "<root>\n" +
                           " dir:" + myFixture.getProjectBasePath() + "/xxx");

    final PackagingElementFactory packagingElementFactory = PackagingElementFactory.getInstance();
    ModifiableArtifactModel model = ArtifactManager.getInstance(myFixture.getProject()).createModifiableModel();
    ModifiableArtifact mutableArtifact = model.getOrCreateModifiableArtifact(artifact);
    mutableArtifact.getRootElement().addFirstChild(packagingElementFactory.createDirectoryCopyWithParentDirectories(dir2.getPath(), "/"));
    WriteAction.runAndWait(() -> {
      model.commit();
    });

    assertLayout(artifact, "<root>\n" +
                           " dir:" + myFixture.getProjectBasePath() + "/dir2\n" +
                           " dir:" + myFixture.getProjectBasePath() + "/xxx"
    );

    renameFile(dir2, "yyy");
    assertLayout(artifact, "<root>\n" +
                           " dir:" + myFixture.getProjectBasePath() + "/yyy\n" +
                           " dir:" + myFixture.getProjectBasePath() + "/xxx"
    );
  }

  @Test
  public void testRenameDirectoryForRemovedArtifactElements() {
    final VirtualFile dir = myFixture.createFile("dir/a.txt").getParent();
    final Artifact artifact = myFixture.addArtifact(myFixture.root().dirCopy(dir));
    renameFile(dir, "xxx");
    assertLayout(artifact, "<root>\n" +
                           " dir:" + myFixture.getProjectBasePath() + "/xxx");

    final PackagingElementFactory packagingElementFactory = PackagingElementFactory.getInstance();
    ModifiableArtifactModel model = ArtifactManager.getInstance(myFixture.getProject()).createModifiableModel();
    ModifiableArtifact mutableArtifact = model.getOrCreateModifiableArtifact(artifact);
    mutableArtifact.getRootElement().removeChild(mutableArtifact.getRootElement().getChildren().get(0));
    WriteAction.runAndWait(() -> {
      model.commit();
    });

    assertLayout(artifact, "<root>");

    renameFile(dir, "zzz");
    assertLayout(artifact, "<root>");
  }

  @Test
  public void testMoveFile() {
    final VirtualFile file = myFixture.createFile("a/xxx.txt");
    final Artifact artifact = myFixture.addArtifact(myFixture.root().file(file));
    VirtualFile baseDir = myFixture.getProjectBaseDir();
    moveFile(file, VfsTestUtil.createDir(baseDir, "b"));
    assertLayout(artifact, "<root>\n" +
                           " file:" + myFixture.getProjectBasePath() + "/b/xxx.txt");
  }

  @Test
  public void testRenameParentDir() {
    final VirtualFile file = myFixture.createFile("x/a.txt");
    final Artifact artifact = myFixture.addArtifact(myFixture.root().file(file));
    renameFile(file.getParent(), "y");
    assertLayout(artifact, "<root>\n" +
                           " file:" + myFixture.getProjectBasePath() + "/y/a.txt");
  }

  @Test
  public void testMoveParentDir() {
    final VirtualFile file = myFixture.createFile("a/b/c.txt");
    final Artifact artifact = myFixture.addArtifact(myFixture.root().file(file));
    VirtualFile baseDir = myFixture.getProjectBaseDir();
    moveFile(file.getParent(), VfsTestUtil.createDir(baseDir, "d"));
    assertLayout(artifact, "<root>\n" +
                           " file:" + myFixture.getProjectBasePath() + "/d/b/c.txt");
  }

  @Test
  public void testRenameArtifact() {
    final Artifact xxx = myFixture.addArtifact("xxx");
    final Artifact artifact = myFixture.addArtifact(myFixture.root().artifact(xxx));
    myFixture.rename(xxx, "yyy");
    assertLayout(artifact, "<root>\n" +
                           " artifact:yyy");
  }

  @Test
  public void testRenameModule() throws ModuleWithNameAlreadyExists {
    final ModuleManager moduleManager = ModuleManager.getInstance(myFixture.getProject());
    final Module module = WriteAction.computeAndWait(() -> {
      Module res = moduleManager.newModule(myFixture.getProjectBasePath() + "/myModule.iml", JavaModuleType.getModuleType().getId());
      return res;
    });
    final Artifact artifact = myFixture.addArtifact(myFixture.root().module(module).moduleSource(module));

    assertLayout(artifact, """
      <root>
       module:myModule
       module sources:myModule""");
    WriteAction.runAndWait(() -> {
      final ModifiableModuleModel model = moduleManager.getModifiableModel();
      model.renameModule(module, "newName");
      model.commit();
    });

    assertLayout(artifact, """
      <root>
       module:newName
       module sources:newName""");

    moduleManager.disposeModule(module);

    assertLayout(artifact, """
      <root>
       module:newName
       module sources:newName""");
  }

  private void moveFile(final VirtualFile file, final VirtualFile newParent) {
    try {
      WriteAction.runAndWait(() -> file.move(this, newParent));
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

}
