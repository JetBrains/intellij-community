// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.tooling.builder;

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.gradle.tooling.model.DomainObjectSet;
import org.gradle.tooling.model.idea.IdeaModule;
import org.gradle.tooling.model.idea.IdeaProject;
import org.jetbrains.plugins.gradle.frameworkSupport.buildscript.GradleBuildScriptBuilder;
import org.jetbrains.plugins.gradle.frameworkSupport.settingsScript.GradleSettingScriptBuilder;
import org.jetbrains.plugins.gradle.model.web.WebConfiguration;
import org.jetbrains.plugins.gradle.service.modelAction.GradleIdeaModelHolder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import java.util.Arrays;
import java.util.List;

import static org.jetbrains.plugins.gradle.model.web.WebConfiguration.WarModel;
import static org.jetbrains.plugins.gradle.tooling.builder.GradleModelBuilderFixtures.gradleModelBuilderFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Vladislav.Soroka
 */
@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
public class WebConfigurationBuilderImplTest {

  private final TestFixture<GradleModelBuilderTestFixture> modelBuilderFixture;

  public WebConfigurationBuilderImplTest(String gradleVersion) {
    modelBuilderFixture = gradleModelBuilderFixture(gradleVersion);
  }

  @Test
  public void testWarManifestContent() {
    GradleModelBuilderTestFixture modelBuilder = modelBuilderFixture.get();
    // Use a non-default charset (UTF-16) to verify custom encoding
    modelBuilder.createProjectFile("build.gradle", GradleBuildScriptBuilder.create(modelBuilder.getGradleVersion(), false)
      .applyPlugin("war")
      .addPostfix("""
          war {
            manifestContentCharset = 'UTF-16'
            manifest {
              attributes 'Implementation-Title': 'Test Application'
            }
          }"""
      )
      .generate()
    );

    GradleIdeaModelHolder models = modelBuilder.runBuildAction(WebConfiguration.class);

    DomainObjectSet<? extends IdeaModule> ideaModules = models.getRootModel(IdeaProject.class).getModules();
    assertEquals(1, ideaModules.size());
    IdeaModule ideaModule = ideaModules.iterator().next();

    WebConfiguration webConfiguration = models.getProjectModel(ideaModule, WebConfiguration.class);
    assertNotNull(webConfiguration);
    assertEquals(1, webConfiguration.getWarModels().size());
    WarModel warModel = webConfiguration.getWarModels().getFirst();

    String manifestContent = warModel.getManifestContent();
    assertNotNull(manifestContent, "Manifest content should not be null");
    assertTrue(manifestContent.contains("Implementation-Title: Test Application"), "Manifest content should contain the Implementation-Title attribute");
  }

  @Test
  public void testDefaultWarModel() {
    GradleModelBuilderTestFixture modelBuilder = modelBuilderFixture.get();
    modelBuilder.createProjectFile("settings.gradle", GradleSettingScriptBuilder.create(modelBuilder.getGradleVersion(), false)
      .include("project")
      .generate()
    );
    modelBuilder.createProjectFile("project/build.gradle", "");
    modelBuilder.createProjectFile("build.gradle", GradleBuildScriptBuilder.create(modelBuilder.getGradleVersion(), false)
      .applyPlugin("war")
      .addPostfix("""
          configurations { moreLibs }
          war {
            from('src/rootContent') { into 'bar' }
            webInf { from 'src/additionalWebInf' } // adds a file-set to the WEB-INF dir.
            exclude 'excl'
            classpath fileTree('additionalLibs') // adds a file-set to the WEB-INF/lib dir.
            classpath configurations.moreLibs // adds a configuration to the WEB-INF/lib dir.
            webXml = file('src/someWeb.xml') // copies a file to WEB-INF/web.xml
            classpath file('src/bbb')
          }"""
      )
      .generate()
    );

    GradleIdeaModelHolder models = modelBuilder.runBuildAction(WebConfiguration.class);

    DomainObjectSet<? extends IdeaModule> ideaModules = models.getRootModel(IdeaProject.class).getModules();
    assertEquals(2, ideaModules.size());
    IdeaModule ideaModule = ContainerUtil.find(ideaModules, it -> it.getName().equals("testDefaultWarModel"));
    assertNotNull(ideaModule);

    WebConfiguration webConfiguration = models.getProjectModel(ideaModule, WebConfiguration.class);
    assertEquals(1, webConfiguration.getWarModels().size());
    WarModel warModel = webConfiguration.getWarModels().getFirst();

    String webAppDirPath = FileUtil.toSystemIndependentName(warModel.getWebAppDir().getAbsolutePath());
    assertTrue(webAppDirPath.endsWith("src/main/webapp"), "Expect");

    List<String> webResources = ContainerUtil.map(warModel.getWebResources(), it -> it.getFile().getName());
    assertEquals(Arrays.asList("MANIFEST.MF", "additionalWebInf", "rootContent"), webResources);
  }
}
