// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler.artifacts.ui;

import com.intellij.compiler.artifacts.ArtifactsTestFixture;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.libraries.Library;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.compiler.artifacts.ArtifactsTestFixture.assertLayout;
import static com.intellij.compiler.artifacts.ArtifactsTestFixture.getFastUtilJar;
import static com.intellij.compiler.artifacts.ArtifactsTestFixtureKt.artifactsTestFixture;
import static com.intellij.compiler.artifacts.ui.TestArtifactEditor.runAction;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;

@TestApplication
public class RemoveActionTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<ArtifactsTestFixture> artifactsFixture = artifactsTestFixture(projectFixture);
  private ArtifactsTestFixture myFixture;

  @BeforeEach
  void setUpFixture() {
    myFixture = artifactsFixture.get();
  }

  @Test
  public void testSimple() {
    TestArtifactEditor.run(myFixture, myFixture.addArtifact(myFixture.root().file(myFixture.createFile("a.txt"))), false, editor -> {
      editor.assertLayout("<root>\n" +
                          " file:" + myFixture.getProjectBasePath() + "/a.txt");
      editor.selectNode("a.txt");
      removeSelected(editor, false);

      editor.assertLayout("<root>");
    });
  }

  @Test
  public void testElementInIncludedArtifact() {
    final Artifact included = myFixture.addArtifact("included", myFixture.root().file(myFixture.createFile("a.txt")));
    TestArtifactEditor.run(myFixture, myFixture.addArtifact(myFixture.archive("x.jar").artifact(included)), true, editor -> {
      editor.selectNode("a.txt");

      removeSelected(editor, true);

      editor.assertLayout("x.jar");
      editor.applyChanges();
      assertLayout(included, "<root>\n" +
                             " file:" + myFixture.getProjectBasePath() + "/a.txt");
    });
  }

  @Test
  public void testElementInDirInIncludedArtifact() {
    final Artifact included = myFixture.addArtifact("included", myFixture.root().dir("y").file(myFixture.createFile("z.txt")));
    TestArtifactEditor.run(myFixture, myFixture.addArtifact(myFixture.root().dir("x").artifact(included)), true, editor -> {
      editor.selectNode("x/y/z.txt");
      removeSelected(editor, true);

      editor.assertLayout("""
                            <root>
                             x/
                            """);
    });
  }

  @Test
  public void testJarFileInLibrary() {
    VirtualFile jDomJar = getFastUtilJar();
    final Library library = myFixture.addProjectLibrary(null, "jdom", jDomJar);
    TestArtifactEditor.run(myFixture, myFixture.addArtifact(myFixture.root().lib(library)), true, editor -> {
      editor.selectNode(jDomJar.getName());
      removeSelected(editor, true);

      editor.assertLayout("<root>");
    });
  }

  @Test
  public void testOneFileInThreeArtifacts() {
    final VirtualFile file = myFixture.createFile("a.txt");
    final Artifact a1 = myFixture.addArtifact("a1", myFixture.root().file(file));
    final Artifact a2 = myFixture.addArtifact("a2", myFixture.root().file(file));
    TestArtifactEditor.run(myFixture, myFixture.addArtifact(myFixture.root().artifact(a1).artifact(a2).file(file)), true, editor -> {
      editor.selectNode("a.txt");

      editor.assertLayout("<root>\n" +
                          " artifact:a1\n" +
                          " artifact:a2\n" +
                          " file:" + myFixture.getProjectBasePath() + "/a.txt");
      removeSelected(editor, true);
      editor.assertLayout("<root>");
    });
  }

  @Test
  public void testDirectoryFromTwoArtifacts() {
    final Artifact a1 = myFixture.addArtifact("a1", myFixture.root().dir("dir").file(myFixture.createFile("a.txt")));
    final Artifact a2 = myFixture.addArtifact("a2", myFixture.root().dir("dir").file(myFixture.createFile("b.txt")));
    TestArtifactEditor.run(myFixture, myFixture.addArtifact(myFixture.root().dir("x").artifact(a1).artifact(a2)), true, editor -> {
      editor.selectNode("x/dir");

      editor.assertLayout("""
                            <root>
                             x/
                              artifact:a1
                              artifact:a2""");
      removeSelected(editor, true);
      editor.assertLayout("<root>\n" +
                          " x/");
    });
  }

  @Test
  public void testArtifactIncludedInArtifact() {
    final Artifact a1 = myFixture.addArtifact("a1", myFixture.root().file(myFixture.createFile("a.txt")));
    final Artifact a2 = myFixture.addArtifact("a2", myFixture.root().artifact(a1));
    TestArtifactEditor.run(myFixture, myFixture.addArtifact(myFixture.root().artifact(a2)), true, editor -> {
      editor.selectNode("a.txt");

      editor.assertLayout("<root>\n" +
                          " artifact:a2");
      removeSelected(editor, true);
      editor.assertLayout("<root>");
    });
  }

  private static void removeSelected(TestArtifactEditor editor, boolean confirmationExpected) {
    runAction(() -> editor.getEditor().getLayoutTreeComponent().removeSelectedElements(), confirmationExpected);
  }
}
