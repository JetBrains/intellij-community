// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.util;

import com.intellij.gradle.testFramework.annotations.BaseGradleVersionSource;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType;
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil;
import com.intellij.openapi.externalSystem.util.ExternalSystemContentRootContributor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.gradle.util.GradleVersion;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.plugins.gradle.util.GradleImportingTestFixtureKt.gradleImportingTestFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@ParameterizedClass
@BaseGradleVersionSource({})
public class GradleContentRootContributorTest {
  private final TestFixture<GradleImportingTestFixture> gradleFixture;

  public GradleContentRootContributorTest(GradleVersion gradleVersion) {
    gradleFixture = gradleImportingTestFixture(gradleVersion);
  }

  @Test
  public void testContentRoots() {
    GradleImportingTestFixture gradle = gradleFixture.get();
    gradle.createProjectSubFile("settings.gradle", "include('submodule')");
    gradle.createProjectSubFile("submodule/build.gradle", "apply plugin:'java'");

    gradle.importProject(
      "apply plugin: 'java'\n" +
      "sourceSets { main { java { srcDirs 'java2/mySrc/' } } }");

    List<ExternalSystemSourceType> systemSourceTypes = ContainerUtil.map(ExternalSystemSourceType.values(), (v) -> v);

    check(
      "project",
      systemSourceTypes,
      Pair.create(".gradle", ExternalSystemSourceType.EXCLUDED),
      Pair.create("build", ExternalSystemSourceType.EXCLUDED),
      Pair.create("src/test/java", ExternalSystemSourceType.TEST),
      Pair.create("src/test/resources", ExternalSystemSourceType.TEST_RESOURCE),
      Pair.create("src/main/java", ExternalSystemSourceType.SOURCE),
      Pair.create("src/main/resources", ExternalSystemSourceType.RESOURCE),
      Pair.create("java2/mySrc", ExternalSystemSourceType.SOURCE)
    );

    check(
      "project",
      List.of(ExternalSystemSourceType.SOURCE),
      Pair.create("src/main/java", ExternalSystemSourceType.SOURCE),
      Pair.create("java2/mySrc", ExternalSystemSourceType.SOURCE)
    );

    check(
      "project.submodule",
      systemSourceTypes,
      Pair.create("submodule/.gradle", ExternalSystemSourceType.EXCLUDED),
      Pair.create("submodule/build", ExternalSystemSourceType.EXCLUDED),
      Pair.create("submodule/src/test/java", ExternalSystemSourceType.TEST),
      Pair.create("submodule/src/test/resources", ExternalSystemSourceType.TEST_RESOURCE),
      Pair.create("submodule/src/main/java", ExternalSystemSourceType.SOURCE),
      Pair.create("submodule/src/main/resources", ExternalSystemSourceType.RESOURCE)
    );
  }

  private void check(@NotNull String moduleName,
                     Collection<ExternalSystemSourceType> sourceTypes,
                     Pair<String, ExternalSystemSourceType>... expected) {
    Module module = ReadAction.compute(() -> ModuleManager.getInstance(gradleFixture.get().getProject()).findModuleByName(moduleName));
    assertNotNull(module, moduleName);
    Collection<ExternalSystemContentRootContributor.ExternalContentRoot> contentRoots =
      ExternalSystemApiUtil.getExternalProjectContentRoots(module, sourceTypes);

    String projectRootPath = gradleFixture.get().getProjectRoot().getPath();
    List<Pair<String, ExternalSystemSourceType>> map = ContainerUtil.map(
      contentRoots,
      it -> Pair.create(FileUtil.getRelativePath(projectRootPath, FileUtil.toSystemIndependentName(it.getPath().toString()), '/'),
                        it.getRootType()));

    assertThat(map).containsExactlyInAnyOrder(expected);
  }
}