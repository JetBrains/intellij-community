// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.inspection;

import com.intellij.openapi.application.ApplicationInfo;
import com.intellij.openapi.util.BuildNumber;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.siyeh.ig.LightJavaInspectionFixture;
import de.plushnikov.intellij.plugin.LombokTestUtil;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static de.plushnikov.intellij.plugin.LombokTestUtil.lombokInspectionFixture;

@TestApplication
public class BuilderInspectionTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(LombokTestUtil.LOMBOK_JAVA21_DESCRIPTOR);
  private final TestFixture<LightJavaInspectionFixture> inspectionFixture =
    lombokInspectionFixture(projectFixture, () -> new LombokInspection(), "/inspection/builder");

  @Test
  public void testBuilderDefaultValue() {
    final BuildNumber buildNumber = ApplicationInfo.getInstance().getBuild();
    if (193 <= buildNumber.getBaselineVersion()) {
      inspectionFixture.get().doNamedTest(inspectionFixture.get().getTestName(false) + "193");
    } else {
      inspectionFixture.get().doTest();
    }
  }

  @Test
  public void testBuilderInvalidIdentifier() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testBuilderRightType() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testBuilderDefaultsWarnings() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testBuilderInvalidUse() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testBuilderObtainVia() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testBuilderConstructorAnnotations() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testBuilderSingularInvalidOnArray() {
    inspectionFixture.get().doTest();
  }
}
