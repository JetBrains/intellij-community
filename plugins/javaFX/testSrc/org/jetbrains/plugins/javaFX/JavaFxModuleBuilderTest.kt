// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.javaFX

import com.intellij.ide.projectWizard.ProjectWizardJdkIntent
import com.intellij.ide.starters.local.StarterModuleBuilder.Companion.setupTestModule
import com.intellij.ide.starters.shared.GRADLE_PROJECT
import com.intellij.ide.starters.shared.GROOVY_STARTER_LANGUAGE
import com.intellij.ide.starters.shared.JAVA_STARTER_LANGUAGE
import com.intellij.ide.starters.shared.JUNIT_TEST_RUNNER
import com.intellij.ide.starters.shared.KOTLIN_STARTER_LANGUAGE
import com.intellij.ide.starters.shared.MAVEN_PROJECT
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase.JAVA_11
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.javaFX.wizard.JavaFxModuleBuilder
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class JavaFxModuleBuilderTest {
  companion object {
    private val projectFixture = lightJavaProjectFixture(JAVA_11)
  }

  private val fixture by lightJavaCodeInsightFixture(projectFixture)
  @Test
  fun emptyJavaMavenProject() {
    JavaFxModuleBuilder().setupTestModule(fixture.module) {
      language = JAVA_STARTER_LANGUAGE
      projectType = MAVEN_PROJECT
      testFramework = JUNIT_TEST_RUNNER
      isCreatingNewProject = true
    }

    expectFile("src/main/java/com/example/demo/HelloApplication.java", """
      package com.example.demo;

      import javafx.application.Application;
      import javafx.fxml.FXMLLoader;
      import javafx.scene.Scene;
      import javafx.stage.Stage;

      import java.io.IOException;

      public class HelloApplication extends Application {
          @Override
          public void start(Stage stage) throws IOException {
              FXMLLoader fxmlLoader = new FXMLLoader(HelloApplication.class.getResource("hello-view.fxml"));
              Scene scene = new Scene(fxmlLoader.load(), 320, 240);
              stage.setTitle("Hello!");
              stage.setScene(scene);
              stage.show();
          }
      }

    """.trimIndent())

    val dlr = "\$"
    expectFile("pom.xml", """
      <?xml version="1.0" encoding="UTF-8"?>
      <project xmlns="http://maven.apache.org/POM/4.0.0"
               xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
               xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
          <modelVersion>4.0.0</modelVersion>

          <groupId>com.example</groupId>
          <artifactId>demo</artifactId>
          <version>1.0-SNAPSHOT</version>
          <name>light_idea_test_case</name>

          <properties>
              <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
              <junit.version>5.14.5</junit.version>
          </properties>

          <dependencies>
              <dependency>
                  <groupId>org.openjfx</groupId>
                  <artifactId>javafx-controls</artifactId>
                  <version>17.0.21</version>
              </dependency>
              <dependency>
                  <groupId>org.openjfx</groupId>
                  <artifactId>javafx-fxml</artifactId>
                  <version>17.0.21</version>
              </dependency>

              <dependency>
                  <groupId>org.junit.jupiter</groupId>
                  <artifactId>junit-jupiter-api</artifactId>
                  <version>${dlr}{junit.version}</version>
                  <scope>test</scope>
              </dependency>
              <dependency>
                  <groupId>org.junit.jupiter</groupId>
                  <artifactId>junit-jupiter-engine</artifactId>
                  <version>${dlr}{junit.version}</version>
                  <scope>test</scope>
              </dependency>
          </dependencies>

          <build>
              <plugins>
                  <plugin>
                      <groupId>org.apache.maven.plugins</groupId>
                      <artifactId>maven-compiler-plugin</artifactId>
                      <version>3.16.0</version>
                      <configuration>
                          <source>11</source>
                          <target>11</target>
                      </configuration>
                  </plugin>
                  <plugin>
                      <groupId>org.openjfx</groupId>
                      <artifactId>javafx-maven-plugin</artifactId>
                      <version>0.0.8</version>
                      <executions>
                          <execution>
                              <!-- Default configuration for running with: mvn clean javafx:run -->
                              <id>default-cli</id>
                              <configuration>
                                  <mainClass>com.example.demo/com.example.demo.HelloApplication</mainClass>
                                  <launcher>app</launcher>
                                  <jlinkZipName>app</jlinkZipName>
                                  <jlinkImageName>app</jlinkImageName>
                                  <noManPages>true</noManPages>
                                  <stripDebug>true</stripDebug>
                                  <noHeaderFiles>true</noHeaderFiles>
                              </configuration>
                          </execution>
                      </executions>
                  </plugin>
              </plugins>
          </build>
      </project>
    """.trimIndent())
  }

  @Test
  fun emptyJavaGradleProject() {
    JavaFxModuleBuilder().setupTestModule(fixture.module) {
      language = JAVA_STARTER_LANGUAGE
      projectType = GRADLE_PROJECT
      testFramework = JUNIT_TEST_RUNNER
      isCreatingNewProject = true
    }

    expectFile("src/main/java/com/example/demo/Launcher.java", """
      package com.example.demo;

      import javafx.application.Application;

      public class Launcher {
          public static void main(String[] args) {
              Application.launch(HelloApplication.class, args);
          }
      }

    """.trimIndent())

    expectFile("src/main/java/com/example/demo/HelloController.java", """
      package com.example.demo;

      import javafx.fxml.FXML;
      import javafx.scene.control.Label;

      public class HelloController {
          @FXML
          private Label welcomeText;

          @FXML
          protected void onHelloButtonClick() {
              welcomeText.setText("Welcome to JavaFX Application!");
          }
      }

    """.trimIndent())

    val dlr = "\$"
    expectFile("build.gradle.kts", """
      plugins {
          java
          application
          id("org.javamodularity.moduleplugin") version "2.1.0"
          id("org.openjfx.javafxplugin") version "0.1.0"
          id("org.beryx.jlink") version "2.25.0"
      }
      
      group = "com.example"
      version = "1.0-SNAPSHOT"
      
      repositories {
          mavenCentral()
      }
      
      val junitVersion = "5.14.5"
      
      java {
          toolchain {
              languageVersion = JavaLanguageVersion.of(11)
          }
      }
      
      tasks.withType<JavaCompile> {
          options.encoding = "UTF-8"
      }
      
      application {
          mainModule.set("com.example.demo")
          mainClass.set("com.example.demo.HelloApplication")
      }
      
      javafx {
          version = "17.0.21"
          modules = listOf("javafx.controls", "javafx.fxml")
      }
      
      dependencies {
          testImplementation("org.junit.jupiter:junit-jupiter-api:${dlr}{junitVersion}")
          testImplementation("org.junit.jupiter:junit-jupiter-engine:${dlr}{junitVersion}")
          testRuntimeOnly("org.junit.platform:junit-platform-launcher")
      }

      tasks.withType<Test> {
          useJUnitPlatform()
      }
      
      jlink {
          imageZip.set(layout.buildDirectory.file("/distributions/app-${dlr}{javafx.platform.classifier}.zip"))
          options.set(listOf("--strip-debug", "--compress", "2", "--no-header-files", "--no-man-pages"))
          launcher {
              name = "app"
          }
      }

    """.trimIndent())

    expectFile("settings.gradle.kts", """
      rootProject.name = "demo"

    """.trimIndent())
  }

  @Test
  fun emptyGroovyGradleProject() {
    JavaFxModuleBuilder().setupTestModule(fixture.module) {
      language = GROOVY_STARTER_LANGUAGE
      projectType = GRADLE_PROJECT
      testFramework = JUNIT_TEST_RUNNER
      isCreatingNewProject = true
    }

    expectFile("src/main/groovy/com/example/demo/HelloController.groovy", """
      package com.example.demo

      import javafx.fxml.FXML
      import javafx.scene.control.Label
      
      class HelloController {
          @FXML
          private Label welcomeText
      
          @FXML
          protected void onHelloButtonClick() {
              welcomeText.setText("Welcome to JavaFX Application!")
          }
      }
    """.trimIndent())
    val dlr = "\$"
    expectFile("build.gradle.kts", """
      plugins {
          java
          application
          groovy
          id("org.javamodularity.moduleplugin") version "2.1.0"
          id("org.openjfx.javafxplugin") version "0.1.0"
          id("org.beryx.jlink") version "2.25.0"
      }
      
      group = "com.example"
      version = "1.0-SNAPSHOT"
      
      repositories {
          mavenCentral()
      }
      
      val junitVersion = "5.14.5"
      
      java {
          toolchain {
              languageVersion = JavaLanguageVersion.of(11)
          }
      }
      
      tasks.withType<JavaCompile> {
          options.encoding = "UTF-8"
      }
      
      application {
          mainModule.set("com.example.demo")
          mainClass.set("com.example.demo.HelloApplication")
      }
      
      javafx {
          version = "17.0.21"
          modules = listOf("javafx.controls", "javafx.fxml")
      }
      
      dependencies {
          implementation("org.apache.groovy:groovy:4.0.33")
          testImplementation("org.junit.jupiter:junit-jupiter-api:${dlr}{junitVersion}")
          testImplementation("org.junit.jupiter:junit-jupiter-engine:${dlr}{junitVersion}")
          testRuntimeOnly("org.junit.platform:junit-platform-launcher")
      }

      tasks.withType<Test> {
          useJUnitPlatform()
      }
      
      jlink {
          imageZip.set(layout.buildDirectory.file("/distributions/app-${dlr}{javafx.platform.classifier}.zip"))
          options.set(listOf("--strip-debug", "--compress", "2", "--no-header-files", "--no-man-pages"))
          launcher {
              name = "app"
          }
      }

    """.trimIndent())

    expectFile("settings.gradle.kts", """
      rootProject.name = "demo"

    """.trimIndent())
  }

  @Test
  fun selectedJdkVersionWinsOverModuleJdk() {
    // The module JDK of the fixture is Java 11. The wizard selection is a JDK 26 that is not on the disk.
    JavaFxModuleBuilder().setupTestModule(fixture.module) {
      language = JAVA_STARTER_LANGUAGE
      projectType = MAVEN_PROJECT
      testFramework = JUNIT_TEST_RUNNER
      isCreatingNewProject = true
      jdkIntent = ProjectWizardJdkIntent.DetectedJdk("26.0.1", "/missing/jdk-26", false)
    }

    expectFileContains("pom.xml",
                       "<source>26</source>", "<target>26</target>",
                       "<version>27.0.1.1</version>",
                       "<junit.version>6.1.3</junit.version>")
  }

  @Test
  fun gradleProjectForJdk11UsesGradle8() {
    JavaFxModuleBuilder().setupTestModule(fixture.module) {
      language = JAVA_STARTER_LANGUAGE
      projectType = GRADLE_PROJECT
      testFramework = JUNIT_TEST_RUNNER
      isCreatingNewProject = true
    }

    expectFileContains("gradle/wrapper/gradle-wrapper.properties", "gradle-8.14.8-bin.zip")
  }

  @Test
  fun gradleProjectForJdk17AndHigherUsesGradle9() {
    JavaFxModuleBuilder().setupTestModule(fixture.module) {
      language = JAVA_STARTER_LANGUAGE
      projectType = GRADLE_PROJECT
      testFramework = JUNIT_TEST_RUNNER
      isCreatingNewProject = true
      jdkIntent = ProjectWizardJdkIntent.DetectedJdk("26.0.1", "/missing/jdk-26", false)
    }

    expectFileContains("gradle/wrapper/gradle-wrapper.properties", "gradle-9.9.3-bin.zip")
    expectFileContains("build.gradle.kts",
                       "id(\"org.beryx.jlink\") version \"4.2.0\"",
                       "val junitVersion = \"6.1.3\"",
                       "languageVersion = JavaLanguageVersion.of(26)",
                       "version = \"27.0.1.1\"")
  }

  @Test
  fun kotlinGradleProjectUsesSelectedJdkAsToolchain() {
    JavaFxModuleBuilder().setupTestModule(fixture.module) {
      language = KOTLIN_STARTER_LANGUAGE
      projectType = GRADLE_PROJECT
      isCreatingNewProject = true
      jdkIntent = ProjectWizardJdkIntent.DetectedJdk("25.0.5", "/missing/jdk-25", false)
    }

    expectFileContains("build.gradle.kts", "jvmToolchain(25)", "version = \"25.0.5.1\"")
    assertFalse(fixture.file.text.contains("options.release"))
  }

  @Test
  fun kotlinGradleProjectLimitsJavaReleaseToKotlinJvmTarget() {
    JavaFxModuleBuilder().setupTestModule(fixture.module) {
      language = KOTLIN_STARTER_LANGUAGE
      projectType = GRADLE_PROJECT
      isCreatingNewProject = true
      jdkIntent = ProjectWizardJdkIntent.DetectedJdk("27.0.1", "/missing/jdk-27", false)
    }

    expectFileContains("build.gradle.kts", "jvmToolchain(27)", "options.release = 26", "version = \"27.0.1.1\"")
  }

  @Test
  fun libraryVersionsFollowSelectedJdk() {
    JavaFxModuleBuilder().setupTestModule(fixture.module) {
      language = JAVA_STARTER_LANGUAGE
      projectType = GRADLE_PROJECT
      isCreatingNewProject = true
      libraryIds.addAll(listOf("tilesfx", "fxgl"))
      jdkIntent = ProjectWizardJdkIntent.DetectedJdk("27.0.1", "/missing/jdk-27", false)
    }

    expectFileContains("build.gradle.kts",
                       "implementation(\"org.openjfx:jdk-jsobject:",
                       "implementation(\"eu.hansolo:tilesfx:21.0.9\")",
                       "implementation(\"com.github.almasb:fxgl:25.0.1\")")
    assertFalse(fixture.file.text.contains("org.jetbrains.kotlin"))
  }

  @Test
  fun libraryVersionsForJdk11() {
    JavaFxModuleBuilder().setupTestModule(fixture.module) {
      language = JAVA_STARTER_LANGUAGE
      projectType = MAVEN_PROJECT
      isCreatingNewProject = true
      libraryIds.addAll(listOf("tilesfx", "fxgl"))
    }

    expectFileContains("pom.xml", "<version>11.48</version>", "<version>11.17</version>")
    assertFalse(fixture.file.text.contains("jdk-jsobject"))
  }

  private fun expectFileContains(path: String, vararg expected: String) {
    fixture.configureFromTempProjectFile(path)
    val text = fixture.file.text
    for (part in expected) {
      assertTrue(text.contains(part)) { "$path has no '$part':\n$text" }
    }
  }

  private fun expectFile(path: String, content: String) {
    fixture.configureFromTempProjectFile(path)
    fixture.checkResult(content)
  }
}
