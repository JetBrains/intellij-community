/*
 * Copyright 2000-2018 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.compiler;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.DependencyScope;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.TempDirTestFixture;
import com.intellij.testFramework.fixtures.impl.TempDirTestFixtureImpl;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.Chunk;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class ModuleCompilerUtilTest {
  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture = heavyJavaCodeInsightFixture("");
  private TempDirTestFixture myTempDirTestFixture;

  @BeforeEach
  void setUp() throws Exception {
    myTempDirTestFixture = new TempDirTestFixtureImpl();
    myTempDirTestFixture.setUp();
  }

  @AfterEach
  void tearDown() throws Exception {
    myTempDirTestFixture.tearDown();
  }

  @Test
  public void testNoCyclicDependencies() throws IOException {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    Project myProject = fixture.getProject();
    Module a = fixture.createModule("a");
    Module b = fixture.createModule("b");
    PsiTestUtil.addSourceRoot(a, myTempDirTestFixture.findOrCreateDir("a-main"));
    PsiTestUtil.addSourceRoot(a, myTempDirTestFixture.findOrCreateDir("a-tests"), true);
    PsiTestUtil.addSourceRoot(b, myTempDirTestFixture.findOrCreateDir("b-main"));
    PsiTestUtil.addSourceRoot(b, myTempDirTestFixture.findOrCreateDir("b-tests"), true);
    ModuleRootModificationUtil.addDependency(a, b);
    assertThat(ModuleCompilerUtil.getCyclicDependencies(myProject, Arrays.asList(a, b))).isEmpty();
  }

  @Test
  public void testDoNotReportTestsCyclesIncludedIntoProductionCycles() throws IOException {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    Project myProject = fixture.getProject();
    Module a = fixture.createModule("a");
    Module b = fixture.createModule("b");
    PsiTestUtil.addSourceRoot(a, myTempDirTestFixture.findOrCreateDir("a-main"));
    PsiTestUtil.addSourceRoot(a, myTempDirTestFixture.findOrCreateDir("a-tests"), true);
    PsiTestUtil.addSourceRoot(b, myTempDirTestFixture.findOrCreateDir("b-main"));
    PsiTestUtil.addSourceRoot(b, myTempDirTestFixture.findOrCreateDir("b-tests"), true);
    ModuleRootModificationUtil.addDependency(a, b);
    ModuleRootModificationUtil.addDependency(b, a);
    List<Chunk<ModuleSourceSet>> cycles = ModuleCompilerUtil.getCyclicDependencies(myProject, Arrays.asList(a, b));
    assertEquals(1, cycles.size());
  }

  @Test
  public void testIgnoreEmptySourceSets() throws IOException {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    Project myProject = fixture.getProject();
    Module a = fixture.createModule("a");
    Module b = fixture.createModule("b");
    PsiTestUtil.addSourceRoot(a, myTempDirTestFixture.findOrCreateDir("a-main"));
    PsiTestUtil.addSourceRoot(b, myTempDirTestFixture.findOrCreateDir("b-main"));
    PsiTestUtil.addSourceRoot(b, myTempDirTestFixture.findOrCreateDir("b-tests"), true);
    ModuleRootModificationUtil.addDependency(a, b);
    ModuleRootModificationUtil.addDependency(b, a, DependencyScope.TEST, false);
    assertThat(ModuleCompilerUtil.getCyclicDependencies(myProject, Arrays.asList(a, b))).isEmpty();
  }
}