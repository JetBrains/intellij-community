// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler.artifacts.ui;

import com.intellij.compiler.artifacts.ArtifactsTestFixture;
import com.intellij.compiler.artifacts.ArtifactsTestUtil;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ui.configuration.artifacts.ArtifactEditorEx;
import com.intellij.openapi.roots.ui.configuration.artifacts.LayoutTreeComponent;
import com.intellij.openapi.roots.ui.configuration.artifacts.actions.ExtractArtifactAction;
import com.intellij.openapi.roots.ui.configuration.artifacts.actions.IExtractArtifactDialog;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.packaging.artifacts.ArtifactType;
import com.intellij.packaging.impl.artifacts.PlainArtifactType;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.function.Consumer;

import static com.intellij.compiler.artifacts.ArtifactsTestFixture.assertLayout;
import static com.intellij.compiler.artifacts.ArtifactsTestFixture.getFastUtilJar;
import static com.intellij.compiler.artifacts.ArtifactsTestFixtureKt.artifactsTestFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;

@TestApplication
public class ExtractArtifactActionTest {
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
    runWithEditor(myFixture.addArtifact(myFixture.root().file(myFixture.createFile("a.txt"))), false, editor -> {
      editor.assertDisabled();

      editor.selectNode("a.txt");
      editor.perform();
      editor.assertLayout("<root>\n" +
                          " artifact:a_txt");

      editor.applyChanges();
      assertLayout(ArtifactsTestUtil.findArtifact(myFixture.getProject(), "a_txt"), "<root>\n" +
                                                                                 " file:" + myFixture.getProjectBasePath() + "/a.txt");
    });
  }

  @Test
  public void testDisabledForJarFromLib() {
    final VirtualFile jar = getFastUtilJar();
    runWithEditor(myFixture.addArtifact(myFixture.root().lib(myFixture.addProjectLibrary(null, "dom", jar))), true, editor -> {
      editor.selectNode(jar.getName());
      editor.assertWillNotBePerformed();
    });
  }

  @Test
  public void testDirectoryFromIncludedArtifact() {
    final Artifact included = myFixture.addArtifact("included", myFixture.root().dir("dir").file(myFixture.createFile("a.txt")));
    runWithEditor(myFixture.addArtifact(myFixture.root()
                                          .artifact(included)
                                          .dir("dir")
                                            .file(myFixture.createFile("b.txt"))), true, editor -> {
      editor.selectNode("dir");
      editor.assertDisabled();

      editor.selectNode("dir/a.txt");
      editor.assertWillNotBePerformed();

      editor.selectNode("dir/b.txt");
      editor.perform();
      editor.assertLayout("""
                            <root>
                             artifact:included
                             dir/
                              artifact:b_txt""");
      editor.applyChanges();
      assertLayout(ArtifactsTestUtil.findArtifact(myFixture.getProject(), "b_txt"), "<root>\n" +
                                                                                 " file:" + myFixture.getProjectBasePath() + "/b.txt");
    });
  }

  private void runWithEditor(Artifact artifact, boolean showContent, Consumer<TestArtifactEditor> test) {
    TestArtifactEditor.run(myFixture, artifact, showContent, ExtractArtifactActionTest::createAction, test);
  }

  private static AnAction createAction(final ArtifactEditorEx artifactEditor) {
    return new ExtractArtifactAction(artifactEditor) {
      @Override
      protected IExtractArtifactDialog showDialog(LayoutTreeComponent treeComponent, final String initialName) {
        return new IExtractArtifactDialog() {
          @Override
          public String getArtifactName() {
            return initialName;
          }

          @Override
          public ArtifactType getArtifactType() {
            return PlainArtifactType.getInstance();
          }
        };
      }
    };
  }
}
