// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage;

import com.intellij.coverage.analysis.CoverageInfoCollector;
import com.intellij.coverage.analysis.CoverageSummaryTestUtil;
import com.intellij.coverage.analysis.PackageAnnotator;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.compiler.CompilerMessage;
import com.intellij.openapi.compiler.CompilerMessageCategory;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.PsiFile;
import com.intellij.rt.coverage.data.ClassData;
import com.intellij.rt.coverage.data.LineData;
import com.intellij.rt.coverage.data.ProjectData;
import com.intellij.testFramework.CompilerTester;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.pathInProjectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class CoverageAnnotatorIntegrationTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private static final TestFixture<Module> moduleFixture =
    moduleFixture(projectFixture, pathInProjectFixture(projectFixture, Path.of("main.iml")), false, JavaModuleType.getModuleType().getId());

  private static CompilerTester myCompilerTester;

  private static String getTestContentRoot() {
    return VfsUtilCore.pathToUrl(PluginPathManager.getPluginHomePath("coverage") + "/testData/annotator");
  }

  @BeforeAll
  static void setUp() throws Exception {
    Module module = moduleFixture.get();
    ModuleRootModificationUtil.updateModel(module,
                                           model -> {
                                             ContentEntry contentEntry = model.addContentEntry(getTestContentRoot());
                                             contentEntry.addSourceFolder(getTestContentRoot() + "/src", false);
                                             contentEntry.addSourceFolder(getTestContentRoot() + "/src1", false);
                                             contentEntry.addSourceFolder(getTestContentRoot() + "/test", true);
                                           });
    IdeaTestUtil.setProjectLanguageLevel(projectFixture.get(), LanguageLevel.JDK_11);
    myCompilerTester = new CompilerTester(module);
    List<CompilerMessage> compilerMessages = myCompilerTester.rebuild();
    assertEquals(Set.of(), compilerMessages.stream()
                                .filter(message -> message.getCategory() == CompilerMessageCategory.ERROR)
                                .collect(Collectors.toSet()));
  }

  @AfterAll
  static void tearDown() {
    if (myCompilerTester != null) {
      myCompilerTester.tearDown();
      myCompilerTester = null;
    }
  }

  @Test
  public void testExcludeEverythingFromCoverage() {
    JavaCoverageEngine engine = new JavaCoverageEngine() {
      @Override
      public boolean acceptedByFilters(@NotNull PsiFile psiFile, @NotNull CoverageSuitesBundle suite) {
        // PsiFile check is too slow while a report loading. Rely on exclude patterns instead for java
        return false;
      }
    };
    var excludePatterns = new String[]{"*"};
    var coverageSuite = new JavaCoverageSuite(
      "", new DefaultCoverageFileProvider(""), null, excludePatterns, 0,
      false, false, false, new IDEACoverageRunner(), engine, projectFixture.get());
    CoverageSuitesBundle suite = new CoverageSuitesBundle(coverageSuite) {
      @NotNull
      @Override
      public ProjectData getCoverageData() {
        return new ProjectData() {
          @Override
          public ClassData getClassData(String name) {
            throw new RuntimeException("No classes are accepted by filter");
          }
        };
      }
    };
    CoverageSummaryTestUtil.build(suite, projectFixture.get(), new CoverageInfoCollector() {
      @Override
      public void addClass(String classQualifiedName, PackageAnnotator.ClassCoverageInfo classCoverageInfo, VirtualFile sourceFile) {
        fail("No classes are accepted by filter");
      }
    });
  }

  @Test
  public void testMultipleSourceRoots() {
    CoverageSuitesBundle suite = new CoverageSuitesBundle(new JavaCoverageSuite(new JavaCoverageEngine())) {
      @NotNull
      @Override
      public ProjectData getCoverageData() {
        return new ProjectData() {
          @Override
          public ClassData getClassData(String name) {
            ClassData data = new ClassData(name);
            LineData lineData = new LineData(1, "foo");
            lineData.setHits(1);
            data.registerMethodSignature(lineData);
            LineData lineData1 = new LineData(2, "bar");
            data.registerMethodSignature(lineData1);
            data.setLines(new LineData[] {lineData, lineData1});
            return data;
          }
        };
      }
    };
    JavaCoverageSuite javaCoverageSuite = (JavaCoverageSuite)suite.getSuites()[0];
    javaCoverageSuite.setIncludeFilters(new String[]{"p.*"});
    Map<VirtualFile, PackageAnnotator.PackageCoverageInfo> dirs = new HashMap<>();
    CoverageSummaryTestUtil.build(suite, projectFixture.get(), new CoverageInfoCollector() {
      @Override
      public void addSourceDirectory(VirtualFile virtualFile,
                                     PackageAnnotator.PackageCoverageInfo packageCoverageInfo) {
        dirs.put(virtualFile, packageCoverageInfo);
      }
    });

    assertEquals(2, dirs.size());
    for (PackageAnnotator.PackageCoverageInfo coverageInfo : dirs.values()) {
      assertTrue(coverageInfo instanceof PackageAnnotator.DirCoverageInfo);
      assertEquals(1, coverageInfo.coveredClassCount);
      assertEquals(1, coverageInfo.coveredLineCount);
      assertEquals(1, coverageInfo.coveredMethodCount);
    }
  }
}
