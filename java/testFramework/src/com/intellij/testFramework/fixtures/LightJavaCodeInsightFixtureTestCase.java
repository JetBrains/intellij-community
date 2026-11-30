// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.fixtures;

import com.intellij.lang.Language;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.LightProjectDescriptor;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.TestIndexingModeSupporter;
import com.intellij.testFramework.UsefulTestCase;
import com.intellij.testFramework.fixtures.impl.LightTempDirTestFixtureImpl;
import org.jetbrains.annotations.NotNull;

import java.io.File;

/**
 * A JUnit 3-compatible {@link UsefulTestCase} which is based around a {@link JavaCodeInsightTestFixture}.
 * <p>
 * This class is similar to {@link JavaCodeInsightFixtureTestCase}, but with some differences:
 * <ul>
 *   <li>Uses a lightweight project setup with {@link LightProjectDescriptor}
 *   (and provides many predefined descriptors for different Java versions)</li>
 *   <li>Creates a simpler in-memory project structure</li>
 *   <li>Faster to initialize and run but with some limitations</li>
 * </ul>
 *
 * <p>The {@code JAVA_*} fields are the descriptors of {@link JavaLightProjectDescriptors}.
 * Its documentation tells which mock JDK each descriptor has.
 *
 * @see IdeaTestUtil#getMockJdk(com.intellij.util.lang.JavaVersion) for mock JDK version mapping details
 * @see LightJavaCodeInsightFixtureTestCase4
 * @see LightJavaCodeInsightFixtureTestCase5
 */
@TestDataPath("$CONTENT_ROOT/testData")
public abstract class LightJavaCodeInsightFixtureTestCase extends UsefulTestCase implements TestIndexingModeSupporter {
  /**
   * The old name of {@link JavaLightProjectDescriptor}. The {@code JAVA_*} descriptors are instances of this class.
   */
  public static class ProjectDescriptor extends JavaLightProjectDescriptor {
    public ProjectDescriptor(@NotNull LanguageLevel languageLevel) {
      super(languageLevel);
    }

    public ProjectDescriptor(@NotNull LanguageLevel languageLevel, boolean withAnnotations) {
      super(languageLevel, withAnnotations);
    }
  }

  // The same instances as in JavaLightProjectDescriptors, so that the light project reuse sees equal descriptors.
  public static final @NotNull LightProjectDescriptor JAVA_1_4 = JavaLightProjectDescriptors.JAVA_1_4;
  public static final @NotNull LightProjectDescriptor JAVA_1_4_ANNOTATED = JavaLightProjectDescriptors.JAVA_1_4_ANNOTATED;
  public static final @NotNull LightProjectDescriptor JAVA_1_5 = JavaLightProjectDescriptors.JAVA_1_5;
  public static final @NotNull LightProjectDescriptor JAVA_1_6 = JavaLightProjectDescriptors.JAVA_1_6;
  public static final @NotNull LightProjectDescriptor JAVA_1_7 = JavaLightProjectDescriptors.JAVA_1_7;
  public static final @NotNull LightProjectDescriptor JAVA_1_7_ANNOTATED = JavaLightProjectDescriptors.JAVA_1_7_ANNOTATED;
  public static final @NotNull LightProjectDescriptor JAVA_8 = JavaLightProjectDescriptors.JAVA_8;
  public static final @NotNull LightProjectDescriptor JAVA_8_ANNOTATED = JavaLightProjectDescriptors.JAVA_8_ANNOTATED;
  public static final @NotNull LightProjectDescriptor JAVA_9 = JavaLightProjectDescriptors.JAVA_9;
  public static final @NotNull LightProjectDescriptor JAVA_9_ANNOTATED = JavaLightProjectDescriptors.JAVA_9_ANNOTATED;
  public static final @NotNull LightProjectDescriptor JAVA_11 = JavaLightProjectDescriptors.JAVA_11;
  public static final @NotNull LightProjectDescriptor JAVA_11_ANNOTATED = JavaLightProjectDescriptors.JAVA_11_ANNOTATED;
  public static final @NotNull LightProjectDescriptor JAVA_12 = JavaLightProjectDescriptors.JAVA_12;
  public static final @NotNull LightProjectDescriptor JAVA_13 = JavaLightProjectDescriptors.JAVA_13;
  public static final @NotNull LightProjectDescriptor JAVA_14 = JavaLightProjectDescriptors.JAVA_14;
  public static final @NotNull LightProjectDescriptor JAVA_15 = JavaLightProjectDescriptors.JAVA_15;
  public static final @NotNull LightProjectDescriptor JAVA_16 = JavaLightProjectDescriptors.JAVA_16;
  public static final @NotNull LightProjectDescriptor JAVA_17 = JavaLightProjectDescriptors.JAVA_17;
  public static final @NotNull LightProjectDescriptor JAVA_17_ANNOTATED = JavaLightProjectDescriptors.JAVA_17_ANNOTATED;
  public static final @NotNull LightProjectDescriptor JAVA_18 = JavaLightProjectDescriptors.JAVA_18;
  public static final @NotNull LightProjectDescriptor JAVA_19 = JavaLightProjectDescriptors.JAVA_19;
  public static final @NotNull LightProjectDescriptor JAVA_20 = JavaLightProjectDescriptors.JAVA_20;
  public static final @NotNull LightProjectDescriptor JAVA_21 = JavaLightProjectDescriptors.JAVA_21;
  public static final @NotNull LightProjectDescriptor JAVA_21_ANNOTATED = JavaLightProjectDescriptors.JAVA_21_ANNOTATED;
  public static final @NotNull LightProjectDescriptor JAVA_22 = JavaLightProjectDescriptors.JAVA_22;
  public static final @NotNull LightProjectDescriptor JAVA_23 = JavaLightProjectDescriptors.JAVA_23;
  public static final @NotNull LightProjectDescriptor JAVA_24 = JavaLightProjectDescriptors.JAVA_24;
  public static final @NotNull LightProjectDescriptor JAVA_25 = JavaLightProjectDescriptors.JAVA_25;
  public static final @NotNull LightProjectDescriptor JAVA_26 = JavaLightProjectDescriptors.JAVA_26;
  public static final @NotNull LightProjectDescriptor JAVA_27 = JavaLightProjectDescriptors.JAVA_27;
  public static final @NotNull LightProjectDescriptor JAVA_X = JavaLightProjectDescriptors.JAVA_X;
  /**
   * The highest language level with the mock JDK 1.7. See {@link JavaLightProjectDescriptors#JAVA_LATEST}.
   */
  public static final @NotNull LightProjectDescriptor JAVA_LATEST = JavaLightProjectDescriptors.JAVA_LATEST;
  public static final @NotNull LightProjectDescriptor JAVA_LATEST_WITH_LATEST_JDK = JavaLightProjectDescriptors.JAVA_LATEST_WITH_LATEST_JDK;

