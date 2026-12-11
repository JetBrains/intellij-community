// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.util;

import com.intellij.gradle.testFramework.annotations.BaseGradleVersionSource;
import com.intellij.ide.actions.CreateDirectoryCompletionContributor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.psi.PsiManager;
import com.intellij.util.containers.ContainerUtil;
import org.gradle.util.GradleVersion;
import org.jetbrains.jps.model.java.JavaResourceRootType;
import org.jetbrains.jps.model.java.JavaSourceRootType;
import org.jetbrains.jps.model.module.JpsModuleSourceRootType;
import org.jetbrains.plugins.gradle.GradleDirectoryCompletionContributor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.plugins.gradle.util.GradleImportingTestFixtureKt.gradleImportingTestFixture;

@TestApplication
@ParameterizedClass
@BaseGradleVersionSource({})
public class GradleDirectoryCompletionContributorTest {
  private final TestFixture<GradleImportingTestFixture> gradleFixture;

  public GradleDirectoryCompletionContributorTest(GradleVersion gradleVersion) {
    gradleFixture = gradleImportingTestFixture(gradleVersion);
  }

  @Test
  public void testVariants() {
    GradleImportingTestFixture gradle = gradleFixture.get();
    gradle.createProjectSubFile("settings.gradle", "include('submodule')");
    VirtualFile submoduleBuild = gradle.createProjectSubFile("submodule/build.gradle", "apply plugin:'java'");

    gradle.importProject(
      "apply plugin: 'java'\n" +
      "sourceSets { main { java { srcDirs 'src/main/java2' } } }");

    check(gradle.getProjectRoot(),
          Pair.create("src/main/java", JavaSourceRootType.SOURCE),
          Pair.create("src/main/resources", JavaResourceRootType.RESOURCE),
          Pair.create("src/main/java2", JavaSourceRootType.SOURCE),
          Pair.create("src/test/java", JavaSourceRootType.TEST_SOURCE),
          Pair.create("src/test/resources", JavaResourceRootType.TEST_RESOURCE));

    check(submoduleBuild.getParent(),
          Pair.create("src/main/java", JavaSourceRootType.SOURCE),
          Pair.create("src/main/resources", JavaResourceRootType.RESOURCE),
          Pair.create("src/test/java", JavaSourceRootType.TEST_SOURCE),
          Pair.create("src/test/resources", JavaResourceRootType.TEST_RESOURCE));
  }

  private void check(VirtualFile dir, Pair<String, JpsModuleSourceRootType<?>>... expected) {
    Collection<CreateDirectoryCompletionContributor.Variant> variants = ReadAction.compute(() -> 
      new GradleDirectoryCompletionContributor().getVariants(PsiManager.getInstance(gradleFixture.get().getProject()).findDirectory(dir))
    );

    List<Pair<String, JpsModuleSourceRootType<?>>> map = ContainerUtil.map(
      variants,
      it -> Pair.create(FileUtil.getRelativePath(dir.getPath(), FileUtil.toSystemIndependentName(it.getPath()), '/'), it.getRootType()));

    assertThat(map).containsExactlyInAnyOrder(expected);
  }
}