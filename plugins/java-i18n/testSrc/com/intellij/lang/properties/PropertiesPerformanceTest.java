// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.lang.properties;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.JavaRecursiveElementWalkingVisitor;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiLiteralExpression;
import com.intellij.psi.PsiReference;
import com.intellij.psi.impl.source.resolve.reference.ReferenceProvidersRegistry;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.HeavyTestHelper;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.junit5.StressTestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightSubFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@PerformanceUnitTest
@StressTestApplication
public class PropertiesPerformanceTest {
  private static final String TEST_DATA_PATH = PluginPathManager.getPluginHomePath("java-i18n") + "/testData/performance/";

  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture =
    heavyJavaCodeInsightSubFixture("propertiesPerformanceFixture", context -> new HeavyJavaCodeInsightFixture(context, TEST_DATA_PATH) {
      @Override
      protected void setUp() {
        super.setUp();
        ReferenceProvidersRegistry.getInstance();
      }

      @Override
      protected @NotNull Module createMainModule() {
        String root = TEST_DATA_PATH + getTestName(true);
        VirtualFile tempProjectRootDir = HeavyTestHelper.createTestProjectStructure(null, root, createTempVirtualDir().toNioPath(), false);
        runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitAllDocuments());
        Module module = loadAllModulesUnder(tempProjectRootDir);
        return module != null ? module : super.createMainModule();
      }
    });

  @Test
  public void testTypingInBigFile() {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    Project project = fixture.getProject();
    fixture.configureByFile(fixture.getTestName(true) + "/File1.properties");
    Benchmark.newBenchmark(fixture.getTestName(false), () -> runInEdtAndWait(() -> {
      fixture.type(' ');
      PsiDocumentManager.getInstance(project).commitDocument(fixture.getEditor().getDocument());
      fixture.backspace();
      PsiDocumentManager.getInstance(project).commitDocument(fixture.getEditor().getDocument());
    })).start();
  }

  @Test
  public void testResolveManyLiterals() throws IOException {
    final PsiClass aClass = generateTestFiles();
    assertNotNull(aClass);
    Benchmark.newBenchmark(heavyFixture.get().getTestName(false), () -> ReadAction.runBlocking(() -> aClass.accept(new JavaRecursiveElementWalkingVisitor() {
      @Override
      public void visitLiteralExpression(@NotNull PsiLiteralExpression expression) {
        PsiReference[] references = expression.getReferences();
        for (PsiReference reference : references) {
          reference.resolve();
        }
      }
    }))).start();
  }

  private PsiClass generateTestFiles() throws IOException {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    Project project = fixture.getProject();
    final VirtualFile[] sourceRoots = ModuleRootManager.getInstance(fixture.getModule()).getSourceRoots();
    assertTrue(sourceRoots.length > 0);
    final String src = sourceRoots[0].getPath();
    String className = "PropRef";

    try (FileWriter classWriter = new FileWriter(new File(src, className + ".java"))) {
      classWriter.write("class " + className + "{");
      for (int f = 0; f < 100; f++) {
        try (FileWriter writer = new FileWriter(new File(src, "prop" + f + ".properties"))) {
          for (int i = 0; i < 10; i++) {
            String key = "prop." + f + ".number." + i;
            writer.write(key + "=" + key + "\n");
            classWriter.write("String s_" + f + "_" + i + "=\"" + key + "\";\n");
          }
        }
      }
      classWriter.write("}");
    }

    VirtualFile virtualFile = StandardFileSystems.local().refreshAndFindFileByPath(src);
    assertNotNull(virtualFile, src);
    virtualFile.refresh(false, true);
    IndexingTestUtil.waitUntilIndexesAreReady(project);

    return ReadAction.computeBlocking(() -> {
      final PsiClass aClass = fixture.getJavaFacade().findClass(className, GlobalSearchScope.allScope(project));
      assert aClass != null;
      PsiDocumentManager.getInstance(project).getDocument(aClass.getContainingFile());

      aClass.accept(new JavaRecursiveElementWalkingVisitor() {
        @Override
        public void visitLiteralExpression(@NotNull PsiLiteralExpression expression) {
          //noinspection ResultOfMethodCallIgnored
          expression.getNode();
        }
      });
      for (int f = 0; f < 100; f++) {
        for (int i = 0; i < 10; i++) {
          String key = "prop." + f + ".number." + i;
          PropertiesImplUtil.findPropertiesByKey(project, key);
        }
      }

      return aClass;
    });
  }
}
