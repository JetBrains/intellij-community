package com.intellij.compiler.artifacts.ui;

import com.intellij.compiler.artifacts.ArtifactsTestFixture;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ui.configuration.artifacts.ArtifactEditorEx;
import com.intellij.openapi.roots.ui.configuration.artifacts.actions.MovePackagingElementAction;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.function.Consumer;

import static com.intellij.compiler.artifacts.ArtifactsTestFixtureKt.artifactsTestFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;

@TestApplication
public class MoveElementActionTest {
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
    runWithEditor(myFixture.addArtifact(myFixture.root()
                                          .dir("a").end()
                                          .dir("b")), false, editor -> {
      editor.assertDisabled();

      editor.selectNode("b");
      editor.assertDisabled();

      editor.selectNode("a");
      editor.perform();
      editor.assertLayout("""
                            <root>
                             b/
                             a/""");
    });
  }

  @Test
  public void testMoveIncludedArtifact() {
    final Artifact included = myFixture.addArtifact("included", myFixture.root().file(myFixture.createFile("a.txt")));
    runWithEditor(myFixture.addArtifact(myFixture.root().artifact(included).dir("b")), false, editor -> {
      editor.selectNode("b");
      editor.assertDisabled();

      editor.selectNode("included");
      editor.perform();
      editor.assertLayout("""
                            <root>
                             b/
                             artifact:included""");
    });
  }

  @Test
  public void testDoNotMoveInIncludedArtifact() {
    final Artifact included =
      myFixture.addArtifact("included", myFixture.root().file(myFixture.createFile("a.txt")).file(myFixture.createFile("b.txt")));
    runWithEditor(myFixture.addArtifact(myFixture.root().artifact(included)), true, editor -> {
      editor.selectNode("a.txt");
      editor.assertDisabled();
    });
  }

  @Test
  public void testDoNotMixWithElementsFromIncludedArtifact() {
    final Artifact included = myFixture.addArtifact("included", myFixture.root().dir("dir").file(myFixture.createFile("a.txt")));
    runWithEditor(myFixture.addArtifact(myFixture.root()
                                          .dir("dir")
                                            .file(myFixture.createFile("a.txt"))
                                            .file(myFixture.createFile("b.txt"))
                                            .end()
                                          .artifact(included)), true, editor -> {
      editor.selectNode("dir");
      editor.assertDisabled();
      editor.selectNode("dir/a.txt");
      editor.assertDisabled();
      editor.selectNode("dir/b.txt");
      editor.assertDisabled();
    });
  }

  private void runWithEditor(Artifact artifact, boolean showContent, Consumer<TestArtifactEditor> test) {
    TestArtifactEditor.run(myFixture, artifact, showContent, MoveElementActionTest::createAction, test);
  }

  private static AnAction createAction(ArtifactEditorEx artifactEditor) {
    return new MovePackagingElementAction(artifactEditor.getLayoutTreeComponent(), "", "", null, 1);
  }
}
