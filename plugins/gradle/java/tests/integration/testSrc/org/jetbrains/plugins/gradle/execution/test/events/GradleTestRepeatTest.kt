// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test.events

import com.intellij.execution.process.ProcessOutputType
import com.intellij.execution.testframework.AbstractTestProxy
import com.intellij.gradle.testFramework.GradleTestVersions.BASE_GRADLE_VERSION
import com.intellij.gradle.testFramework.annotations.AllGradleVersionsSource
import com.intellij.gradle.testFramework.annotations.BaseGradleVersionSource
import com.intellij.gradle.testFramework.annotations.GradleTestSource
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.util.JUNIT_5_SUPPORTED_VERSIONS
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.service.notification.ExternalSystemProgressNotificationManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.UserDataHolder
import com.intellij.openapi.util.use
import org.assertj.core.api.Assertions.assertThat
import org.gradle.util.GradleVersion
import org.jetbrains.plugins.gradle.frameworkSupport.GradleDsl
import org.jetbrains.plugins.gradle.frameworkSupport.buildscript.GradleBuildScriptBuilder.Companion.buildScript
import org.jetbrains.plugins.gradle.frameworkSupport.buildscript.isExplicitTestFrameworkRuntimeDeclarationRequired
import org.jetbrains.plugins.gradle.service.execution.GradleExecutionContext
import org.jetbrains.plugins.gradle.service.execution.GradleRunConfiguration
import org.jetbrains.plugins.gradle.service.execution.GradleTestRepeatMode
import org.jetbrains.plugins.gradle.service.project.GradleExecutionHelperExtension
import org.jetbrains.plugins.gradle.settings.GradleExecutionSettings
import org.jetbrains.plugins.gradle.testFramework.GradleTestExecutionTestCase
import org.jetbrains.plugins.gradle.testFramework.util.testConsole
import org.jetbrains.plugins.gradle.util.GradleBundle
import org.junit.jupiter.params.ParameterizedTest
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.readText

/**
 * The tests repeat when `junit-platform-launcher` 1.10 or later is on the test runtime classpath.
 * The JUnit 5 tests of the test framework start at Gradle 4.7, so no test here runs on Gradle 4.6.
 * Other versions are given in the KDoc of a test.
 */
class GradleTestRepeatTest : GradleTestExecutionTestCase() {

  @ParameterizedTest
  @TargetVersions(JUNIT_5_SUPPORTED_VERSIONS)
  @AllGradleVersionsSource
  fun `test N Times shows a test node for each repetition`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      declareJunitPlatformLauncher(gradleVersion)
      writeText("src/test/java/org/example/AppTest.java", PASSING_TEST)

