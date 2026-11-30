// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.fixtures;

import com.intellij.pom.java.LanguageLevel;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.LightProjectDescriptor;
import com.intellij.util.lang.JavaVersion;
import org.jetbrains.annotations.NotNull;

/**
 * The shared descriptors of a light Java module for each Java version.
 * <p>
 * Each descriptor is a {@link JavaLightProjectDescriptor}.
 * A light test reuses its project only for the same descriptor instance, so use these fields and do not create copies.
 * The {@code JAVA_*} fields of {@link LightJavaCodeInsightFixtureTestCase} are the same instances.
 * This class has no JUnit 3 or JUnit 4 type, so a JUnit 5 test can use it without JUnit 4 on the classpath.
 *
 * <h3>Mock JDK of the descriptors</h3>
 * <table border="1">
 *   <caption>Project descriptors with the mock JDK versions</caption>
 *   <tr><th>Descriptor</th><th>Language Level</th><th>Mock JDK</th><th>java.nio.file.*</th></tr>
 *   <tr><td>{@link #JAVA_1_7}</td><td>JDK_1_7</td><td>1.7</td><td>No</td></tr>
 *   <tr><td>{@link #JAVA_8}</td><td>JDK_1_8</td><td>1.8</td><td>No</td></tr>
 *   <tr><td>{@link #JAVA_11}</td><td>JDK_11</td><td>11</td><td>Yes</td></tr>
 *   <tr><td>{@link #JAVA_17}</td><td>JDK_17</td><td>11 (mapped)</td><td>Yes</td></tr>
 *   <tr><td>{@link #JAVA_21}</td><td>JDK_21</td><td>21</td><td>Yes</td></tr>
 *   <tr><td>{@link #JAVA_LATEST}</td><td>HIGHEST</td><td><b>1.7!</b></td><td>No</td></tr>
 *   <tr><td>{@link #JAVA_LATEST_WITH_LATEST_JDK}</td><td>HIGHEST</td><td>matches level</td><td>Yes</td></tr>
 * </table>
 *
 * <p><b>Warning:</b> {@link #JAVA_LATEST} uses Mock JDK 1.7 despite having the highest
 * language level. If you need modern JDK classes like {@code java.nio.file.Path},
 * use {@link #JAVA_LATEST_WITH_LATEST_JDK} or {@link #JAVA_11} instead.
 *
 * <p>The {@code _ANNOTATED} variants (e.g., {@link #JAVA_11_ANNOTATED}) include JDK annotations
 * for nullability and other contracts.
 *
 * @see IdeaTestUtil#getMockJdk(JavaVersion) for mock JDK version mapping details
 * @see LightJavaCodeInsightFixtureTestCase
 */