  protected JavaCodeInsightTestFixture myFixture;

  private @NotNull IndexingMode myIndexingMode = IndexingMode.SMART;

  @Override
  protected void setUp() throws Exception {
    super.setUp();

    IdeaTestFixtureFactory factory = IdeaTestFixtureFactory.getFixtureFactory();
    TestFixtureBuilder<IdeaProjectTestFixture> fixtureBuilder = factory.createLightFixtureBuilder(getProjectDescriptor(), getTestName(false));
    IdeaProjectTestFixture fixture = fixtureBuilder.getFixture();
    myFixture = JavaTestFixtureFactory.getFixtureFactory().createCodeInsightFixture(fixture, getTempDirFixture());
    myFixture = JavaIndexingModeCodeInsightTestFixture.Companion.wrapFixture(myFixture, getIndexingMode());

    myFixture.setTestDataPath(getTestDataPath());
    myFixture.setUp();

    IdeaTestUtil.setProjectLanguageLevel(getProject(), LanguageLevel.JDK_1_6);
  }

  protected @NotNull TempDirTestFixture getTempDirFixture() {
    IdeaTestExecutionPolicy policy = IdeaTestExecutionPolicy.current();
    return policy != null
           ? policy.createTempDirTestFixture()
           : new LightTempDirTestFixtureImpl(true);
  }

  @Override
  protected void tearDown() throws Exception {
    try {
      if (myFixture != null) {
        myFixture.tearDown();
      }
    }
    catch (Throwable e) {
      addSuppressedException(e);
    }
    finally {
      myFixture = null;
      super.tearDown();
    }
  }

  /**
   * Returns a relative path to the test data.
   */
  protected String getBasePath() {
    return "";
  }

  protected @NotNull LightProjectDescriptor getProjectDescriptor() {
    return JAVA_LATEST;
  }

  /**
   * Return an absolute path to the test data. Not intended to be overridden.
   *
   * @see #getBasePath()
   */
  protected String getTestDataPath() {
    String communityPath = PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/');
    String path = communityPath + getBasePath();
    return new File(path).exists() ? path : communityPath + "/../" + getBasePath();
  }

  protected Project getProject() {
    return myFixture.getProject();
  }

  protected PsiFile getFile() { return myFixture.getFile(); }

  protected Editor getEditor() { return myFixture.getEditor(); }

  protected Module getModule() {
    return myFixture.getModule();
  }

  protected PsiManager getPsiManager() {
    return PsiManager.getInstance(getProject());
  }

  public PsiElementFactory getElementFactory() {
    return JavaPsiFacade.getElementFactory(getProject());
  }

  protected PsiFile createLightFile(FileType fileType, String text) {
    return PsiFileFactory.getInstance(getProject()).createFileFromText("a." + fileType.getDefaultExtension(), fileType, text);
  }

  public PsiFile createLightFile(String fileName, Language language, String text) {
    return PsiFileFactory.getInstance(getProject()).createFileFromText(fileName, language, text, false, true);
  }

  @Override
  public void setIndexingMode(@NotNull IndexingMode mode) {
    myIndexingMode = mode;
  }

  @Override
  public @NotNull IndexingMode getIndexingMode() {
    return myIndexingMode;
  }

  protected void configureByJavaText(@NotNull String fileName,
                                     @NotNull @org.intellij.lang.annotations.Language("Java") String text) {
    myFixture.configureByText(fileName, text);
  }
}
