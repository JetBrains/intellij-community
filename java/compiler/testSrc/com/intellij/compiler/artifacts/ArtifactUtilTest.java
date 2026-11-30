// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.compiler.artifacts;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.packaging.elements.CompositePackagingElement;
import com.intellij.packaging.elements.PackagingElement;
import com.intellij.packaging.impl.artifacts.ArtifactUtil;
import com.intellij.packaging.impl.artifacts.PackagingElementPath;
import com.intellij.packaging.impl.artifacts.PackagingElementProcessor;
import com.intellij.packaging.impl.artifacts.ParentElementProcessor;
import com.intellij.packaging.impl.artifacts.PlainArtifactType;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.compiler.artifacts.ArtifactsTestFixture.assertLayout;
import static com.intellij.compiler.artifacts.ArtifactsTestFixtureKt.artifactsTestFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class ArtifactUtilTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<ArtifactsTestFixture> artifactsFixture = artifactsTestFixture(projectFixture);
  private ArtifactsTestFixture myFixture;

  @BeforeEach
  void setUpFixture() {
    myFixture = artifactsFixture.get();
  }

  @Test
  public void testProcessElementsWithRelativePath() {
    final Artifact a = myFixture.addArtifact(myFixture.root().dir("lib").file(myFixture.createFile("a.txt")));
    final ElementToStringCollector processor = new ElementToStringCollector(true);
    ArtifactUtil.processElementsByRelativePath(a.getRootElement(), "lib/a.txt", myFixture.getContext(), PlainArtifactType.getInstance(),
                                               PackagingElementPath.EMPTY, processor);
    assertEquals("/lib/file:" + myFixture.getProjectBasePath() + "/a.txt\n", processor.getOutput());
  }

  @Test
  public void testProcessDirectory() {
    final ElementToStringCollector processor = new ElementToStringCollector();
    final Artifact a = myFixture.addArtifact(myFixture.root().dir("lib").file(myFixture.createFile("x.jar")));
    processDirectoryChildren(a.getRootElement(), "lib/", processor);
    assertEquals("file:" + myFixture.getProjectBasePath() + "/x.jar\n", processor.getOutput());

    final Artifact b = myFixture.addArtifact(myFixture.root().artifact(a).dir("lib").file(myFixture.createFile("y.jar")));
    processDirectoryChildren(b.getRootElement(), "lib", processor);
    assertEquals("file:" + myFixture.getProjectBasePath() + "/x.jar\n" +
                 "file:" + myFixture.getProjectBasePath() + "/y.jar\n", processor.getOutput());
  }

  @Test
  public void testProcessParents() {
    final Artifact exploded = myFixture.addArtifact("exploded:", myFixture.root());
    final Artifact war = myFixture.addArtifact("war", PlainArtifactType.getInstance(),
                                    myFixture.archive("web.war")
                                        .dir("dir")
                                           .artifact(exploded)
                                        .build());
    myFixture.addArtifact("ear", PlainArtifactType.getInstance(),
                myFixture.archive("ear.ear")
                    .artifact(war)
                    .build());
    final MyParentElementProcessor processor = new MyParentElementProcessor();

    ReadAction.runBlocking(() -> ArtifactUtil.processParents(exploded, myFixture.getContext(), processor, 2));
    assertEquals("""
                   war:dir
                   war:web.war/dir
                   ear:ear.ear/web.war/dir
                   """, processor.getLog());

    ReadAction.runBlocking(() -> ArtifactUtil.processParents(exploded, myFixture.getContext(), processor, 1));
    assertEquals("""
                   war:dir
                   war:web.war/dir
                   """, processor.getLog());

    ReadAction.runBlocking(() -> ArtifactUtil.processParents(exploded, myFixture.getContext(), processor, 0));
    assertEquals("war:dir\n", processor.getLog());

    ReadAction.runBlocking(() -> ArtifactUtil.processParents(war, myFixture.getContext(), processor, 2));
    assertEquals("""
                   war:web.war
                   ear:ear.ear/web.war
                   """, processor.getLog());

  }

  @Test
  public void testGetArtifactsContainingModuleOutput() {
    Module m = myFixture.addModule("m", null);
    Artifact a = myFixture.addArtifact("a", myFixture.root().dir("d").module(m));
    Artifact b = myFixture.addArtifact("b", myFixture.root().artifact(a));
    myFixture.addArtifact("c", myFixture.root().file(myFixture.createFile("x.txt")));
    assertThat(ReadAction.computeBlocking(() -> ArtifactUtil.getArtifactsContainingModuleOutput(m))).containsExactlyInAnyOrder(a, b);
  }

  @Test
  public void testCopyElement() {
    VirtualFile file = myFixture.createFile("a.txt");
    final Artifact a = myFixture.addArtifact(myFixture.root().dir("lib").file(file));
    CompositePackagingElement<?> copy = ArtifactUtil.copyFromRoot(a.getRootElement(), myFixture.getProject());
    assertLayout(copy, "<root>\n" +
                       " lib/\n" +
                       "  file:" + file.getPath() + "\n");
  }

  private void processDirectoryChildren(final CompositePackagingElement<?> rootElement, final String relativePath, ElementToStringCollector processor) {
    ArtifactUtil.processDirectoryChildren(rootElement, PackagingElementPath.EMPTY, relativePath, myFixture.getContext(), PlainArtifactType.getInstance(), processor);
  }

  private static final class ElementToStringCollector extends PackagingElementProcessor<PackagingElement<?>> {
    private final StringBuilder myBuilder = new StringBuilder();
    private final boolean myAddParentPaths;

    private ElementToStringCollector() {
      myAddParentPaths = false;
    }

    private ElementToStringCollector(boolean addParentPaths) {
      myAddParentPaths = addParentPaths;
    }

    @Override
    public boolean process(@NotNull PackagingElement<?> element, @NotNull PackagingElementPath path) {
      if (myAddParentPaths) {
        myBuilder.append(path.getPathString()).append("/");
      }
      myBuilder.append(element.toString()).append("\n");
      return true;
    }

    public String getOutput() {
      final String output = myBuilder.toString();
      myBuilder.setLength(0);
      return output;
    }
  }


  private static class MyParentElementProcessor extends ParentElementProcessor {
    private final StringBuilder myLog = new StringBuilder();

    @Override
    public boolean process(@NotNull CompositePackagingElement<?> element, @NotNull List<? extends Pair<Artifact, CompositePackagingElement<?>>> parents, @NotNull Artifact artifact) {
      myLog.append(artifact.getName()).append(":").append(element.getName());
      for (Pair<Artifact, CompositePackagingElement<?>> parent : parents) {
        myLog.append("/").append(parent.getSecond().getName());
      }
      myLog.append("\n");
      return true;
    }

    public String getLog() {
      final String output = myLog.toString();
      myLog.setLength(0);
      return output;
    }
  }
}
