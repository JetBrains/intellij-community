// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.codeInspection.tests.java;

import com.intellij.JavaTestUtil;
import com.intellij.codeInspection.blockingCallsDetection.BlockingMethodInNonBlockingContextInspection;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.JavaModuleExternalPaths;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.psi.codeStyle.JavaCodeStyleSettings;
import com.intellij.testFramework.builders.JavaModuleFixtureBuilder;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.codeInspection.blockingCallsDetection.BlockingMethodInNonBlockingContextInspection.DEFAULT_BLOCKING_ANNOTATIONS;
import static com.intellij.codeInspection.blockingCallsDetection.BlockingMethodInNonBlockingContextInspection.DEFAULT_NONBLOCKING_ANNOTATIONS;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaProjectBuilderCodeInsightFixture;

@TestApplication
public class JavaBlockingMethodInNonBlockingContextInspectionTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture = javaProjectBuilderCodeInsightFixture(
    JavaTestUtil.getJavaTestDataPath() + "/codeInspection/blockingCallsDetection",
    (projectBuilder, fixture) -> {
      final JavaModuleFixtureBuilder builder = projectBuilder.addModule(JavaModuleFixtureBuilder.class);
      builder.setMockJdkLevel(JavaModuleFixtureBuilder.MockJdkLevel.jdk15);
    });

  @BeforeEach
  void setUp() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    Module module = myFixture.getModule();
    ModuleRootModificationUtil.updateModel(module, model -> {
      String contentUrl = VfsUtilCore.pathToUrl(myFixture.getTempDirPath());
      model.addContentEntry(contentUrl).addSourceFolder(contentUrl, false);
      final JavaModuleExternalPaths extension = model.getModuleExtension(JavaModuleExternalPaths.class);
      extension.setExternalAnnotationUrls(new String[]{VfsUtilCore.pathToUrl(myFixture.getTempDirPath())});
    });

    Project project = myFixture.getProject();

    JavaCodeStyleSettings.getInstance(project).USE_EXTERNAL_ANNOTATIONS = true;

    BlockingMethodInNonBlockingContextInspection myInspection = new BlockingMethodInNonBlockingContextInspection();
    myInspection.myBlockingAnnotations = DEFAULT_BLOCKING_ANNOTATIONS;
    myInspection.myNonBlockingAnnotations = DEFAULT_NONBLOCKING_ANNOTATIONS;
    myFixture.enableInspections(myInspection);
  }

  @Test
  public void testSimpleAnnotationDetection() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFiles("TestSimpleAnnotationsDetection.java", "Blocking.java", "NonBlocking.java");
    myFixture.testHighlighting(true, false, true, "TestSimpleAnnotationsDetection.java");
  }

  @Test
  public void testClassAnnotationDetection() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFiles("TestClassAnnotationsDetection.java", "Blocking.java", "NonBlocking.java");
    myFixture.testHighlighting(true, false, true, "TestClassAnnotationsDetection.java");
  }

  @Test
  public void testExternalBlockingAnnotationDetection() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFiles("TestExternalAnnotationsDetection.java", "Blocking.java", "NonBlocking.java", "annotations.xml");
    myFixture.testHighlighting(true, false, true, "TestExternalAnnotationsDetection.java");
  }

  @Test
  public void testThrowsTypeDetection() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFiles("TestThrowsTypeDetection.java", "Blocking.java", "NonBlocking.java");
    myFixture.testHighlighting(true, false, true, "TestThrowsTypeDetection.java");
  }

  @Test
  public void testBlockingConstructor() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFiles("TestBlockingConstructor.java", "Blocking.java", "NonBlocking.java");
    myFixture.testHighlighting(true, false, true, "TestBlockingConstructor.java");
  }
}
