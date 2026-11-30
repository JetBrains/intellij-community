package com.intellij.compiler.artifacts.ui;

import com.intellij.compiler.artifacts.ArtifactsTestFixture;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ui.configuration.artifacts.actions.InlineArtifactAction;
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
public class InlineArtifactActionTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<ArtifactsTestFixture> artifactsFixture = artifactsTestFixture(projectFixture);
  private ArtifactsTestFixture myFixture;
  private Artifact myIncluded;

  @BeforeEach
  void setUp() {
    myFixture = artifactsFixture.get();
    final Module module = myFixture.addModule("mod", null);
    myIncluded = myFixture.addArtifact("included", myFixture.root().module(module));
  }

  @Test
  public void testSimple() {
    runWithEditor(myFixture.addArtifact(myFixture.root().artifact(myIncluded)), editor -> {
      editor.selectNode("included");
      editor.perform();
      editor.assertLayout("<root>\n" +
                          " module:mod");
    });
  }

  @Test
  public void testDisabledForIncluded() {
    final Artifact a = myFixture.addArtifact("a", myFixture.root().artifact(myIncluded));
    runWithEditor(myFixture.addArtifact(myFixture.root().artifact(a)), editor -> {
      editor.showContent("a");
      editor.selectNode("included");
      editor.assertWillNotBePerformed();
    });
  }

  @Test
  public void testInlineIntoDirectory() {
    final Artifact a = myFixture.addArtifact("a", myFixture.root().dir("dir").file("a.txt"));
    runWithEditor(myFixture.addArtifact(myFixture.root()
                                          .artifact(a)
                                          .dir("dir").artifact(myIncluded)), editor -> {
      editor.selectNode("dir");
      editor.assertDisabled();

      editor.selectNode("dir/included");
      editor.perform();
      editor.assertLayout("""
                            <root>
                             artifact:a
                             dir/
                              module:mod""");
    });
  }

  private void runWithEditor(Artifact artifact, Consumer<TestArtifactEditor> test) {
    TestArtifactEditor.run(myFixture, artifact, false, artifactEditor -> new InlineArtifactAction(artifactEditor), test);
  }
}
