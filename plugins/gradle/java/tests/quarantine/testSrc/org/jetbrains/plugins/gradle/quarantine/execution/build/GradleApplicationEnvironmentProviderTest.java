// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.quarantine.execution.build;

import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.ShortenCommandLine;
import com.intellij.execution.application.ApplicationConfiguration;
import com.intellij.execution.util.JavaParametersUtil;
import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.testFramework.annotations.TargetVersions;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.openapi.projectRoots.JavaSdk;
import com.intellij.openapi.projectRoots.JavaSdkVersion;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.lang.annotations.Language;
import org.jetbrains.plugins.gradle.execution.build.GradleApplicationEnvironmentProviderTestFixture;
import org.jetbrains.plugins.gradle.importing.GradleSettingsImportingTestFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static org.jetbrains.plugins.gradle.execution.build.GradleApplicationEnvironmentProviderFixtures.gradleApplicationEnvironmentProviderFixture;
import static org.jetbrains.plugins.gradle.importing.GradleSettingsImportingFixtures.gradleSettingsImportingFixture;

/**
 * @author Vladislav.Soroka
 */
@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
public class GradleApplicationEnvironmentProviderTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;
  private final TestFixture<GradleApplicationEnvironmentProviderTestFixture> appFixture;

  public GradleApplicationEnvironmentProviderTest(String gradleVersion) {
    importingFixture = gradleImportingFixture(gradleVersion, GradleSettingsImportingTestFixture.IMPORTING_OPTIONS);
    TestFixture<GradleSettingsImportingTestFixture> settingsFixture = gradleSettingsImportingFixture(importingFixture);
    appFixture = gradleApplicationEnvironmentProviderFixture(settingsFixture);
  }

  @Test
  @TargetVersions("7.0+") // full JPMS support added by Gradle starting from Gradle 7.0
  public void testConfigurationsShouldNotBeResolvedDuringTheProjectEvaluation() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleApplicationEnvironmentProviderTestFixture app = appFixture.get();
    PlatformTestUtil.getOrCreateProjectBaseDir(importing.getProject());
    @Language("Java")
    String appClass = """
      package my;
      public class Application {       
          public static void main(String[] args){
              System.out.println("Hello expected world");
          }
      }
      """;
    importing.createProjectSubFile("src/main/java/my/Application.java", appClass);
    importing.createProjectSubFile("src/main/java/module-info.java", "module my {}");

    importing.createSettingsFile("rootProject.name = 'moduleName'");
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .withIdeaPlugin()
        .withGradleIdeaExtPlugin()
        .addImport("org.jetbrains.gradle.ext.*")
        .addPostfix(
          "idea {",
          "  project.settings {",
          "    runConfigurations {",
          "       MyApp(Application) {",
          "           mainClass = 'my.Application'",
          "           moduleName = 'moduleName.main'",
          "       }",
          "    }",
          "  }",
          "}")
        .addPostfix(
          """
            afterEvaluate {
                configurations.runtimeOnly {
                    extendsFrom(configurations.compileOnly)
                }
            }
            """
        ).generate()
    );
    RunnerAndConfigurationSettings configurationSettings = RunManager.getInstance(importing.getProject()).findConfigurationByName("MyApp");
    app.assertAppRunOutput(configurationSettings, "Hello expected world");
  }

  @Test
  public void testApplicationRunConfigurationSettingsImport() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleApplicationEnvironmentProviderTestFixture app = appFixture.get();
    PlatformTestUtil.getOrCreateProjectBaseDir(importing.getProject());
    @Language("Java")
    String appClass = """
      package my;
      import java.util.Arrays;

      public class App {
          public static void main(String[] args) {
              System.out.println("Class-Path: " + System.getProperty("java.class.path"));
              System.out.println("Passed arguments: " + Arrays.toString(args));
          }
      }
      """;
    importing.createProjectSubFile("src/main/java/my/App.java", appClass);
    importing.createSettingsFile("rootProject.name = 'moduleName'");
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .withIdeaPlugin()
        .withGradleIdeaExtPlugin()
        .addImport("org.jetbrains.gradle.ext.*")
        .addPostfix(
          "idea {",
          "  project.settings {",
          "    runConfigurations {",
          "       MyApp(Application) {",
          "           mainClass = 'my.App'",
          "           programParameters = 'foo --bar baz'",
          "           moduleName = 'moduleName.main'",
          "       }",
          "    }",
          "  }",
          "}")
        .generate()
    );

    importing.assertModules("moduleName", "moduleName.main", "moduleName.test");
    RunnerAndConfigurationSettings configurationSettings = RunManager.getInstance(importing.getProject()).findConfigurationByName("MyApp");
    ApplicationConfiguration configuration = (ApplicationConfiguration)configurationSettings.getConfiguration();

    String appArgs = "Passed arguments: [foo, --bar, baz]";
    System.out.println("Check ShortenCommandLine.NONE");
    configuration.setShortenCommandLine(ShortenCommandLine.NONE);
    app.assertAppRunOutput(configurationSettings, appArgs);

    System.out.println("Check ShortenCommandLine.MANIFEST");
    configuration.setShortenCommandLine(ShortenCommandLine.MANIFEST);
    app.assertAppRunOutput(configurationSettings, appArgs);

    Sdk jdk = JavaParametersUtil.createProjectJdk(importing.getProject(), configuration.getAlternativeJrePath());
    if (JavaSdk.getInstance().isOfVersionOrHigher(jdk, JavaSdkVersion.JDK_1_9)) {
      System.out.println("Check ShortenCommandLine.ARGS_FILE");
      configuration.setShortenCommandLine(ShortenCommandLine.ARGS_FILE);
      app.assertAppRunOutput(configurationSettings, appArgs);
    }
    else {
      System.out.println("Check ShortenCommandLine.CLASSPATH_FILE");
      configuration.setShortenCommandLine(ShortenCommandLine.CLASSPATH_FILE);
      app.assertAppRunOutput(configurationSettings, appArgs);
    }
  }

  @Test
  @TargetVersions("6.4+") // initial JPMS support added by Gradle starting from Gradle 6.4
  public void testJavaModuleRunConfigurationWithResources() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleApplicationEnvironmentProviderTestFixture app = appFixture.get();
    PlatformTestUtil.getOrCreateProjectBaseDir(importing.getProject());
    @Language("Java")
    String appClass = """
      package my;
      import java.io.BufferedReader;
      import java.io.IOException;
      import java.io.InputStream;
      import java.io.InputStreamReader;
      import java.nio.charset.StandardCharsets;


      public class App {
          public static void main(String[] args) throws IOException {
            String fileContent = new App().readFile();
            System.out.println("File Content: " + fileContent);
          }
         \s
          public String readFile() throws IOException {
            try (InputStream is =
                   getClass().getClassLoader().getResourceAsStream("file.txt")) {
        if (is == null) return null;
              BufferedReader bufferedReader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
              return bufferedReader.readLine();
            }
          }
      }
      """;
    importing.createProjectSubFile("src/main/java/my/App.java", appClass);
    @Language("Java")
    final String module = """
      module my {
       exports my;
      }""";
    importing.createProjectSubFile("src/main/java/module-info.java", module);
    importing.createProjectSubFile("src/main/resources/file.txt", "content\n");

    importing.createSettingsFile("rootProject.name = 'moduleName'");
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .withIdeaPlugin()
        .withGradleIdeaExtPlugin()
        .addImport("org.jetbrains.gradle.ext.*")
        .addPostfix(
          "idea {",
          "  project.settings {",
          "    runConfigurations {",
          "       MyApp(Application) {",
          "           mainClass = 'my.App'",
          "           moduleName = 'moduleName.main'",
          "       }",
          "    }",
          "  }",
          "}")
        .generate()
    );

    RunnerAndConfigurationSettings configurationSettings = RunManager.getInstance(importing.getProject()).findConfigurationByName("MyApp");
    app.assertAppRunOutput(configurationSettings, "File Content: content");
  }

  @Test
  @TargetVersions("7.0+") // full JPMS support added by Gradle starting from Gradle 7.0
  public void testJavaModuleRunConfigurationWithProvider() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleApplicationEnvironmentProviderTestFixture app = appFixture.get();
    PlatformTestUtil.getOrCreateProjectBaseDir(importing.getProject());
    @Language("Java") String appClass = """
      package serviceloader;
      
      import java.util.ServiceLoader;
      
      public class App {
          public static void main(String[] args) {
              var greeter = ServiceLoader.load(GreeterService.class).findFirst().orElseThrow();
              greeter.greet();
          }
      
          public static class DefaultGreeterService implements GreeterService {
              @Override
              public void greet() { System.err.println("I'm from the provider!"); }
          }
      
          public interface GreeterService {
              void greet();
          }
      }
      """;
    importing.createProjectSubFile("src/main/java/my/App.java", appClass);
    @Language("Java") final String module = """
      module my.test {
      	uses serviceloader.App.GreeterService;
      	provides serviceloader.App.GreeterService with serviceloader.App.DefaultGreeterService;
      }
      """;
    importing.createProjectSubFile("src/main/java/module-info.java", module);

    importing.createSettingsFile("rootProject.name = 'moduleName'");
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .withIdeaPlugin()
        .withGradleIdeaExtPlugin()
        .addImport("org.jetbrains.gradle.ext.*")
        .addPostfix(
          "idea {",
          "  project.settings {",
          "    runConfigurations {",
          "       MyApp(Application) {",
          "           mainClass = 'serviceloader.App'",
          "           moduleName = 'moduleName.main'",
          "       }",
          "    }",
          "  }",
          "}")
        .generate()
    );

    RunnerAndConfigurationSettings configurationSettings = RunManager.getInstance(importing.getProject()).findConfigurationByName("MyApp");
    app.assertAppRunOutput(configurationSettings, "I'm from the provider!");
  }

  @Test
  @TargetVersions("7.0+") // full JPMS support added by Gradle starting from Gradle 7.0
  public void testJavaModuleRunConfigurationWithDisabledModulePath() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleApplicationEnvironmentProviderTestFixture app = appFixture.get();
    PlatformTestUtil.getOrCreateProjectBaseDir(importing.getProject());
    @Language("Java") String appClass = """
      package my;
      public class App {
          public static void main(String[] args) {
              System.out.println("Named module: " + App.class.getModule().isNamed());
          }
      }
      """;
    importing.createProjectSubFile("src/main/java/my/App.java", appClass);
    importing.createProjectSubFile("src/main/java/module-info.java", "module my {}");

    importing.createSettingsFile("rootProject.name = 'moduleName'");
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .withIdeaPlugin()
        .withGradleIdeaExtPlugin()
        .addImport("org.jetbrains.gradle.ext.*")
        .addPostfix(
          "idea {",
          "  project.settings {",
          "    runConfigurations {",
          "       MyApp(Application) {",
          "           mainClass = 'my.App'",
          "           moduleName = 'moduleName.main'",
          "       }",
          "    }",
          "  }",
          "}")
        .generate()
    );

    RunnerAndConfigurationSettings configurationSettings = RunManager.getInstance(importing.getProject()).findConfigurationByName("MyApp");
    ApplicationConfiguration configuration = (ApplicationConfiguration)configurationSettings.getConfiguration();
    configuration.setUseModulePath(false);
    app.assertAppRunOutput(configurationSettings, "Named module: false");
  }

  @Test
  public void testRunApplicationInnerStaticClass() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleApplicationEnvironmentProviderTestFixture app = appFixture.get();
    PlatformTestUtil.getOrCreateProjectBaseDir(importing.getProject());
    @Language("Java")
    String appClass = """
      package my;

      public class Outer {
        public static class Inner {
          public static void main(String[] args){
            System.out.println("Hello expected world");
          }
        }
      }
      """;
    importing.createProjectSubFile("src/main/java/my/Outer.java", appClass);

    importing.createSettingsFile("rootProject.name = 'moduleName'");
    importing.importProject(
      importing.createBuildScriptBuilder()
        .withJavaPlugin()
        .withIdeaPlugin()
        .withGradleIdeaExtPlugin()
        .addImport("org.jetbrains.gradle.ext.*")
        .addPostfix(
          "idea {",
          "  project.settings {",
          "    runConfigurations {",
          "       MyApp(Application) {",
          "           mainClass = 'my.Outer$Inner'",
          "           moduleName = 'moduleName.main'",
          "       }",
          "    }",
          "  }",
          "}")
        .generate()
    );

    RunnerAndConfigurationSettings configurationSettings = RunManager.getInstance(importing.getProject()).findConfigurationByName("MyApp");
    app.assertAppRunOutput(configurationSettings, "Hello expected world");
  }

  @Test
  // A task could be executed via included task fqdn like :root:something:something only starting from Gradle 6.8
  // This behavior for older Gradle version is broken due to IDEA-382710
  @TargetVersions("6.8+")
  public void testRunApplicationInNestedComposite() throws Exception {
    GradleImportingTestFixture importing = importingFixture.get();
    GradleApplicationEnvironmentProviderTestFixture app = appFixture.get();
    PlatformTestUtil.getOrCreateProjectBaseDir(importing.getProject());
    @Language("Java")
    String appClass = """
      package my;
      import java.util.Arrays;

      public class App {
          public static void main(String[] args) {
              System.out.println("Hello expected world");
          }
      }
      """;
    importing.createProjectSubFile("nested/src/main/java/my/App.java", appClass);
    importing.createProjectSubFile("settings.gradle", "includeBuild('nested')");
    importing.createProjectSubFile("nested/settings.gradle", "rootProject.name='nested'");
    importing.createProjectSubFile("nested/build.gradle",
                         importing.createBuildScriptBuilder()
                           .withJavaPlugin().generate()
);
    importing.createProjectSubFile("build.gradle", importing.createBuildScriptBuilder()
      .withGradleIdeaExtPlugin()
      .addImport("org.jetbrains.gradle.ext.*")
      .addPostfix(
        "idea {",
        "  project.settings {",
        "    runConfigurations {",
        "       MyApp(Application) {",
        "           mainClass = 'my.App'",
        "           moduleName = 'nested.main'",
        "       }",
        "    }",
        "  }",
        "}")
      .generate());
    importing.importProject();

    RunnerAndConfigurationSettings configurationSettings = RunManager.getInstance(importing.getProject()).findConfigurationByName("MyApp");
    app.assertAppRunOutput(configurationSettings, "Hello expected world");
  }
}