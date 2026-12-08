// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.coverage;

import com.intellij.execution.Executor;
import com.intellij.execution.configurations.ModuleBasedConfiguration;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.RunConfigurationModule;
import com.intellij.execution.configurations.RunConfigurationOptions;
import com.intellij.execution.configurations.RunProfileState;
import com.intellij.execution.configurations.SimpleJavaParameters;
import com.intellij.execution.configurations.UnknownConfigurationType;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.target.java.JavaTargetParameter;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.options.SettingsEditor;
import com.intellij.openapi.project.IntelliJProjectUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.junit5.RegistryKey;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtilRt;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;

@TestApplication
public class JaCoCoRunnerTest {
  private final TestFixture<Project> projectFixture = projectFixture();
  private final TestFixture<Module> moduleFixture = moduleFixture(projectFixture, "main");

  @Test
  public void excludeIncludePatterns() {
    SimpleJavaParameters javaParameters = new SimpleJavaParameters();
    new JaCoCoCoverageRunner().appendCoverageArgument("a", null, new String[]{"org.*", "com.*"}, javaParameters, true, true, null, null);
    Assertions.assertTrue(Pattern.compile("-javaagent:(.*)jacocoagent(.*).jar=destfile=a,append=false,excludes=org\\.\\*:com\\.\\*")
                        .matcher(String.join("", javaParameters.getTargetDependentParameters().toLocalParameters())).matches());
  }

  @Test
  public void includeAndExcludePatterns() {
    JavaTargetParameter parameter = new JaCoCoCoverageRunner().createArgumentTargetValue("jacocoagent.jar",
                                                                                        "coverage.exec",
                                                                                        new String[]{"foo.*", "bar.Baz"},
                                                                                        new String[]{"org.*"});
    Assertions.assertEquals("-javaagent:jacocoagent.jar=destfile=coverage.exec,append=false,includes=foo.*:bar.Baz,excludes=org.*",
                        parameter.toLocalParameter());
  }

  @Test
  @RegistryKey(key = "idea.jacoco.collect.coverage.for.classes.with.no.location", value = "[on|off|intellij*]")
  public void ordinaryProjectKeepsDefaultOptions() {
    assertCoverageArguments(projectFixture.get(), null, "destfile=coverage.exec,append=false");
    assertCoverageArguments(projectFixture.get(), ArrayUtilRt.EMPTY_STRING_ARRAY, "destfile=coverage.exec,append=false");
    assertCoverageArguments(projectFixture.get(), new String[]{"org.*"}, "destfile=coverage.exec,append=false,excludes=org.*");
  }

  @Test
  @RegistryKey(key = "idea.jacoco.collect.coverage.for.classes.with.no.location", value = "[on|off|intellij*]")
  public void nullProjectKeepsDefaultOptions() {
    assertCoverageArguments(null, null, "destfile=coverage.exec,append=false");
    assertCoverageArguments(null, ArrayUtilRt.EMPTY_STRING_ARRAY, "destfile=coverage.exec,append=false");
  }

  @Test
  @RegistryKey(key = "idea.jacoco.collect.coverage.for.classes.with.no.location", value = "[on*|off|intellij]")
  public void onIncludesClassesWithoutLocationInOrdinaryProject() {

    assertCoverageArguments(projectFixture.get(), new String[]{"org.*"},
                            "destfile=coverage.exec,append=false,inclnolocationclasses=true,excludes=org.*");
  }

  @Test
  @RegistryKey(key = "idea.jacoco.collect.coverage.for.classes.with.no.location", value = "[on*|off|intellij]")
  public void onIncludesClassesWithoutLocationWithoutProject() {

    assertCoverageArguments(null, null, "destfile=coverage.exec,append=false,inclnolocationclasses=true");
  }

  @Test
  @RegistryKey(key = "idea.jacoco.collect.coverage.for.classes.with.no.location", value = "[on*|off|intellij]")
  public void onIncludesClassesWithoutLocationInIntelliJProject() {
    IntelliJProjectUtil.markAsIntelliJPlatformProject(projectFixture.get(), true);

    assertCoverageArguments(projectFixture.get(), null, "destfile=coverage.exec,append=false,inclnolocationclasses=true");
  }

  @Test
  @RegistryKey(key = "idea.jacoco.collect.coverage.for.classes.with.no.location", value = "[on|off*|intellij]")
  public void offKeepsDefaultOptionsInOrdinaryProjectAndWithoutProject() {

    assertCoverageArguments(projectFixture.get(), null, "destfile=coverage.exec,append=false");
    assertCoverageArguments(null, null, "destfile=coverage.exec,append=false");
  }

  @Test
  public void intelliJProjectPreservesUserExcludes() {
    IntelliJProjectUtil.markAsIntelliJPlatformProject(projectFixture.get(), true);
    var excludePatterns = new String[]{"org.*"};

    assertCoverageArguments(projectFixture.get(), excludePatterns,
                            "destfile=coverage.exec,append=false,inclnolocationclasses=true,excludes=org.*");
    Assertions.assertArrayEquals(new String[]{"org.*"}, excludePatterns);
  }

  @Test
  public void intelliJProjectOmitsExcludesWithoutUserPatterns() {
    IntelliJProjectUtil.markAsIntelliJPlatformProject(projectFixture.get(), true);

    assertCoverageArguments(projectFixture.get(), null,
                            "destfile=coverage.exec,append=false,inclnolocationclasses=true");
  }

