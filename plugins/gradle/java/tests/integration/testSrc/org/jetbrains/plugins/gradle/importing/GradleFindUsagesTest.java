// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing;

import com.intellij.gradle.testFramework.GradleTestVersions;
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Segment;
import com.intellij.openapi.util.Trinity;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.LocalSearchScope;
import com.intellij.psi.search.PsiSearchHelper;
import com.intellij.psi.search.SearchScope;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.usageView.UsageInfo;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrStatement;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrVariable;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrVariableDeclaration;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.blocks.GrOpenBlock;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.members.GrMethod;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static com.intellij.openapi.util.Pair.pair;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static org.jetbrains.plugins.gradle.importing.GradleFindUsagesTestUtil.findUsages;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Vladislav.Soroka
 */
@TestApplication
@ParameterizedClass(name = "with Gradle-{0}", quoteTextArguments = false)
// It's sufficient to run the test against one gradle version
@GradleImportingVersionsSource(GradleTestVersions.BASE_GRADLE_VERSION)
public class GradleFindUsagesTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;

  public GradleFindUsagesTest(String gradleVersion) {
    importingFixture = gradleImportingFixture(gradleVersion, options -> {
      options.setAssumeGradleVersion(GradleImportingFixtureOptions.NO_VERSION_CHECK);
    });
  }

  private GradleImportingTestFixture importing() {
    return importingFixture.get();
  }

  @Test
  public void testBuildSrcClassesUsages() throws Exception {
    importing().createProjectSubFile("settings.gradle", "rootProject.name = 'multiproject'\n" +
                                            "include ':app'");

    importing().createProjectSubFile("buildSrc/src/main/groovy/testBuildSrcClassesUsages/BuildSrcClass.groovy", "package testBuildSrcClassesUsages;\n" +
                                                                                                    "public class BuildSrcClass {" +
                                                                                                    "   public String sayHello() { 'Hello!' }" +
                                                                                                    "}");
    importing().createProjectSubFile("app/build.gradle", "def foo = new testBuildSrcClassesUsages.BuildSrcClass().sayHello()");

    importing().importProject();
    importing().assertModules("multiproject", "multiproject.app",
                  "multiproject.buildSrc", "multiproject.buildSrc.main", "multiproject.buildSrc.test");

    Module buildSrcModule = importing().getModule("multiproject.buildSrc.main");
    assertNotNull(buildSrcModule);
    assertUsages("testBuildSrcClassesUsages.BuildSrcClass", GlobalSearchScope.moduleScope(buildSrcModule), 1);
    assertUsages("testBuildSrcClassesUsages.BuildSrcClass", "sayHello", GlobalSearchScope.moduleScope(buildSrcModule), 1);
  }

  @Test
  public void testMultiModuleBuildSrcClassesUsages() throws Exception {
    importing().createProjectSubFile("settings.gradle", "rootProject.name = 'multiproject'\n" +
                                            "include ':app'");
    // buildSrc module files
    importing().createProjectSubFile("buildSrc/settings.gradle", "include 'buildSrcSubProject'");
    importing().createProjectSubFile("buildSrc/build.gradle", """
      allprojects {
          apply plugin: 'groovy'
          dependencies {
              implementation gradleApi()
              implementation localGroovy()
          }
          repositories {
              mavenCentral()
          }
      
          if (it != rootProject) {
              rootProject.dependencies {
                  runtimeOnly project(path)
              }
          }
      }
      """);
    importing().createProjectSubFile("buildSrc/src/main/groovy/testMultiModuleBuildSrcClassesUsages/BuildSrcClass.groovy",
                         "package testMultiModuleBuildSrcClassesUsages;\n" +
                         "public class BuildSrcClass {}");
    importing().createProjectSubFile("buildSrc/buildSrcSubProject/src/main/java/testMultiModuleBuildSrcClassesUsages/BuildSrcAdditionalClass.java",
                         "package testMultiModuleBuildSrcClassesUsages;\n" +
                         "public class BuildSrcAdditionalClass {}");

    importing().createProjectSubFile("build.gradle", "def foo = new testMultiModuleBuildSrcClassesUsages.BuildSrcClass()");
    importing().createProjectSubFile("app/build.gradle", "def foo1 = new testMultiModuleBuildSrcClassesUsages.BuildSrcClass()\n" +
                                             "def foo2 = new testMultiModuleBuildSrcClassesUsages.BuildSrcAdditionalClass()");

    importing().importProject();
    importing().assertModules("multiproject", "multiproject.app",
                  "multiproject.buildSrc", "multiproject.buildSrc.main", "multiproject.buildSrc.test",
                  "multiproject.buildSrc.buildSrcSubProject", "multiproject.buildSrc.buildSrcSubProject.main", "multiproject.buildSrc.buildSrcSubProject.test");

    assertUsages(pair("testMultiModuleBuildSrcClassesUsages.BuildSrcClass", 2),
                 pair("testMultiModuleBuildSrcClassesUsages.BuildSrcAdditionalClass", 1));

    importing().importProjectUsingSingeModulePerGradleProject();
    importing().assertModules("multiproject", "multiproject.app",
                  "multiproject.buildSrc",
                  "multiproject.buildSrc.buildSrcSubProject");

    assertUsages(pair("testMultiModuleBuildSrcClassesUsages.BuildSrcClass", 2),
                 pair("testMultiModuleBuildSrcClassesUsages.BuildSrcAdditionalClass", 1));
  }

  @Test
  public void testIncludedBuildSrcClassesUsages_nonQN() throws Exception {
    createProjectWithIncludedBuildAndBuildSrcModules("testIncludedBuildSrcClassesUsages_nonQN");
    // check for non-qualified module names
    importing().getCurrentExternalProjectSettings().setUseQualifiedModuleNames(false);

    importing().importProject();
    importing().assertModules("multiproject", "app",
                  "multiproject_multiproject-buildSrc", "multiproject_multiproject-buildSrc_main", "multiproject_multiproject-buildSrc_test",
                  "gradle-plugin", "gradle-plugin_test", "gradle-plugin_main",
                  "gradle-plugin_gradle-plugin-buildSrc", "gradle-plugin_gradle-plugin-buildSrc_main", "gradle-plugin_gradle-plugin-buildSrc_test");

    assertUsages("testIncludedBuildSrcClassesUsages_nonQN.BuildSrcClass", 2);
    assertUsages("testIncludedBuildSrcClassesUsages_nonQN.IncludedBuildSrcClass", 1);
    assertUsages("testIncludedBuildSrcClassesUsages_nonQN.IncludedBuildClass", 2);
  }

  @Test
  public void testBuildSrcLocalPropertyUsages() throws Exception {
    importing().createProjectSubFile("settings.gradle", "rootProject.name = 'multiproject'\n" + "include ':app'");

    importing().createProjectSubFile("buildSrc/src/main/groovy/testBuildSrcClassesUsages/BuildSrcClass.groovy", """
      package testBuildSrcClassesUsages;
      public class BuildSrcClass {\
         public String foo() { \
            def a = 0
            println a\
         }\
      }""");
    importing().createProjectSubFile("app/build.gradle", "def srcClass = new testBuildSrcClassesUsages.BuildSrcClass()");

    importing().importProject();
    importing().assertModules("multiproject", "multiproject.app", "multiproject.buildSrc", "multiproject.buildSrc.main", "multiproject.buildSrc.test");

    Module buildSrcModule = importing().getModule("multiproject.buildSrc.main");
    assertNotNull(buildSrcModule);

    ReadAction.run(() -> {
      PsiClass clazz = JavaPsiFacade.getInstance(importing().getProject())
        .findClass("testBuildSrcClassesUsages.BuildSrcClass", GlobalSearchScope.moduleScope(buildSrcModule));

      PsiMethod[] methods = clazz.findMethodsByName("foo", false);
      assertEquals(1, methods.length);
      assertTrue(methods[0] instanceof GrMethod);
      @Nullable GrOpenBlock body = ((GrMethod)methods[0]).getBlock();
      assertNotNull(body);
      GrStatement[] statements = body.getStatements();
      assertEquals(2, statements.length);
      assertInstanceOf(GrVariableDeclaration.class, statements[0]);
      GrVariable[] variables = ((GrVariableDeclaration)statements[0]).getVariables();
      assertEquals(1, variables.length);
      PsiElement localProperty = variables[0];
      SearchScope useScope = PsiSearchHelper.getInstance(localProperty.getProject()).getUseScope(localProperty);
      assertInstanceOf(LocalSearchScope.class, useScope);
      assertNotNull(ContainerUtil.find(((LocalSearchScope)useScope).getScope(), e -> PsiTreeUtil.isAncestor(e, statements[1], false)));
    });
  }

  @Test
  public void testIncludedBuildSrcClassesUsages_merged_nonQN() throws Exception {
    createProjectWithIncludedBuildAndBuildSrcModules("testIncludedBuildSrcClassesUsages_merged_nonQN");
    // check for non-qualified module names
    importing().getCurrentExternalProjectSettings().setUseQualifiedModuleNames(false);

    importing().importProjectUsingSingeModulePerGradleProject();
    importing().assertModules("multiproject", "app",
                  "multiproject_multiproject-buildSrc",
                  "gradle-plugin",
                  "gradle-plugin_gradle-plugin-buildSrc");
    assertUsages(pair("testIncludedBuildSrcClassesUsages_merged_nonQN.BuildSrcClass", 2),
                 pair("testIncludedBuildSrcClassesUsages_merged_nonQN.IncludedBuildSrcClass", 1));
    assertUsages("testIncludedBuildSrcClassesUsages_merged_nonQN.IncludedBuildClass", 2);
  }

  @Test
  public void testIncludedBuildSrcClassesUsages_qualified_names() throws Exception {
    createProjectWithIncludedBuildAndBuildSrcModules("testIncludedBuildSrcClassesUsages_qualified_names");
    importing().importProject();
    importing().assertModules("multiproject", "multiproject.app",
                  "multiproject.buildSrc", "multiproject.buildSrc.main", "multiproject.buildSrc.test",
                  "gradle-plugin", "gradle-plugin.test", "gradle-plugin.main",
                  "gradle-plugin.buildSrc", "gradle-plugin.buildSrc.main", "gradle-plugin.buildSrc.test");
    assertUsages(pair("testIncludedBuildSrcClassesUsages_qualified_names.BuildSrcClass", 2),
                 pair("testIncludedBuildSrcClassesUsages_qualified_names.IncludedBuildSrcClass", 1));
    assertUsages("testIncludedBuildSrcClassesUsages_qualified_names.IncludedBuildClass", 2);
  }

  @Test
  public void testIncludedBuildSrcClassesUsages_merged_qualified_names() throws Exception {
    createProjectWithIncludedBuildAndBuildSrcModules("testIncludedBuildSrcClassesUsages_merged_qualified_names");
    // check for qualified module names
    importing().getCurrentExternalProjectSettings().setUseQualifiedModuleNames(true);
    importing().importProjectUsingSingeModulePerGradleProject();
    importing().assertModules("multiproject", "multiproject.app",
                  "multiproject.buildSrc",
                  "gradle-plugin",
                  "gradle-plugin.buildSrc");
    assertUsages(pair("testIncludedBuildSrcClassesUsages_merged_qualified_names.BuildSrcClass", 2),
                 pair("testIncludedBuildSrcClassesUsages_merged_qualified_names.IncludedBuildSrcClass", 1));
    assertUsages("testIncludedBuildSrcClassesUsages_merged_qualified_names.IncludedBuildClass", 2);
  }

  private void createProjectWithIncludedBuildAndBuildSrcModules(@NotNull String classPackage) throws IOException {
    importing().createProjectSubFile("settings.gradle", """
      rootProject.name = 'multiproject'
      include ':app'
      includeBuild 'gradle-plugin'""");
    importing().createProjectSubFile("buildSrc/src/main/groovy/" + classPackage + "/BuildSrcClass.groovy", "package " + classPackage + ";\n" +
                                                                                               "public class BuildSrcClass {}");

    importing().createProjectSubFile("build.gradle", "buildscript {\n" +
                                         "    dependencies {\n" +
                                         "        classpath 'my.included:gradle-plugin:0'\n" +
                                         "    }\n" +
                                         "}\n" +
                                         "def foo1 = new " + classPackage + ".BuildSrcClass()\n" +
                                         "def foo2 = new " + classPackage + ".IncludedBuildClass()");
    importing().createProjectSubFile("app/build.gradle", "def foo1 = new " + classPackage + ".BuildSrcClass()\n" +
                                             "def foo2 = new " + classPackage + ".IncludedBuildClass()");

    // included build
    importing().createProjectSubFile("gradle-plugin/settings.gradle", "");
    importing().createProjectSubFile("gradle-plugin/build.gradle", "group = 'my.included'\n" +
                                                       "apply plugin: 'java'\n" +
                                                       "def foo = new " + classPackage + ".IncludedBuildSrcClass()");
    importing().createProjectSubFile("gradle-plugin/buildSrc/src/main/groovy/" + classPackage + "/IncludedBuildSrcClass.groovy",
                         "package " + classPackage + ";\n" +
                         "public class IncludedBuildSrcClass {}");
    importing().createProjectSubFile("gradle-plugin/src/main/java/" + classPackage + "/IncludedBuildClass.java",
                         "package " + classPackage + ";\n" +
                         "public class IncludedBuildClass {}");
  }

  private void assertUsages(String fqn, GlobalSearchScope scope, int count) throws Exception {
    assertUsages(fqn, null, scope, count);
  }

  private void assertUsages(@NotNull String fqn, @Nullable String methodName, GlobalSearchScope scope, int count) throws Exception {
    PsiClass[] psiClasses = runInEdtAndGet(() -> JavaPsiFacade.getInstance(importing().getProject()).findClasses(fqn, scope));
    assertEquals(1, psiClasses.length);
    PsiClass aClass = psiClasses[0];
    if (methodName != null) {
      PsiMethod[] methods = runInEdtAndGet(() -> aClass.findMethodsByName(methodName, false));
      List<UsageInfo> actualUsages = new ArrayList<>();
      for (PsiMethod method : methods) {
        actualUsages.addAll(findUsages(method));
      }
      assertUsagesCount(count, actualUsages);
    }
    else {
      assertUsagesCount(count, aClass);
    }
  }

  private void assertUsages(String fqn, int count) throws Exception {
    assertUsages(fqn, GlobalSearchScope.projectScope(importing().getProject()), count);
  }

  @SafeVarargs
  private void assertUsages(Trinity<String, GlobalSearchScope, Integer>... classUsageCount) throws Exception {
    for (Trinity<String, GlobalSearchScope, Integer> trinity : classUsageCount) {
      assertUsages(trinity.first, trinity.second, trinity.third);
    }
  }

  @SafeVarargs
  private void assertUsages(Pair<String, Integer>... classUsageCount) throws Exception {
    for (Pair<String, Integer> pair : classUsageCount) {
      assertUsages(Trinity.create(pair.first, GlobalSearchScope.projectScope(importing().getProject()), pair.second));
    }
  }

  private static void assertUsagesCount(int expectedUsagesCount, PsiElement element) throws Exception {
    assertUsagesCount(expectedUsagesCount, findUsages(element));
  }

  private static void assertUsagesCount(int expectedUsagesCount, Collection<UsageInfo> usages) throws Exception {
    String message = "Found usges: " + runInEdtAndGet(() -> {
      StringBuilder buf = new StringBuilder();
      for (UsageInfo usage : usages) {
        buf.append(usage).append(", from ").append(usage.getVirtualFile().getPath());
        Segment navigationRange = usage.getNavigationRange();
        if (navigationRange != null) {
          buf.append(": ").append(usage.getNavigationRange().getStartOffset())
            .append(",").append(usage.getNavigationRange().getEndOffset());
        }
        buf.append(" \n");
      }

      return buf.toString();
    });
    assertEquals(expectedUsagesCount, usages.size(), message);
  }
}
