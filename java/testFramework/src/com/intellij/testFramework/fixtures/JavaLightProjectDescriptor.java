// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.fixtures;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.LanguageLevelModuleExtension;
import com.intellij.openapi.roots.ModifiableRootModel;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.java.AcceptedLanguageLevelsSettings;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.util.lang.JavaVersion;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.TestOnly;

/**
 * The descriptor of a light Java module with a language level and a mock JDK.
 * <p>
 * {@link JavaLightProjectDescriptors} holds the shared instances.
 * A light test reuses its project only for an equal descriptor, and this class has the identity {@code equals()}.
 * Thus, keep each new instance in a {@code static final} field.
 */
@SuppressWarnings("LightProjectDescriptorEqualsHashCode")
public class JavaLightProjectDescriptor extends DefaultLightProjectDescriptor {
  protected final LanguageLevel myLanguageLevel;
  private final boolean myWithAnnotations;

  public JavaLightProjectDescriptor(@NotNull LanguageLevel languageLevel) {
    this(languageLevel, false);
  }

  public JavaLightProjectDescriptor(@NotNull LanguageLevel languageLevel, boolean withAnnotations) {
    myLanguageLevel = languageLevel;
    myWithAnnotations = withAnnotations;
  }

  /**
   * Returns the language level of the module.
   */
  public @NotNull LanguageLevel getLanguageLevel() {
    return myLanguageLevel;
  }

  @Override
  public void setUpProject(@NotNull Project project, @NotNull SetupHandler handler) throws Exception {
    if (myLanguageLevel.isPreview() || myLanguageLevel == LanguageLevel.JDK_X) {
      AcceptedLanguageLevelsSettings.allowLevel(project, myLanguageLevel);
    }
    super.setUpProject(project, handler);
  }

  @TestOnly
  @ApiStatus.Internal
  @Override
  public void setUpExistingModule(@NotNull Module module, @NotNull VirtualFile sourceRoot) {
    checkCanSetUpExistingModule(JavaLightProjectDescriptor.class);
    if (myLanguageLevel.isPreview() || myLanguageLevel == LanguageLevel.JDK_X) {
      AcceptedLanguageLevelsSettings.allowLevel(module.getProject(), myLanguageLevel);
    }
    createContentEntry(module, sourceRoot);
  }

  /**
   * Returns the Java version of the mock JDK of the module. By default, it is the version of the language level.
   * {@link IdeaTestUtil#getMockJdk(JavaVersion)} maps the version to a mock JDK.
   */
  public @NotNull JavaVersion getMockJdkVersion() {
    return myLanguageLevel.toJavaVersion();
  }

  @Override
  public Sdk getSdk() {
    Sdk jdk = IdeaTestUtil.getMockJdk(getMockJdkVersion());
    return myWithAnnotations ? PsiTestUtil.addJdkAnnotations(jdk) : jdk;
  }

  /**
   * Calculate the name of SDK without instantiation
   */
  public @NotNull String getSdkName() {
    return IdeaTestUtil.getMockJdkName(myLanguageLevel.toJavaVersion());
  }

  @Override
  public void configureModule(@NotNull Module module, @NotNull ModifiableRootModel model, @NotNull ContentEntry contentEntry) {
    model.getModuleExtension(LanguageLevelModuleExtension.class).setLanguageLevel(myLanguageLevel);
    MavenDependencyUtil.addFromMaven(model, getJetBrainsAnnotationsCoordinates());
  }

  /**
   * Returns the Maven coordinates of the JetBrains annotations of the module.
   * From Java 8, they are the annotations with type use. Below Java 8, they are the annotations for Java 5.
   */
  public @NotNull String getJetBrainsAnnotationsCoordinates() {
    return myLanguageLevel.isAtLeast(LanguageLevel.JDK_1_8) ? JETBRAINS_ANNOTATIONS_COORDINATES_JAVA_8 : JETBRAINS_ANNOTATIONS_COORDINATES;
  }
}