public final class JavaLightProjectDescriptors {
  // The instances are of the old nested type, so that a cast of an old JAVA_* field to it still works.
  public static final @NotNull LightProjectDescriptor JAVA_1_4 = descriptor(LanguageLevel.JDK_1_4, false);
  public static final @NotNull LightProjectDescriptor JAVA_1_4_ANNOTATED = descriptor(LanguageLevel.JDK_1_4, true);
  public static final @NotNull LightProjectDescriptor JAVA_1_5 = descriptor(LanguageLevel.JDK_1_5, false);
  public static final @NotNull LightProjectDescriptor JAVA_1_6 = descriptor(LanguageLevel.JDK_1_6, false);
  public static final @NotNull LightProjectDescriptor JAVA_1_7 = descriptor(LanguageLevel.JDK_1_7, false);
  public static final @NotNull LightProjectDescriptor JAVA_1_7_ANNOTATED = descriptor(LanguageLevel.JDK_1_7, true);
  public static final @NotNull LightProjectDescriptor JAVA_8 = descriptor(LanguageLevel.JDK_1_8, false);
  public static final @NotNull LightProjectDescriptor JAVA_8_ANNOTATED = descriptor(LanguageLevel.JDK_1_8, true);
  public static final @NotNull LightProjectDescriptor JAVA_9 = descriptor(LanguageLevel.JDK_1_9, false);
  public static final @NotNull LightProjectDescriptor JAVA_9_ANNOTATED = descriptor(LanguageLevel.JDK_1_9, true);
  /**
   * Project descriptor with Java 11 language level and Mock JDK 11.
   * <p>Use this when your test needs {@code java.nio.file.*} classes
   * ({@code Path}, {@code Paths}, {@code Files}). Mock JDKs 1.7 and 1.8 do NOT contain these classes.
   */
  public static final @NotNull LightProjectDescriptor JAVA_11 = descriptor(LanguageLevel.JDK_11, false);
  /** Project descriptor with Java 11 and JDK annotations for nullability contracts. */
  public static final @NotNull LightProjectDescriptor JAVA_11_ANNOTATED = descriptor(LanguageLevel.JDK_11, true);
  public static final @NotNull LightProjectDescriptor JAVA_12 = descriptor(LanguageLevel.JDK_12, false);
  public static final @NotNull LightProjectDescriptor JAVA_13 = descriptor(LanguageLevel.JDK_13, false);
  public static final @NotNull LightProjectDescriptor JAVA_14 = descriptor(LanguageLevel.JDK_14, false);
  public static final @NotNull LightProjectDescriptor JAVA_15 = descriptor(LanguageLevel.JDK_15, false);
  public static final @NotNull LightProjectDescriptor JAVA_16 = descriptor(LanguageLevel.JDK_16, false);
  public static final @NotNull LightProjectDescriptor JAVA_17 = descriptor(LanguageLevel.JDK_17, false);
  public static final @NotNull LightProjectDescriptor JAVA_17_ANNOTATED = descriptor(LanguageLevel.JDK_17, true);
  public static final @NotNull LightProjectDescriptor JAVA_18 = descriptor(LanguageLevel.JDK_18, false);
  public static final @NotNull LightProjectDescriptor JAVA_19 = descriptor(LanguageLevel.JDK_19, false);
  public static final @NotNull LightProjectDescriptor JAVA_20 = descriptor(LanguageLevel.JDK_20, false);
  public static final @NotNull LightProjectDescriptor JAVA_21 = descriptor(LanguageLevel.JDK_21_PREVIEW, false);
  public static final @NotNull LightProjectDescriptor JAVA_21_ANNOTATED = descriptor(LanguageLevel.JDK_21_PREVIEW, true);
  public static final @NotNull LightProjectDescriptor JAVA_22 = descriptor(LanguageLevel.JDK_22_PREVIEW, false);
  public static final @NotNull LightProjectDescriptor JAVA_23 = descriptor(LanguageLevel.JDK_23_PREVIEW, false);
  public static final @NotNull LightProjectDescriptor JAVA_24 = descriptor(LanguageLevel.JDK_24, false);
  public static final @NotNull LightProjectDescriptor JAVA_25 = descriptor(LanguageLevel.JDK_25, false);
  public static final @NotNull LightProjectDescriptor JAVA_26 = descriptor(LanguageLevel.JDK_26_PREVIEW, false);
  public static final @NotNull LightProjectDescriptor JAVA_27 = descriptor(LanguageLevel.JDK_27_PREVIEW, false);
  public static final @NotNull LightProjectDescriptor JAVA_X = descriptor(LanguageLevel.JDK_X, false);

  /**
   * Project descriptor with highest language level but <b>Mock JDK 1.7 (Java 7)</b>.
   * <p><b>Warning:</b> Despite the name, this uses Java 7 mock JDK which does NOT
   * contain {@code java.nio.file.*} classes ({@code Path}, {@code Paths}, {@code Files}).
   * If you need those classes, use {@link #JAVA_LATEST_WITH_LATEST_JDK} or {@link #JAVA_11} instead.
   *
   * @see #JAVA_LATEST_WITH_LATEST_JDK for descriptor with matching mock JDK
   * @see #JAVA_11 for tests needing java.nio.file.* classes
   */
  public static final @NotNull LightProjectDescriptor JAVA_LATEST =
    new LightJavaCodeInsightFixtureTestCase.ProjectDescriptor(LanguageLevel.HIGHEST) {
      @Override
      public @NotNull JavaVersion getMockJdkVersion() {
        return JavaVersion.compose(7);
      }
    };

  /**
   * Project descriptor with highest language level AND matching mock JDK.
   * <p>Unlike {@link #JAVA_LATEST}, this descriptor uses a mock JDK that matches
   * the language level, so {@code java.nio.file.*} classes ({@code Path}, {@code Paths}, {@code Files})
   * are available.
   */
  public static final @NotNull LightProjectDescriptor JAVA_LATEST_WITH_LATEST_JDK = descriptor(LanguageLevel.HIGHEST, false);

  private JavaLightProjectDescriptors() {
  }

  private static @NotNull LightProjectDescriptor descriptor(@NotNull LanguageLevel languageLevel, boolean withAnnotations) {
    return new LightJavaCodeInsightFixtureTestCase.ProjectDescriptor(languageLevel, withAnnotations);
  }
}
