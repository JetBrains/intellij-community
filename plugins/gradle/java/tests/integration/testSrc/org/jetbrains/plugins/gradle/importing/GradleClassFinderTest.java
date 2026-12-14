// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing;

import com.intellij.gradle.testFramework.GradleTestVersions;
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.module.Module;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * @author Vladislav.Soroka
 */
@TestApplication
@ParameterizedClass(name = "with Gradle-{0}", quoteTextArguments = false)
// It's sufficient to run the test against one gradle version
@GradleImportingVersionsSource(GradleTestVersions.BASE_GRADLE_VERSION)
public class GradleClassFinderTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;

  public GradleClassFinderTest(String gradleVersion) {
    importingFixture = gradleImportingFixture(gradleVersion, options -> {
      options.setAssumeGradleVersion(GradleImportingFixtureOptions.NO_VERSION_CHECK);
    });
  }

  @Test
  public void testClassesFilter() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    importing.createProjectSubFile("settings.gradle", "rootProject.name = 'multiproject'\n" +
                                                      "include ':app'");

    // app module files
    importing.createProjectSubFile("app/src/main/groovy/App.groovy", "class App {}");
    // buildSrc module files
    importing.createProjectSubFile("buildSrc/src/main/groovy/org/buildsrc/BuildSrcClass.groovy", """
      package org.buildsrc;
      public class BuildSrcClass {}""");
    importing.importProject("""
                              subprojects {
                                  apply plugin: 'groovy'
                              }""");
    importing.assertModules("multiproject",
                            "multiproject.app", "multiproject.app.main", "multiproject.app.test",
                            "multiproject.buildSrc", "multiproject.buildSrc.main", "multiproject.buildSrc.test");
    Module buildSrcModule = importing.getModule("multiproject.buildSrc.main");
    assertNotNull(buildSrcModule);
    ApplicationManager.getApplication().runReadAction(() -> {
      PsiClass[] appClasses =
        JavaPsiFacade.getInstance(importing.getProject()).findClasses("App", GlobalSearchScope.allScope(importing.getProject()));
      assertEquals(1, appClasses.length);

      PsiClass[] buildSrcClasses =
        JavaPsiFacade.getInstance(importing.getProject()).findClasses("org.buildsrc.BuildSrcClass", GlobalSearchScope.moduleScope(buildSrcModule));
      assertEquals(1, buildSrcClasses.length);
    });
  }
}
