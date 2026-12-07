// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.siyeh.ipp.functional;

import com.intellij.pom.java.JavaFeature;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.siyeh.IntentionPowerPackBundle;
import com.siyeh.ipp.IPPFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static com.siyeh.ipp.IPPFixtureKt.ippFixture;

@TestApplication
public class ExtractToMethodReferenceTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(JavaLightProjectDescriptors.JAVA_11);
  private final TestFixture<IPPFixture> ipp =
    ippFixture(projectFixture, "functional/extractToMethodReference", IntentionPowerPackBundle.message("extract.to.method.reference.intention.name"));

  @Test
  public void testUnusedParameterToConfirmSignature() {
    ipp.get().doTest();
  }

  @Test
  public void testOverloadedMethodSameName() {
    ipp.get().doTest();
  }

  @Test
  public void testSameSignatureMethodExists() {
    ipp.get().doTest();
  }

  @Test
  public void testUnableToCreateStatic() {
    ipp.get().doTest();
  }

  @Test
  public void testRequiredTypeParameter() {
    ipp.get().doTest();
  }

  @Test
  public void testFieldsUsedInsideLambda() {
    ipp.get().doTest();
  }

  @Test
  public void testConvertableToMethodReference() {
    ipp.get().assertIntentionNotAvailable();
  }

  @Test
  public void testNonDenotableParameterTypes() {
    ipp.get().assertIntentionNotAvailable();
  }

  @Test
  public void testEmptyCodeBlock() {
    ipp.get().doTest();
  }

  @Test
  public void testAnonymousClassArgument() {
    ipp.get().doTest();
  }

  @Test
  public void testUsedLocalVariables() {
    ipp.get().assertIntentionNotAvailable();
  }

  @Test
  public void testAnnotatedLambdaParameter() {
    ipp.get().doTest();
  }

  @Test
  public void testAnnotatedLambdaParameterType() {
    ipp.get().doTest();
  }

  @Test
  public void testAnnotatedLambdaParameterType2() {
    ipp.get().doTest();
  }

  @Test
  public void testAnnotatedLambdaParameterTypeWildcard() {
    ipp.get().doTest();
  }

  @Test
  public void testAnnotatedLambdaParameterVar() {
    ipp.get().doTest();
  }

  @Test
  public void testUnnamedParameter() {
    ipp.get().doTest();
  }

  @Test
  public void testLambdaInImplicitClass() {
    LightJavaCodeInsightTestFixture myFixture = ipp.get().getFixture();
    IdeaTestUtil.withLevel(myFixture.getModule(), JavaFeature.IMPLICIT_CLASSES.getStandardLevel(), ipp.get()::doTest);
  }

  @Test
  public void testStaticLambdaInImplicitClass() {
    LightJavaCodeInsightTestFixture myFixture = ipp.get().getFixture();
    IdeaTestUtil.withLevel(myFixture.getModule(), JavaFeature.IMPLICIT_CLASSES.getStandardLevel(), ipp.get()::assertIntentionNotAvailable);
  }
}

