// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.compiler.artifacts.ui;

import com.intellij.compiler.artifacts.ArtifactsTestFixture;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.project.Project;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.packaging.impl.elements.ProductionModuleOutputElementType;
import com.intellij.packaging.impl.elements.ProductionModuleSourceElementType;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.compiler.artifacts.ArtifactsTestFixtureKt.artifactsTestFixture;
import static com.intellij.compiler.artifacts.ui.TestArtifactEditor.runAction;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;

@TestApplication
public class AddNewElementActionTest {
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
    addModule();
    TestArtifactEditor.run(myFixture, myFixture.addArtifact(myFixture.root()), false, editor -> {
      editor.getEditor().addNewPackagingElement(ProductionModuleOutputElementType.ELEMENT_TYPE);
      editor.assertLayout("<root>\n" +
                          " module:mod");
    });
  }

  @Test
  public void testAddToDirectory() {
    addModule();
    TestArtifactEditor.run(myFixture, myFixture.addArtifact(myFixture.root().dir("dir")), false, editor -> {
      editor.selectNode("dir");
      editor.getEditor().addNewPackagingElement(ProductionModuleOutputElementType.ELEMENT_TYPE);
      editor.assertLayout("""
                            <root>
                             dir/
                              module:mod""");
    });
  }

  @Test
  public void testAddSourcesToDirectory() {
    addModule();
    TestArtifactEditor.run(myFixture, myFixture.addArtifact(myFixture.root().dir("dir")), false, editor -> {
      editor.selectNode("dir");
      editor.getEditor().addNewPackagingElement(ProductionModuleSourceElementType.ELEMENT_TYPE);
      editor.assertLayout("""
                            <root>
                             dir/
                              module sources:mod""");
    });
  }

  @Test
  public void testAddToDirectoryInIncludedArtifact() {
    addModule();
    Artifact included = myFixture.addArtifact("included", myFixture.root().dir("dir"));
    TestArtifactEditor.run(myFixture, myFixture.addArtifact(myFixture.root().artifact(included)), true, editor -> {
      editor.selectNode("dir");
      editor.getEditor().addNewPackagingElement(ProductionModuleOutputElementType.ELEMENT_TYPE);
      editor.assertLayout("""
                            <root>
                             artifact:included
                             dir/
                              module:mod""");
    });
  }

  @Test
  public void testDoNotAddIntoIncludedArchive() {
    addModule();
    final Artifact included = myFixture.addArtifact("included", myFixture.root().archive("x.jar"));
    TestArtifactEditor.run(myFixture, myFixture.addArtifact(myFixture.root().artifact(included)), true, editor -> {
      editor.selectNode("x.jar");
      addNewElement(editor, ProductionModuleOutputElementType.ELEMENT_TYPE, true);
      editor.assertLayout("<root>\n" +
                          " artifact:included");
    });
  }

  private void addModule() {
    myFixture.addModule("mod", myFixture.createDir("src"));
  }

  private static void addNewElement(TestArtifactEditor editor, final ProductionModuleOutputElementType elementType,
                                    final boolean confirmationExpected) {
    runAction(() -> editor.getEditor().addNewPackagingElement(elementType), confirmationExpected);
  }
}
