// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.ext.spock;

import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.actions.ConfigurationContext;
import com.intellij.groovy.testFramework.BaseTest;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.util.Disposer;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiMethod;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.groovy.lang.psi.GroovyFile;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.GrTypeDefinition;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
public class SpockRunConfigurationTest implements BaseTest {
  private static final TestFixture<LightJavaProject> project = lightJavaProjectFixture(SpockTestUtil.SPOCK_PROJECT);
  private final TestFixture<LightJavaCodeInsightTestFixture> groovy = lightJavaCodeInsightFixture(project);

  @Override
  public @NotNull JavaCodeInsightTestFixture getFixture() {
    return groovy.get();
  }

  @Test
  public void testClassConfigurationIsNotFoundForFeatureMethod(@TestDisposable Disposable disposable) {
    GrTypeDefinition spec = configureSpec();
    RunnerAndConfigurationSettings settings = createConfiguration(spec);
    assertEquals("FooSpec", settings.getName());
    addConfiguration(settings, disposable);
    assertNull(findExistingConfiguration(findMethod(spec, "foo test")));
  }

  @Test
  public void testClassConfigurationIsFoundForHelperMethod(@TestDisposable Disposable disposable) {
    GrTypeDefinition spec = configureSpec();
    RunnerAndConfigurationSettings settings = createConfiguration(spec);
    addConfiguration(settings, disposable);
    assertEquals(settings, findExistingConfiguration(findMethod(spec, "helper")));
  }

  @Test
  public void testFeatureMethodConfigurationIsFoundForSameFeatureMethod(@TestDisposable Disposable disposable) {
    GrTypeDefinition spec = configureSpec();
    PsiMethod featureMethod = findMethod(spec, "foo test");
    RunnerAndConfigurationSettings settings = createConfiguration(featureMethod);
    assertEquals("FooSpec.foo test", settings.getName());
    addConfiguration(settings, disposable);
    assertEquals(settings, findExistingConfiguration(featureMethod));
  }

  private GrTypeDefinition configureSpec() {
    GroovyFile file = configureByText("""
      class FooSpec extends spock.lang.Specification {
        def cleanup() {}
        def helper() {}
        def "foo test"() {
          expect:
          1 == 1
        }
      }
      """);
    return ReadAction.computeBlocking(() -> file.getTypeDefinitions()[0]);
  }

  private static PsiMethod findMethod(GrTypeDefinition spec, String name) {
    return ReadAction.computeBlocking(() -> spec.findMethodsByName(name, false)[0]);
  }

  private static RunnerAndConfigurationSettings createConfiguration(PsiElement element) {
    RunnerAndConfigurationSettings settings = ReadAction.computeBlocking(() -> new ConfigurationContext(element).getConfiguration());
    assertNotNull(settings);
    return settings;
  }

  private void addConfiguration(RunnerAndConfigurationSettings settings, Disposable disposable) {
    RunManager runManager = RunManager.getInstance(getProject());
    runManager.addConfiguration(settings);
    Disposer.register(disposable, () -> runManager.removeConfiguration(settings));
  }

  private static RunnerAndConfigurationSettings findExistingConfiguration(PsiElement element) {
    return ReadAction.computeBlocking(() -> new ConfigurationContext(element).findExisting());
  }
}