  @Test
  public void intelliJProjectOmitsExcludesWithEmptyUserPatterns() {
    IntelliJProjectUtil.markAsIntelliJPlatformProject(projectFixture.get(), true);

    assertCoverageArguments(projectFixture.get(), ArrayUtilRt.EMPTY_STRING_ARRAY,
                            "destfile=coverage.exec,append=false,inclnolocationclasses=true");
  }

  @Test
  @RegistryKey(key = "idea.jacoco.collect.coverage.for.classes.with.no.location", value = "[on|off*|intellij]")
  public void preserveUserExcludesWhenClassesWithNoLocationAreIgnored() {
    IntelliJProjectUtil.markAsIntelliJPlatformProject(projectFixture.get(), true);

    assertCoverageArguments(projectFixture.get(), new String[]{"org.*"}, "destfile=coverage.exec,append=false,excludes=org.*");
  }

  @Test
  @RegistryKey(key = "idea.jacoco.collect.coverage.for.classes.with.no.location", value = "[on|off*|intellij]")
  public void omitExcludesWhenClassesWithNoLocationAreIgnored() {
    IntelliJProjectUtil.markAsIntelliJPlatformProject(projectFixture.get(), true);
    for (String[] excludePatterns : new String[][]{null, ArrayUtilRt.EMPTY_STRING_ARRAY}) {
      assertCoverageArguments(projectFixture.get(), excludePatterns, "destfile=coverage.exec,append=false");
    }
  }

  private static void assertCoverageArguments(@Nullable Project project, String @Nullable [] excludePatterns, String expectedOptions) {
    var javaParameters = new SimpleJavaParameters();
    new JaCoCoCoverageRunner().appendCoverageArgument("coverage.exec", null, excludePatterns, javaParameters, true, true, null, project);
    String argument = String.join("", javaParameters.getTargetDependentParameters().toLocalParameters());

    Assertions.assertTrue(Pattern.compile("-javaagent:.*jacocoagent.*\\.jar=" + Pattern.quote(expectedOptions)).matcher(argument).matches(), argument);
  }

  @Test
  @RegistryKey(key = "idea.jacoco.collect.coverage.for.classes.with.no.location", value = "[on|off*|intellij]")
  public void argFileHoldsAgentInDynamicVmOptionsMode() {
    SimpleJavaParameters parameters = ArgFileCommandLines.argFileParameters();
    new JaCoCoCoverageRunner().appendCoverageArgument("coverage.exec", null, null, parameters, true, true, null, projectFixture.get());

    ArgFileCommandLine result = ArgFileCommandLines.build(parameters);

    Pattern agent = Pattern.compile("-javaagent:.*jacocoagent.*\\.jar=destfile=.*coverage\\.exec,append=false");
    Assertions.assertTrue(result.getArgFileLines().stream().anyMatch(line -> agent.matcher(line).matches()),
                          String.valueOf(result.getArgFileLines()));
    Assertions.assertTrue(result.getCommandLine().stream().noneMatch(line -> line.startsWith("-javaagent:")),
                          String.valueOf(result.getCommandLine()));
  }

  @Test
  public void modulesFollowRunConfigurationModuleDependencies() {
    Module dependency = createModule("dependency");
    ModuleRootModificationUtil.addDependency(moduleFixture.get(), dependency);
    TestModuleBasedConfiguration configuration = new TestModuleBasedConfiguration(projectFixture.get(), moduleFixture.get());

    Assertions.assertEquals(List.of(moduleFixture.get(), dependency), BaseCoverageSuite.getRelatedModules(configuration));
  }

  @Test
  public void canBeLoadedAcceptsJaCoCoExecReport() {
    File report = new File(PluginPathManager.getPluginHomePath("coverage"), "testData/simple/simple$foo_in_simple.exec");

    Assertions.assertTrue(new JaCoCoCoverageRunner().canBeLoaded(report.toPath()));
  }

  @Test
  public void canBeLoadedRejectsInvalidReport(@TempDir Path tempDir) throws IOException {
    File report = Files.createTempFile(tempDir, "invalid-jacoco", ".exec").toFile();
    FileUtil.writeToFile(report, "not a jacoco report".getBytes(StandardCharsets.UTF_8));

    Assertions.assertFalse(new JaCoCoCoverageRunner().canBeLoaded(report.toPath()));
  }

  private @NotNull Module createModule(@NotNull String moduleName) {
    Project project = projectFixture.get();
    return WriteAction.computeAndWait(() -> ModuleManager.getInstance(project).newNonPersistentModule(moduleName, ""));
  }

  private static final class TestModuleBasedConfiguration
    extends ModuleBasedConfiguration<RunConfigurationModule, RunConfigurationOptions> {

    private TestModuleBasedConfiguration(@NotNull Project project, @NotNull Module module) {
      super("test", new RunConfigurationModule(project), UnknownConfigurationType.getInstance().getConfigurationFactories()[0]);
      setModule(module);
    }

    @Override
    public @NotNull Collection<Module> getValidModules() {
      return getAllModules();
    }

    @Override
    public @NotNull SettingsEditor<? extends RunConfiguration> getConfigurationEditor() {
      throw new UnsupportedOperationException();
    }

    @Override
    public RunProfileState getState(@NotNull Executor executor, @NotNull ExecutionEnvironment environment) {
      return null;
    }
  }
}