      executeTasks(":test", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

      assertTestViewTree {
        assertNode("AppTest") {
          assertNode("test")
          assertNode("test")
          assertNode("test")
        }
      }
    }
  }

  @ParameterizedTest
  @TargetVersions(JUNIT_5_SUPPORTED_VERSIONS)
  @AllGradleVersionsSource
  fun `test Until Failure stops at the failing repetition`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      declareJunitPlatformLauncher(gradleVersion)
      writeText("src/test/java/org/example/AppTest.java", """
        |package org.example;
        |import $jUnitTestAnnotationClass;
        |public class AppTest {
        |  private static int repetition = 0;
        |  @Test
        |  public void test() {
        |    repetition++;
        |    if (repetition == 2) {
        |      throw new IllegalStateException("repetition " + repetition);
        |    }
        |  }
        |}
      """.trimMargin())

      executeTasks(":test", GradleTestRepeatMode.UNTIL_FAILURE)

      assertTestViewTree {
        assertNode("AppTest") {
          assertNode("test")
          assertNode("test")
        }
      }
      assertTestEventCount("test", 0, 0, 2, 2, 1, 0)
    }
  }

  /**
   * The check is in the IDE and is the same for each Gradle version, so the test runs on one version.
   */
  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test Once adds no init script`(gradleVersion: GradleVersion) {
    val initScriptArguments = ConcurrentLinkedQueue<String>()
    val extension = object : GradleExecutionHelperExtension {
      override fun configureSettings(settings: GradleExecutionSettings, context: GradleExecutionContext) {
        initScriptArguments.addAll(settings.arguments)
      }
    }
    testJunitPlatformProject(gradleVersion) {
      writeText("src/test/java/org/example/AppTest.java", PASSING_TEST)

      Disposer.newDisposable().use { testDisposable ->
        GradleExecutionHelperExtension.EP_NAME.point.registerExtension(extension, testDisposable)
        executeTasks(":test", GradleTestRepeatMode.ONCE)
      }

      assertThat(initScriptArguments)
        .describedAs("The arguments must include the init scripts of the run")
        .anyMatch { it.contains("ijJvmDebugger") }
        .noneMatch { it.contains("ijTestRepeat") }
      assertTestViewTree {
        assertNode("AppTest") {
          assertNode("test")
        }
      }
    }
  }

  /**
   * The runtime does not depend on the Gradle version, so the test runs on one version.
   */
  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test Until Success stops at the first passing repetition and the task fails`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      writeText("src/test/java/org/example/AppTest.java", """
        |package org.example;
        |import $jUnitTestAnnotationClass;
        |public class AppTest {
        |  private static int repetition = 0;
        |  @Test
        |  public void test() {
        |    repetition++;
        |    if (repetition == 1) {
        |      throw new IllegalStateException("repetition " + repetition);
        |    }
        |  }
        |}
      """.trimMargin())

      val run = executeTasks(":test", GradleTestRepeatMode.UNTIL_SUCCESS)

      assertTestViewTree {
        assertNode("AppTest") {
          assertNode("test")
          assertNode("test")
        }
      }
      assertTestEventCount("test", 0, 0, 2, 2, 1, 0)
      assertThat(run.isFailed)
        .describedAs("The task must fail when a test failed in a repetition")
        .isTrue()
    }
  }

  /**
   * The JUnit 4 tests run on the JUnit Platform through the Vintage engine.
   */
  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test Vintage tests repeat`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      appendText("build.gradle", """
        |dependencies {
        |  testImplementation 'junit:junit:4.13.2'
        |  testRuntimeOnly 'org.junit.vintage:junit-vintage-engine'
        |}
      """.trimMargin())
      writeText("src/test/java/org/example/LegacyTest.java", """
        |package org.example;
        |import org.junit.Test;
        |public class LegacyTest {
        |  @Test
        |  public void test() {}
        |}
      """.trimMargin())

      executeTasks(":test", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

      assertTestViewTree {
        assertNode("LegacyTest") {
          assertNode("test")
          assertNode("test")
          assertNode("test")
        }
      }
    }
  }

  /**
   * Each Gradle version prints the warning and runs the tests once.
   * The init script checks the task and not the Gradle version.
   */
  @ParameterizedTest
  @GradleTestSource(BASE_GRADLE_VERSION, "useJUnit, buildSrc, classpath")
  fun `test a task that cannot repeat runs once with a warning`(gradleVersion: GradleVersion, case: String) {
    when (case) {
      "useJUnit" -> testJunit4Project(gradleVersion) {
        assertRunsOnceWithWarning("org.junit.Test", "gradle.test.repeat.warning.framework")
      }
      "buildSrc" -> testJunitPlatformProject(gradleVersion) {
        writeText("buildSrc/build.gradle", buildScript(gradleVersion, GradleDsl.GROOVY) {
          withJavaPlugin()
          withJUnit4()
        })
        writeText("buildSrc/src/test/java/org/example/BuildSrcTest.java", PASSING_JUNIT4_TEST.replace("AppTest", "BuildSrcTest"))

        val run = executeTasks(":buildSrc:test", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

        assertTestViewTree {
          assertNode("BuildSrcTest") {
            assertNode("test")
          }
        }
        assertThat(run.output)
          .containsOnlyOnce(GradleBundle.message("gradle.test.repeat.warning.framework", ":buildSrc:test"))
        assertThat(run.isFailed).isFalse()
      }
      "classpath" -> testJunitPlatformProject(gradleVersion) {
        appendText("build.gradle", "gradle.taskGraph.whenReady { test.classpath = sourceSets.test.runtimeClasspath }")
        assertRunsOnceWithWarning(jUnitTestAnnotationClass, "gradle.test.repeat.warning.classpath")
      }
      else -> throw IllegalArgumentException("Unknown case: $case")
    }
  }

  /**
   * Gradle 8.1 and earlier load the launcher of the distribution, which is older than 1.10, when no launcher is declared in the build.
   * These versions print the warning and run the tests once.
   * Gradle 8.2 and newer fail the task without a declared launcher.
   */
  @ParameterizedTest
  @GradleTestSource("8.0.2")
  fun `test a launcher older than 1_10 runs once with a warning`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      assertRunsOnceWithWarning(jUnitTestAnnotationClass, "gradle.test.repeat.warning.launcher")
    }
  }

  /**
   * Each Gradle version prints the warning and executes the task again.
   * The init script sets `upToDateWhen` on each test task.
   */
  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test a task that cannot repeat executes again without the run-as-test tag`(gradleVersion: GradleVersion) {
    testJunit4Project(gradleVersion) {
      writeText("src/test/java/org/example/AppTest.java", PASSING_JUNIT4_TEST)
      val warning = GradleBundle.message("gradle.test.repeat.warning.framework", ":test")

      repeat(2) {
        val run = executeTasks(":test", GradleTestRepeatMode.N_TIMES, repeatCount = 3, isRunAsTest = false)

        assertTestViewTree {
          assertNode("AppTest") {
            assertNode("test")
          }
        }
        assertThat(run.output)
          .describedAs("Each run must execute the task and print the warning")
          .containsOnlyOnce(warning)
      }
    }
  }

  /**
   * Gradle 8.1 and newer repeat with the configuration cache.
   */
  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test configuration cache reuse repeats`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      writeText("src/test/java/org/example/AppTest.java", PASSING_TEST)

      for (expectedCacheMessage in listOf("Configuration cache entry stored", "Reusing configuration cache")) {
        val run = executeTasks(":test --configuration-cache", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

        assertThat(run.output).contains(expectedCacheMessage)
        assertTestViewTree {
          assertNode("AppTest") {
            assertNode("test")
            assertNode("test")
            assertNode("test")
          }
        }
      }
    }
  }

  /**
   * With Isolated Projects, Gradle configures the projects in parallel and isolates the init script actions for each project.
   */
  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test N Times repeats the tests of each project with Isolated Projects`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      writeText("gradle.properties", "org.gradle.unsafe.isolated-projects=true")
      appendText("settings.gradle", "\ninclude 'sub'")
      writeText("sub/build.gradle", buildScript(gradleVersion, GradleDsl.GROOVY) {
        withJavaPlugin()
        withJUnit()
      })
      writeText("src/test/java/org/example/AppTest.java", PASSING_TEST)
      writeText("sub/src/test/java/org/example/SubTest.java", PASSING_TEST.replace("AppTest", "SubTest"))

      val run = executeTasks("test", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

      assertTestViewTree {
        assertNode("AppTest") {
          assertNode("test")
          assertNode("test")
          assertNode("test")
        }
        assertNode("SubTest") {
          assertNode("test")
          assertNode("test")
          assertNode("test")
        }
      }
      assertThat(run.output)
        .describedAs("Isolated Projects must be on, and it turns on the configuration cache")
        .contains("Configuration cache entry stored")
      assertThat(run.isFailed)
        .describedAs("Gradle must find no Isolated Projects problem")
        .isFalse()
    }
  }

  /**
   * With configure on demand, Gradle configures only the projects that the requested task needs.
   */
  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test N Times repeats the tests of a project with configure on demand`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      appendText("settings.gradle", "\ninclude 'sub', 'other'")
      writeText("sub/build.gradle", buildScript(gradleVersion, GradleDsl.GROOVY) {
        withJavaPlugin()
        withJUnit()
      })
      writeText("other/build.gradle", "println 'The other project is configured'")
      writeText("sub/src/test/java/org/example/SubTest.java", PASSING_TEST.replace("AppTest", "SubTest"))

      val run = executeTasks(":sub:test --configure-on-demand", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

      assertTestViewTree {
        assertNode("SubTest") {
          assertNode("test")
          assertNode("test")
          assertNode("test")
        }
      }
      assertThat(run.output)
        .describedAs("Configure on demand must be on")
        .doesNotContain("The other project is configured")
    }
  }

  /**
   * The tests of `buildSrc` repeat on Gradle 8.0 and newer, which evaluate the init script in the `buildSrc` build.
   * The tests of an included build that supplies a plugin repeat on Gradle 7.6 and newer.
   */
  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test N Times repeats the tests of buildSrc and of an included plugin build`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      writeText("buildSrc/build.gradle", buildScript(gradleVersion, GradleDsl.GROOVY) {
        withJavaPlugin()
        withJUnit()
      })
      writeText("buildSrc/src/test/java/org/example/BuildSrcTest.java", PASSING_TEST.replace("AppTest", "BuildSrcTest"))

      executeTasks(":buildSrc:test", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

      assertTestViewTree {
        assertNode("BuildSrcTest") {
          assertNode("test")
          assertNode("test")
          assertNode("test")
        }
      }

      prependText("settings.gradle", "pluginManagement { includeBuild 'build-logic' }")
      writeText("build.gradle", buildScript(gradleVersion, GradleDsl.GROOVY) {
        withPlugin("org.example.conv")
        withJavaPlugin()
        withJUnit()
      })
      writeText("build-logic/settings.gradle", "rootProject.name = 'build-logic'")
      writeText("build-logic/build.gradle", buildScript(gradleVersion, GradleDsl.GROOVY) {
        withPlugin("java-gradle-plugin")
        withJUnit()
        withPostfix {
          code("gradlePlugin { plugins { conv { id = 'org.example.conv'; implementationClass = 'org.example.ConvPlugin' } } }")
        }
      })
      writeText("build-logic/src/main/java/org/example/ConvPlugin.java", """
        |package org.example;
        |import org.gradle.api.Plugin;
        |import org.gradle.api.Project;
        |public class ConvPlugin implements Plugin<Project> {
        |  @Override
        |  public void apply(Project project) {}
        |}
      """.trimMargin())
      writeText("build-logic/src/test/java/org/example/BuildLogicTest.java", PASSING_TEST.replace("AppTest", "BuildLogicTest"))

      executeTasks(":build-logic:test", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

      assertTestViewTree {
        assertNode("BuildLogicTest") {
          assertNode("test")
          assertNode("test")
          assertNode("test")
        }
      }
    }
  }

  /**
   * The init script adds the jar after the build script, so the jar stays on the classpath after the assignment.
   */
  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test N Times repeats when the classpath of the test task is assigned in the build script`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      appendText("build.gradle", "test { classpath = sourceSets.test.runtimeClasspath }")
      writeText("src/test/java/org/example/AppTest.java", PASSING_TEST)

      executeTasks(":test", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

      assertTestViewTree {
        assertNode("AppTest") {
          assertNode("test")
          assertNode("test")
          assertNode("test")
        }
      }
    }
  }

  /**
   * A test source set with a `module-info.java` runs on the module path.
   * The interceptor jar stays on the classpath, and the launcher loads the interceptor from there.
   * The launchers 1.10.0 and 1.10.1 have no `uses` declaration for `LauncherInterceptor`, so the build uses JUnit 5.10.2 or later.
   */
  @ParameterizedTest
  @GradleTestSource("7.6.6, $BASE_GRADLE_VERSION")
  fun `test N Times repeats the tests of a named module`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      declareJunitPlatformLauncher(gradleVersion)
      appendText("build.gradle", """
        |dependencies {
        |  testImplementation platform('org.junit:junit-bom:5.10.2')
        |}
      """.trimMargin())
      writeText("src/test/java/module-info.java", TEST_MODULE_INFO)
      writeText("src/test/java/org/example/AppTest.java", """
        |package org.example;
        |import org.junit.jupiter.api.Test;
        |public class AppTest {
        |  @Test
        |  public void test() {
        |    if (!AppTest.class.getModule().isNamed()) {
        |      throw new IllegalStateException("The test class is not in a named module");
        |    }
        |  }
        |}
      """.trimMargin())

      val run = executeTasks(":test", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

      assertTestViewTree {
        assertNode("AppTest") {
          assertNode("test")
          assertNode("test")
          assertNode("test")
        }
      }
      assertThat(run.isFailed)
        .describedAs("The tests must run in a named module")
        .isFalse()
    }
  }

  /**
   * The init script reads the test framework when the task starts, after each `afterEvaluate` block of the build.
   */
  @ParameterizedTest
  @GradleTestSource("7.6.6, $BASE_GRADLE_VERSION")
  fun `test N Times repeats when the test framework is set in afterEvaluate`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      val buildScript = buildScript(gradleVersion, GradleDsl.GROOVY) {
        withJavaPlugin()
        withJUnit()
      }
      assertThat(buildScript).contains("useJUnitPlatform()")
      writeText("build.gradle", buildScript.replace("useJUnitPlatform()", "") + "\nafterEvaluate { test { useJUnitPlatform() } }")
      declareJunitPlatformLauncher(gradleVersion)
      writeText("src/test/java/org/example/AppTest.java", PASSING_TEST)

      executeTasks(":test", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

      assertTestViewTree {
        assertNode("AppTest") {
          assertNode("test")
          assertNode("test")
          assertNode("test")
        }
      }
    }
  }

  /**
   * With `forkEvery`, each test JVM repeats only its own classes, and Until Failure does not leave the first JVM.
   * The init script sets the value to 0 for the run.
   * Each test class fails on its third run when the other class did not run in the same JVM.
   */
  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test a forkEvery value is set to 0 for the run with a warning`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      appendText("build.gradle", "test { forkEvery = 1 }")
      writeText("src/test/java/org/example/Runs.java", """
        |package org.example;
        |import java.util.HashMap;
        |import java.util.Map;
        |public class Runs {
        |  private static final Map<String, Integer> RUNS = new HashMap<>();
        |  public static synchronized void add(String name) {
        |    int runs = RUNS.merge(name, 1, Integer::sum);
        |    if (runs == 3 && RUNS.size() != 2) {
        |      throw new IllegalStateException("The other test class did not run in this JVM");
        |    }
        |  }
        |}
      """.trimMargin())
      for (name in listOf("AppTest", "OtherTest")) {
        writeText("src/test/java/org/example/$name.java", """
          |package org.example;
          |import org.junit.jupiter.api.Test;
          |public class $name {
          |  @Test
          |  public void test() {
          |    Runs.add("$name");
          |  }
          |}
        """.trimMargin())
      }

      val run = executeTasks(":test", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

      assertTestViewTree {
        assertNode("AppTest") {
          assertNode("test")
          assertNode("test")
          assertNode("test")
        }
        assertNode("OtherTest") {
          assertNode("test")
          assertNode("test")
          assertNode("test")
        }
      }
      assertThat(run.output).containsOnlyOnce(GradleBundle.message("gradle.test.repeat.warning.fork.every", ":test"))
      assertThat(run.isFailed)
        .describedAs("One test JVM must run both test classes")
        .isFalse()
    }
  }

  /**
   * The repeat arguments are added when the task starts, after each `doFirst` action of the build.
   * The last value of an argument is the one of the IDE.
   */
  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test N Times repeats when a doFirst action of the build changes the JVM arguments`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      appendText("build.gradle", """
        |test {
        |  doFirst {
        |    jvmArgumentProviders.add({
        |      ['-Djunit.platform.launcher.interceptors.enabled=false']
        |    } as org.gradle.process.CommandLineArgumentProvider)
        |  }
        |}
      """.trimMargin())
      writeText("src/test/java/org/example/AppTest.java", PASSING_TEST)

      executeTasks(":test", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

      assertTestViewTree {
        assertNode("AppTest") {
          assertNode("test")
          assertNode("test")
          assertNode("test")
        }
      }
    }
  }

  /**
   * The jar is added with a lazy file collection, so a later change of the source set classpath stays.
   */
  @ParameterizedTest
  @GradleTestSource("7.6.6, $BASE_GRADLE_VERSION")
  fun `test N Times keeps a classpath added to the source set in afterEvaluate`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      declareJunitPlatformLauncher(gradleVersion)
      appendText("build.gradle", "afterEvaluate { sourceSets.test.runtimeClasspath += files('extra') }")
      writeText("extra/marker.txt", "")
      writeText("src/test/java/org/example/AppTest.java", """
        |package org.example;
        |import org.junit.jupiter.api.Test;
        |public class AppTest {
        |  @Test
        |  public void test() {
        |    if (!System.getProperty("java.class.path").contains("extra")) {
        |      throw new IllegalStateException("The classpath has no extra entry");
        |    }
        |  }
        |}
      """.trimMargin())

      assertThat(executeTasks(":test", GradleTestRepeatMode.ONCE).isFailed)
        .describedAs("Without Repeat, the test JVM has the classpath entry of the build")
        .isFalse()

      val run = executeTasks(":test", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

      assertTestViewTree {
        assertNode("AppTest") {
          assertNode("test")
          assertNode("test")
          assertNode("test")
        }
      }
      assertThat(run.isFailed)
        .describedAs("The test JVM must have the classpath entry of the build")
        .isFalse()
    }
  }

  /**
   * A filter that leaves a worker with no test must end the run, also in Until Stopped.
   * Gradle can then report the empty selection.
   */
  @ParameterizedTest
  @GradleTestSource(BASE_GRADLE_VERSION, "UNTIL_FAILURE, UNTIL_SUCCESS, UNTIL_STOPPED")
  fun `test a run ends when no test of the worker matches the filter`(gradleVersion: GradleVersion, repeatMode: String) {
    testJunitPlatformProject(gradleVersion) {
      appendText("build.gradle", "test { useJUnitPlatform { excludeTags 'excluded' } }")
      writeText("src/test/java/org/example/AppTest.java", """
        |package org.example;
        |import org.junit.jupiter.api.Tag;
        |import org.junit.jupiter.api.Test;
        |public class AppTest {
        |  @Test
        |  @Tag("excluded")
        |  public void test() {}
        |}
      """.trimMargin())

      val run = executeTasks(":test", GradleTestRepeatMode.valueOf(repeatMode))

      assertThat(run.output)
        .describedAs("The task must start, and no test is executed")
        .contains("> Task :test")
        .doesNotContain("AppTest > test")
    }
  }

  /**
   * Below Gradle 7.6 the IJ test logger reports the test events. From 7.6 the Tooling API reports them.
   */
  @ParameterizedTest
  @GradleTestSource("6.9.4, 7.6.6")
  fun `test a check configuration with a stored mode repeats the tests of the test task`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      declareJunitPlatformLauncher(gradleVersion)
      writeText("src/test/java/org/example/AppTest.java", PASSING_TEST)

      executeTasks(":check", GradleTestRepeatMode.N_TIMES, repeatCount = 3, isRunAsTest = false)

      assertTestViewTree {
        assertNode("AppTest") {
          assertNode("test")
          assertNode("test")
          assertNode("test")
        }
      }
    }
  }

  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test a stored mode without the run-as-test tag repeats on each run`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      writeText("src/test/java/org/example/AppTest.java", PASSING_TEST)

      repeat(2) {
        executeTasks(":test", GradleTestRepeatMode.N_TIMES, repeatCount = 3, isRunAsTest = false)

        assertTestViewTree {
          assertNode("AppTest") {
            assertNode("test")
            assertNode("test")
            assertNode("test")
          }
        }
      }
    }
  }

  /**
   * The init script adds the property when the task starts, and only for a task that can repeat.
   */
  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test a task that cannot repeat runs with interceptors off`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      appendText("build.gradle", "gradle.taskGraph.whenReady { test.classpath = sourceSets.test.runtimeClasspath }")
      writeText("src/test/java/org/example/AppTest.java", INTERCEPTORS_OFF_TEST)

      val run = executeTasks(":test", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

      assertTestViewTree {
        assertNode("AppTest") {
          assertNode("test")
        }
      }
      assertThat(run.isFailed)
        .describedAs("The test JVM must not have the interceptors property")
        .isFalse()
    }
  }

  /**
   * A launcher of a test loads the interceptor, and the interceptor does not repeat during a repetition.
   * JUnit loads a service with the context class loader, so the test sets it to the new class loader.
   */
  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test a nested launcher executes its test once for each repetition`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      appendText("build.gradle", """
        |dependencies {
        |  testImplementation 'org.junit.platform:junit-platform-launcher'
        |}
        |test { exclude 'org/example/inner/**' }
      """.trimMargin())
      writeText("src/test/java/org/example/inner/InnerTest.java", """
        |package org.example.inner;
        |import org.junit.jupiter.api.Test;
        |public class InnerTest {
        |  public static int runs = 0;
        |  @Test
        |  public void test() {
        |    runs++;
        |  }
        |}
      """.trimMargin())
      writeText("src/test/java/org/example/NestedRunner.java", """
        |package org.example;
        |import org.example.inner.InnerTest;
        |import org.junit.platform.engine.discovery.DiscoverySelectors;
        |import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
        |import org.junit.platform.launcher.core.LauncherFactory;
        |public final class NestedRunner {
        |  public static void assertInnerTestRunsOnce() {
        |    InnerTest.runs = 0;
        |    LauncherFactory.create().execute(
        |      LauncherDiscoveryRequestBuilder.request().selectors(DiscoverySelectors.selectClass(InnerTest.class)).build()
        |    );
        |    if (InnerTest.runs != 1) {
        |      throw new IllegalStateException("The inner test ran " + InnerTest.runs + " times");
        |    }
        |  }
        |}
      """.trimMargin())
      writeText("src/test/java/org/example/AppTest.java", """
        |package org.example;
        |import java.io.File;
        |import java.net.URL;
        |import java.net.URLClassLoader;
        |import java.util.ArrayList;
        |import java.util.List;
        |import org.junit.jupiter.api.Test;
        |public class AppTest {
        |  @Test
        |  public void sameClassLoader() {
        |    NestedRunner.assertInnerTestRunsOnce();
        |  }
        |  @Test
        |  public void newClassLoader() throws Exception {
        |    List<URL> urls = new ArrayList<>();
        |    for (String path : System.getProperty("java.class.path").split(File.pathSeparator)) {
        |      urls.add(new File(path).toURI().toURL());
        |    }
        |    try (URLClassLoader loader = new URLClassLoader(urls.toArray(new URL[0]), ClassLoader.getSystemClassLoader().getParent())) {
        |      ClassLoader contextClassLoader = Thread.currentThread().getContextClassLoader();
        |      Thread.currentThread().setContextClassLoader(loader);
        |      try {
        |        loader.loadClass("org.example.NestedRunner").getMethod("assertInnerTestRunsOnce").invoke(null);
        |      }
        |      finally {
        |        Thread.currentThread().setContextClassLoader(contextClassLoader);
        |      }
        |    }
        |  }
        |}
      """.trimMargin())

      executeTasks(":test", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

      assertTestViewTree {
        assertNode("AppTest") {
          assertNode("sameClassLoader")
          assertNode("sameClassLoader")
          assertNode("sameClassLoader")
          assertNode("newClassLoader")
          assertNode("newClassLoader")
          assertNode("newClassLoader")
        }
      }
      assertTestEventCount("sameClassLoader", 0, 0, 3, 3, 0, 0)
      assertTestEventCount("newClassLoader", 0, 0, 3, 3, 0, 0)
    }
  }

  /**
   * Without the stop file, `PassingTest` fails after 1000 repetitions.
   */
  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test Until Failure stops the other worker of the task`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      appendText("build.gradle", "test { maxParallelForks = 2 }")
      writeText("src/test/java/org/example/FailingTest.java", """
        |package org.example;
        |import org.junit.jupiter.api.Test;
        |public class FailingTest {
        |  private static int repetition = 0;
        |  @Test
        |  public void failing() throws java.io.IOException {
        |    java.nio.file.Files.write(java.nio.file.Paths.get("build/worker-failing"), System.getProperty("org.gradle.test.worker").getBytes());
        |    repetition++;
        |    if (repetition == 2) {
        |      throw new IllegalStateException("repetition " + repetition);
        |    }
        |  }
        |}
      """.trimMargin())
      writeText("src/test/java/org/example/PassingTest.java", """
        |package org.example;
        |import org.junit.jupiter.api.Test;
        |public class PassingTest {
        |  private static int repetition = 0;
        |  @Test
        |  public void passing() throws InterruptedException, java.io.IOException {
        |    java.nio.file.Files.write(java.nio.file.Paths.get("build/worker-passing"), System.getProperty("org.gradle.test.worker").getBytes());
        |    Thread.sleep(10);
        |    repetition++;
        |    if (repetition > 1000) {
        |      throw new IllegalStateException("The worker did not stop");
        |    }
        |  }
        |}
      """.trimMargin())

      executeTasks(":test --max-workers=2", GradleTestRepeatMode.UNTIL_FAILURE)

      assertThat(projectNioPath.resolve("build/worker-failing"))
        .describedAs("The two test classes must run in two workers")
        .content().isNotEqualTo(projectNioPath.resolve("build/worker-passing").readText())
      assertThat(getTestNode("FailingTest").children)
        .describedAs("The worker of FailingTest must stop at the failing repetition")
        .hasSize(2)
      assertThat(getTestNode("PassingTest").children)
        .describedAs("The worker of PassingTest must stop after the failure in the other worker")
        .isNotEmpty()
        .noneMatch { it.isDefect }
    }
  }

  /**
   * `FailingTest` waits in its first repetition until `PassingTest` passed, so the success of the other worker comes first.
   */
  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test Until Success continues a failing worker after the other worker passed`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      appendText("build.gradle", "test { maxParallelForks = 2 }")
      writeText("src/test/java/org/example/FailingTest.java", """
        |package org.example;
        |import org.junit.jupiter.api.Test;
        |public class FailingTest {
        |  private static int repetition = 0;
        |  @Test
        |  public void failing() throws InterruptedException, java.io.IOException {
        |    repetition++;
        |    for (int i = 0; repetition == 1 && i < 6000 && !new java.io.File("build/passing").exists(); i++) {
        |      Thread.sleep(10);
        |    }
        |    if (repetition == 1 && !new java.io.File("build/passing").exists()) {
        |      new java.io.File("build/timeout").createNewFile();
        |    }
        |    if (repetition < 3) {
        |      throw new IllegalStateException("repetition " + repetition);
        |    }
        |  }
        |}
      """.trimMargin())
      writeText("src/test/java/org/example/PassingTest.java", """
        |package org.example;
        |import org.junit.jupiter.api.Test;
        |public class PassingTest {
        |  @Test
        |  public void passing() throws java.io.IOException {
        |    new java.io.File("build/passing").createNewFile();
        |  }
        |}
      """.trimMargin())

      executeTasks(":test --max-workers=2", GradleTestRepeatMode.UNTIL_SUCCESS)

      assertThat(projectNioPath.resolve("build/timeout"))
        .describedAs("PassingTest must pass before the first repetition of FailingTest ends")
        .doesNotExist()
      assertTestViewTree {
        assertNode("FailingTest") {
          assertNode("failing")
          assertNode("failing")
          assertNode("failing")
        }
        assertNode("PassingTest") {
          assertNode("passing")
        }
      }
    }
  }

  @ParameterizedTest
  @BaseGradleVersionSource
  fun `test N Times repeats the tests of each test task`(gradleVersion: GradleVersion) {
    testJunitPlatformProject(gradleVersion) {
      appendText("build.gradle", """
        |tasks.register('otherTest', Test) {
        |  testClassesDirs = sourceSets.test.output.classesDirs
        |  classpath = sourceSets.test.runtimeClasspath
        |  useJUnitPlatform()
        |}
      """.trimMargin())
      writeText("src/test/java/org/example/AppTest.java", PASSING_TEST)

      executeTasks(":test :otherTest", GradleTestRepeatMode.N_TIMES, repeatCount = 2)

      assertTestEventCount("test", 0, 0, 4, 4, 0, 0)
    }
  }

  private fun assertRunsOnceWithWarning(testAnnotationClass: String, warningKey: String) {
    val warning = GradleBundle.message(warningKey, ":test")
    writeText("src/test/java/org/example/AppTest.java", PASSING_TEST.replace("org.junit.jupiter.api.Test", testAnnotationClass))
    val passingRun = executeTasks(":test", GradleTestRepeatMode.N_TIMES, repeatCount = 3)

    assertTestViewTree {
      assertNode("AppTest") {
        assertNode("test")
      }
    }
    assertThat(passingRun.output).containsOnlyOnce(warning)
    assertThat(passingRun.isFailed).isFalse()

    writeText("src/test/java/org/example/AppTest.java", """
      |package org.example;
      |import $testAnnotationClass;
      |public class AppTest {
      |  @Test
      |  public void test() {
      |    throw new IllegalStateException("failure");
      |  }
      |}
    """.trimMargin())
    val failingRun = executeTasks(":test", GradleTestRepeatMode.UNTIL_SUCCESS)

    assertTestViewTree {
      assertNode("AppTest") {
        assertNode("test")
      }
    }
    assertThat(failingRun.output).containsOnlyOnce(warning)
    assertThat(failingRun.isFailed)
      .describedAs("The task must fail when its test failed")
      .isTrue()
  }

  private fun getTestNode(name: String): AbstractTestProxy {
    return executionEnvironment.testConsole.resultsViewer.root.children.single { it.name == name }
  }

  /**
   * Gradle older than 8.2 loads its own JUnit Platform launcher, which is older than 1.10 and has no `LauncherInterceptor`.
   */
  private fun declareJunitPlatformLauncher(gradleVersion: GradleVersion) {
    if (!isExplicitTestFrameworkRuntimeDeclarationRequired(gradleVersion)) {
      appendText("build.gradle", """
        |dependencies {
        |  testRuntimeOnly 'org.junit.platform:junit-platform-launcher:1.10.0'
        |}
      """.trimMargin())
    }
  }

  private class RepeatRun(val output: String, val isFailed: Boolean)

  private fun executeTasks(
    commandLine: String,
    repeatMode: GradleTestRepeatMode,
    repeatCount: Int = 1,
    isRunAsTest: Boolean = true,
  ): RepeatRun {
    val output = StringBuffer()
    val isFailed = AtomicBoolean()
    val listener = object : ExternalSystemTaskNotificationListener {
      override fun onTaskOutput(id: ExternalSystemTaskId, text: String, outputType: ProcessOutputType) {
        output.append(text)
      }

      override fun onFailure(projectPath: String, id: ExternalSystemTaskId, exception: Exception) {
        isFailed.set(true)
      }
    }
    Disposer.newDisposable().use { disposable ->
      ExternalSystemProgressNotificationManager.getInstance().addNotificationListener(listener, disposable)
      val runnerSettings = executionFixture.createRunnerSettings(commandLine, isRunAsTest)
      // GradleRunConfiguration inherits a raw LocatableConfigurationBase, so Kotlin erases the generic putUserData.
      val runConfiguration: UserDataHolder = runnerSettings.configuration as GradleRunConfiguration
      runConfiguration.putUserData(GradleExecutionSettings.TEST_REPEAT_MODE_KEY, repeatMode)
      runConfiguration.putUserData(GradleExecutionSettings.TEST_REPEAT_COUNT_KEY, repeatCount)
      val environment = executionFixture.createExecutionEnvironment(runnerSettings, isDebug = false)
      executionFixture.execute(environment)
    }
    return RepeatRun(output.toString(), isFailed.get())
  }

  companion object {
    private const val INTERCEPTORS_OFF_TEST = """
      |package org.example;
      |import org.junit.jupiter.api.Test;
      |public class AppTest {
      |  @Test
      |  public void test() {
      |    String value = String.valueOf(System.getProperty("junit.platform.launcher.interceptors.enabled"));
      |    if (!value.equals("null")) {
      |      throw new IllegalStateException("junit.platform.launcher.interceptors.enabled is " + value);
      |    }
      |  }
      |}
    """.trimMargin()

    private const val PASSING_TEST = """
      |package org.example;
      |import org.junit.jupiter.api.Test;
      |public class AppTest {
      |  @Test
      |  public void test() {}
      |}
    """.trimMargin()

    private const val TEST_MODULE_INFO = """
      |module org.example.tests {
      |  requires org.junit.jupiter.api;
      |  opens org.example to org.junit.platform.commons;
      |}
    """.trimMargin()

    private val PASSING_JUNIT4_TEST = PASSING_TEST.replace("org.junit.jupiter.api.Test", "org.junit.Test")
  }
}
