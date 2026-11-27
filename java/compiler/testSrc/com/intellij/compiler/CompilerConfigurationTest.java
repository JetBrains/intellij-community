// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler;

import com.intellij.compiler.server.CompilerConfigurationUtils;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.module.ModuleGroupTestsKt;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.module.ModuleType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.project.ProjectKt;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jdom.JDOMException;
import org.jetbrains.jps.model.java.compiler.ProcessorConfigProfile;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static com.intellij.testFramework.assertions.Assertions.assertThat;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class CompilerConfigurationTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  @Test
  public void testUpdateTargetLevelOnModuleRename() {
    Module module = createModule("foo");
    getConfiguration().setBytecodeTargetLevel(module, "1.6");

    ModuleGroupTestsKt.renameModule(module, "bar");

    assertEquals("1.6", getConfiguration().getBytecodeTargetLevel(module));
  }

  @Test
  public void testLoadState() throws IOException, JDOMException {
    Module module = createModule("foo");
    CompilerConfigurationImpl configuration = getConfiguration();
    configuration.setBytecodeTargetLevel(module, "1.6");
    assertThat(configuration.getState()).isEqualTo("""
                                                     <state>
                                                       <bytecodeTargetLevel>
                                                         <module name="foo" target="1.6" />
                                                       </bytecodeTargetLevel>
                                                     </state>""");

    configuration.loadState(JDOMUtil.load("""
                                            <state>
                                              <bytecodeTargetLevel>
                                                <module name="foo" target="1.7" />
                                              </bytecodeTargetLevel>
                                            </state>"""));

    assertThat(configuration.getBytecodeTargetLevel(module)).isEqualTo("1.7");
  }

  @Test
  public void testUpdateOptionsOnModuleRename() {
    Module module = createModule("foo");
    List<String> options = Arrays.asList("-nowarn");
    getConfiguration().setAdditionalOptions(module, options);

    ModuleGroupTestsKt.renameModule(module, "bar");

    assertEquals(options, getConfiguration().getAdditionalOptions(module));
  }

  @Test
  public void testUpdateAnnotationsProfilesOnModuleRename() {
    Module module = createModule("foo");
    ProcessorConfigProfile profile = getConfiguration().addNewProcessorProfile("foo");
    profile.addModuleName("foo");
    assertSame(profile, getConfiguration().getAnnotationProcessingConfiguration(module));

    ModuleGroupTestsKt.renameModule(module, "bar");

    ProcessorConfigProfile newProfile = getConfiguration().getAnnotationProcessingConfiguration(module);
    assertNotNull(newProfile);
    assertThat(newProfile.getModuleNames()).containsExactly("bar");
  }

  @Test
  public void testDefaultParallelCompilationOptionIsAutomatic() {
    assertEquals(ParallelCompilationOption.AUTOMATIC, getConfiguration().getParallelCompilationOption());
  }

  @Test
  public void testDefaultParallelCompilationOptionDoesNotChangeXml() {
    CompilerConfigurationImpl configuration = getConfiguration();

    assertNotNull(configuration.getParallelCompilationOption());
    assertThat(configuration.getState()).isEqualTo("<state />");
  }

  @Test
  public void testChangedInOldWayParallelCompilationOptionChangesXml() {
    CompilerConfigurationImpl configuration = getConfiguration();

    configuration.setParallelCompilationEnabled(true);

    assertEquals(ParallelCompilationOption.ENABLED, configuration.getParallelCompilationOption());
    assertThat(configuration.getState()).isEqualTo(
     """
     <state>
       <option name="PARALLEL_COMPILATION_OPTION" value="Enabled" />
     </state>"""
    );

    configuration.setParallelCompilationEnabled(false);

    assertEquals(ParallelCompilationOption.DISABLED, configuration.getParallelCompilationOption());
    assertThat(configuration.getState()).isEqualTo(
     """
     <state>
       <option name="PARALLEL_COMPILATION_OPTION" value="Disabled" />
     </state>"""
    );

  }

  @Test
  public void testChangedInNewWayParallelCompilationOptionChangesXml() {
    CompilerConfigurationImpl configuration = getConfiguration();

    configuration.setParallelCompilationOption(ParallelCompilationOption.ENABLED);

    assertEquals(ParallelCompilationOption.ENABLED, configuration.getParallelCompilationOption());
    assertThat(configuration.getState()).isEqualTo(
     """
     <state>
       <option name="PARALLEL_COMPILATION_OPTION" value="Enabled" />
     </state>""");

    configuration.setParallelCompilationOption(ParallelCompilationOption.AUTOMATIC);

    assertEquals(ParallelCompilationOption.AUTOMATIC, configuration.getParallelCompilationOption());
    assertThat(configuration.getState()).isEqualTo(
     """
     <state>
       <option name="PARALLEL_COMPILATION_OPTION" value="Automatic" />
     </state>""");

    configuration.setParallelCompilationOption(ParallelCompilationOption.DISABLED);

    assertEquals(ParallelCompilationOption.DISABLED, configuration.getParallelCompilationOption());
    assertThat(configuration.getState()).isEqualTo(
     """
     <state>
       <option name="PARALLEL_COMPILATION_OPTION" value="Disabled" />
     </state>""");
  }

  @Test
  public void testParallelCompilationOptionMapToBoolean() {
    CompilerConfiguration configuration = getConfiguration();

    configuration.setParallelCompilationOption(ParallelCompilationOption.ENABLED);

    assertTrue(configuration.isParallelCompilationEnabled());

    configuration.setParallelCompilationOption(ParallelCompilationOption.AUTOMATIC);

    assertEquals(configuration.isParallelCompilationEnabled(), CompilerConfigurationUtils.isParallelCompilationAllowedWithCurrentSpecs());

    configuration.setParallelCompilationOption(ParallelCompilationOption.DISABLED);

    assertFalse(configuration.isParallelCompilationEnabled());
  }

  private CompilerConfigurationImpl getConfiguration() {
    return (CompilerConfigurationImpl)CompilerConfiguration.getInstance(projectFixture.get());
  }

  /**
   * Creates an empty module {@code moduleName} in the project directory, as {@code HeavyPlatformTestCase.createModule} does.
   */
  private Module createModule(String moduleName) {
    Project project = projectFixture.get();
    Path moduleFile = ProjectKt.getStateStore(project).getProjectBasePath().resolve(moduleName + ".iml");
    Module module = WriteAction.computeAndWait(() -> ModuleManager.getInstance(project).newModule(moduleFile, ModuleType.EMPTY.getId()));
    IndexingTestUtil.waitUntilIndexesAreReady(project);
    return module;
  }
}
