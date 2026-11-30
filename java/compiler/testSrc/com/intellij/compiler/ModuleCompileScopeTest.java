// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.roots.DependencyScope;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.roots.OrderEnumerationHandler;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.compiler.CompilerTestFixture.assertNoOutput;
import static com.intellij.compiler.CompilerTestFixture.assertOutput;
import static com.intellij.compiler.CompilerTestFixture.getOutputDir;
import static com.intellij.compiler.CompilerTestFixtureKt.compilerTestFixture;
import static com.intellij.util.io.TestFileSystemBuilder.fs;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class ModuleCompileScopeTest {
  private final TestFixture<CompilerTestFixture> compilerFixture = compilerTestFixture();
  private CompilerTestFixture myFixture;

  @BeforeEach
  void setUpFixture() {
    myFixture = compilerFixture.get();
  }

  @Test
  public void testCompileFile() {
    VirtualFile a = myFixture.createFile("src/A.java", "class A{}");
    myFixture.createFile("src/B.java", "class B{}");
    Module module = myFixture.addModule("a", a.getParent());
    myFixture.compile(true, a);
    assertOutput(module, fs().file("A.class"));
    myFixture.make(module);
    assertOutput(module, fs().file("A.class").file("B.class"));
    myFixture.assertModulesUpToDate();
  }

  @Test
  public void testForceCompileUpToDateFile() {
    VirtualFile a = myFixture.createFile("src/A.java", "class A{}");
    Module module = myFixture.addModule("a", a.getParent());
    myFixture.make(module);
    assertOutput(module, fs().file("A.class"));
    final VirtualFile output = StandardFileSystems.local().refreshAndFindFileByPath(getOutputDir(module).getAbsolutePath());
    assertNotNull(output);
    final VirtualFile classFile = output.findChild("A.class");
    assertNotNull(classFile);
    myFixture.deleteFile(classFile);
    myFixture.make(module);
    assertOutput(module, fs());
    myFixture.compile(true, a);
    assertOutput(module, fs().file("A.class"));
    myFixture.assertModulesUpToDate();
  }

  @Test
  public void testForceCompileUpToDateFileAndDoNotCompileResources() {
    VirtualFile a = myFixture.createFile("src/A.java", "class A{}");
    myFixture.createFile("src/res.properties", "aaa=bbb");
    Module module = myFixture.addModule("a", a.getParent());
    myFixture.make(module);
    assertOutput(module, fs().file("A.class").file("res.properties"));
    final VirtualFile output = StandardFileSystems.local().refreshAndFindFileByPath(getOutputDir(module).getAbsolutePath());
    assertNotNull(output);
    final VirtualFile classFile = output.findChild("A.class");
    assertNotNull(classFile);
    final VirtualFile resOutputFile = output.findChild("res.properties");
    assertNotNull(resOutputFile);
    final File resourceOutputIoFile = new File(resOutputFile.getPath());
    final long resStampBefore = resourceOutputIoFile.lastModified();
    myFixture.deleteFile(classFile);
    myFixture.make(module);
    assertOutput(module, fs().file("res.properties"));
    myFixture.compile(true, a);
    assertOutput(module, fs().file("A.class").file("res.properties"));
    final long resStampAfter = resourceOutputIoFile.lastModified();
    assertEquals(resStampBefore, resStampAfter);
    myFixture.assertModulesUpToDate();
  }

  @Test
  public void testForceCompileResourcesAndDoNotCompileSourceFiles() {
    VirtualFile a = myFixture.createFile("src/A.java", "class A{}");
    VirtualFile b = myFixture.createFile("res/res.properties", "aaa=bbb");
    Module module = myFixture.addModule("a", a.getParent(), null, b.getParent());
    myFixture.make(module);
    assertOutput(module, fs().file("A.class").file("res.properties"));
    final VirtualFile output = StandardFileSystems.local().refreshAndFindFileByPath(getOutputDir(module).getAbsolutePath());
    assertNotNull(output);
    final VirtualFile classFile = output.findChild("A.class");
    assertNotNull(classFile);
    final VirtualFile resOutputFile = output.findChild("res.properties");
    assertNotNull(resOutputFile);
    final File classOutputIoFile = new File(classFile.getPath());
    final long classStampBefore = classOutputIoFile.lastModified();

    myFixture.deleteFile(resOutputFile);
    myFixture.changeFile(a, "class A { }"); // touch java source
    assertOutput(module, fs().file("A.class"));
    myFixture.compile(true, b);

    assertOutput(module, fs().file("A.class").file("res.properties"));
    final long classStampAfter = classOutputIoFile.lastModified();
    assertEquals(classStampBefore, classStampAfter, "Java source should not be recompiled");
  }

  @Test
  public void testForceCompileUpToDateFileAndDoNotCompileDependentTestClass() {
    VirtualFile a = myFixture.createFile("src/A.java", "class A{ public static void foo(int param) {} }");
    final String bText = "class B { void bar() {A.foo(10);}}";
    VirtualFile b = myFixture.createFile("testSrc/B.java", bText);
    Module module = myFixture.addModule("a", a.getParent(), b.getParent(), null);
    myFixture.make(module);
    assertOutput(module, fs().file("A.class"), false);
    assertOutput(module, fs().file("B.class"), true);
    final VirtualFile output = StandardFileSystems.local().refreshAndFindFileByPath(getOutputDir(module, false).getAbsolutePath());
    assertNotNull(output);
    final VirtualFile testOutput = StandardFileSystems.local().refreshAndFindFileByPath(getOutputDir(module, true).getAbsolutePath());
    assertNotNull(testOutput);
    final VirtualFile classFile = output.findChild("A.class");
    assertNotNull(classFile);
    final VirtualFile testClassFile = testOutput.findChild("B.class");
    assertNotNull(testClassFile);
    myFixture.deleteFile(classFile);
    myFixture.deleteFile(testClassFile);
    myFixture.make(module);
    assertOutput(module, fs());
    myFixture.changeFile(b, bText + "  "); // touch b

    myFixture.compile(true, a);
    assertOutput(module, fs().file("A.class"), false);
    assertOutput(module, fs(), true);  // make sure B is not compiled, even if it is modified
  }

  @Test
  public void testMakeProductionClassesOnly() {
    final String aText = "class A{ public static void foo(int param) {} }";
    VirtualFile a = myFixture.createFile("src/A.java", aText);
    final String bText = "class B { void bar() {A.foo(10);}}";
    VirtualFile b = myFixture.createFile("testSrc/B.java", bText);
    Module module = myFixture.addModule("a", a.getParent(), b.getParent(), null);
    myFixture.make(module);
    assertOutput(module, fs().file("A.class"), false);
    assertOutput(module, fs().file("B.class"), true);
    final VirtualFile output = StandardFileSystems.local().refreshAndFindFileByPath(getOutputDir(module, false).getAbsolutePath());
    assertNotNull(output);
    final VirtualFile testOutput = StandardFileSystems.local().refreshAndFindFileByPath(getOutputDir(module, true).getAbsolutePath());
    assertNotNull(testOutput);
    final VirtualFile classFile = output.findChild("A.class");
    assertNotNull(classFile);
    final VirtualFile testClassFile = testOutput.findChild("B.class");
    assertNotNull(testClassFile);
    myFixture.deleteFile(classFile);
    myFixture.deleteFile(testClassFile);
    myFixture.changeFile(a, aText + "  "); // touch a
    myFixture.changeFile(b, bText + "  "); // touch b

    myFixture.make(myFixture.getCompilerManager().createModulesCompileScope(new Module[] {module}, false, false, false));
    assertOutput(module, fs().file("A.class"), false);
    assertOutput(module, fs(), true); // make sure B is not compiled, even if it is modified
  }

  @Test
  public void testDoNotCompileDependentTests() {
    Disposable extDisposable = Disposer.newDisposable();

    // emulate behavior for maven-imported projects
    OrderEnumerationHandler.EP_NAME.getPoint().registerExtension(new OrderEnumerationHandler.Factory() {
      private static final OrderEnumerationHandler HANDLER = new OrderEnumerationHandler() {
        @Override
        public boolean shouldIncludeTestsFromDependentModulesToTestClasspath() {
          return false;
        }
      };

      @Override
      public boolean isApplicable(@NotNull Module module) {
        return true;
      }

      @Override
      public @NotNull OrderEnumerationHandler createHandler(@NotNull Module module) {
        return HANDLER;
      }
    }, extDisposable);

    try {
      String aText = "class A{ public static void foo(int param) {} }";
      VirtualFile a = myFixture.createFile("m1/src/A.java", aText);
      String bText = "class B { void bar() {A.foo(10);}}";
      VirtualFile b = myFixture.createFile("m1/testSrc/B.java", bText);
      Module m1 = myFixture.addModule("m1", a.getParent(), b.getParent(), null);

      String bm2Text = "class BM2{}";
      VirtualFile fileBM2 = myFixture.createFile("m2/src/BM2.java", bm2Text);
      String testBM2Text = "class TestBM2{}";
      VirtualFile fileTestBM2 = myFixture.createFile("m2/testSrc/TestBM2.java", testBM2Text);
      Module m2 = myFixture.addModule("m2", fileBM2.getParent(), fileTestBM2.getParent(), null);

      ModuleRootModificationUtil.addDependency(m1, m2);
      myFixture.make(m1, m2);

      assertOutput(m1, fs().file("A.class"), false);
      assertOutput(m1, fs().file("B.class"), true);
      assertOutput(m2, fs().file("BM2.class"), false);
      assertOutput(m2, fs().file("TestBM2.class"), true);

      VirtualFile outputM1 = StandardFileSystems.local().refreshAndFindFileByPath(getOutputDir(m1, false).getAbsolutePath());
      assertNotNull(outputM1);
      final VirtualFile testOutputM1 = StandardFileSystems.local().refreshAndFindFileByPath(getOutputDir(m1, true).getAbsolutePath());
      assertNotNull(testOutputM1);
      VirtualFile classFileM1 = outputM1.findChild("A.class");
      assertNotNull(classFileM1);
      VirtualFile testClassFileM1 = testOutputM1.findChild("B.class");
      assertNotNull(testClassFileM1);
      myFixture.deleteFile(classFileM1);
      myFixture.deleteFile(testClassFileM1);
      myFixture.changeFile(a, aText + "  "); // touch a
      myFixture.changeFile(b, bText + "  "); // touch b

      VirtualFile outputM2 = StandardFileSystems.local().refreshAndFindFileByPath(getOutputDir(m2, false).getAbsolutePath());
      assertNotNull(outputM2);
      VirtualFile testOutputM2 = StandardFileSystems.local().refreshAndFindFileByPath(getOutputDir(m2, true).getAbsolutePath());
      assertNotNull(testOutputM2);
      VirtualFile classFileM2 = outputM2.findChild("BM2.class");
      assertNotNull(classFileM2);
      VirtualFile testClassFileM2 = testOutputM2.findChild("TestBM2.class");
      assertNotNull(testClassFileM2);
      myFixture.deleteFile(classFileM2);
      myFixture.deleteFile(testClassFileM2);
      myFixture.changeFile(fileBM2, bm2Text + "  "); // touch fileBM2
      myFixture.changeFile(fileTestBM2, testBM2Text + "  some error"); // touch fileTestBM2, so it won't compile

      myFixture.make(myFixture.getCompilerManager().createModulesCompileScope(new Module[] {m1}, true, true, true));
      assertOutput(m1, fs().file("A.class"), false);
      assertOutput(m1, fs().file("B.class"), true);
      assertOutput(m2, fs().file("BM2.class"), false);
      assertOutput(m2, fs(), true); // make sure TestBM2 is not compiled, even if it is modified
    }
    finally {
      Disposer.dispose(extDisposable);
    }
  }

  @Test
  public void testCompileProductionOnTestsDependency() {
    Disposable extDisposable = Disposer.newDisposable();

    // emulate behavior for maven-imported projects
    OrderEnumerationHandler.EP_NAME.getPoint().registerExtension(new OrderEnumerationHandler.Factory() {
      private static final OrderEnumerationHandler HANDLER = new OrderEnumerationHandler() {
        @Override
        public boolean shouldIncludeTestsFromDependentModulesToTestClasspath() {
          return false;
        }

        @Override
        public boolean shouldProcessDependenciesRecursively() {
          return false;
        }
      };

      @Override
      public boolean isApplicable(@NotNull Module module) {
        return true;
      }

      @Override
      public @NotNull OrderEnumerationHandler createHandler(@NotNull Module module) {
        return HANDLER;
      }
    }, extDisposable);

    try {
      //String aText = "class A{ String msg = TestBM2.message; public static void foo(int param) {} }";
      String aText = "class A{ public static void foo(int param) {} }";
      VirtualFile a = myFixture.createFile("m1/src/A.java", aText);
      String bText = "class B { void bar() {A.foo(10);}}";
      VirtualFile b = myFixture.createFile("m1/testSrc/B.java", bText);
      Module m1 = myFixture.addModule("m1", a.getParent(), b.getParent(), null);

      String testBM2Text = "class TestBM2{public static final String message =\"hello\";}";
      VirtualFile fileTestBM2 = myFixture.createFile("m2/testSrc/TestBM2.java", testBM2Text);
      Module m2 = myFixture.addModule("m2", null, fileTestBM2.getParent(), null);

      ModuleRootModificationUtil.addDependency(m1, m2, DependencyScope.COMPILE, false /* exported */, true /* productionOnTests */);
      myFixture.make(m1, m2);

      assertOutput(m1, fs().file("A.class"), false);
      assertOutput(m1, fs().file("B.class"), true);
      assertOutput(m2, fs().file("TestBM2.class"), true);

      VirtualFile outputM1 = StandardFileSystems.local().refreshAndFindFileByPath(getOutputDir(m1, false).getAbsolutePath());
      assertNotNull(outputM1);
      final VirtualFile testOutputM1 = StandardFileSystems.local().refreshAndFindFileByPath(getOutputDir(m1, true).getAbsolutePath());
      assertNotNull(testOutputM1);
      VirtualFile classFileM1 = outputM1.findChild("A.class");
      assertNotNull(classFileM1);
      VirtualFile testClassFileM1 = testOutputM1.findChild("B.class");
      assertNotNull(testClassFileM1);
      myFixture.deleteFile(classFileM1);
      myFixture.deleteFile(testClassFileM1);
      myFixture.changeFile(a, aText + "  "); // touch a
      myFixture.changeFile(b, bText + "  some error"); // touch b so it won't compile

      VirtualFile testOutputM2 = StandardFileSystems.local().refreshAndFindFileByPath(getOutputDir(m2, true).getAbsolutePath());
      assertNotNull(testOutputM2);
      VirtualFile testClassFileM2 = testOutputM2.findChild("TestBM2.class");
      assertNotNull(testClassFileM2);
      myFixture.deleteFile(testClassFileM2);
      myFixture.changeFile(fileTestBM2, testBM2Text + "  "); // touch fileTestBM2

      // The module scope should not contain tests from m1, because includeTests = false.
      // Despite on that, it should contain tests from m2, because productionOnTests = true for the module dependency m1 --> m2
      myFixture.make(myFixture.getCompilerManager().createModulesCompileScope(new Module[] {m1}, true /*includeDeps*/, true, false /* include tests */));
      assertOutput(m1, fs().file("A.class"), false);
      assertOutput(m1, fs(), true);
      assertOutput(m2, fs().file("TestBM2.class"), true); // make sure TestBM2 from dependent module is compiled, because it has been included in the compile scope
    }
    finally {
      Disposer.dispose(extDisposable);
    }
  }

  @Test
  public void testMakeTwoModules() {
    VirtualFile file1 = myFixture.createFile("m1/src/A.java", "class A{}");
    Module m1 = myFixture.addModule("m1", file1.getParent());
    VirtualFile file2 = myFixture.createFile("m2/src/B.java", "class B{}");
    Module m2 = myFixture.addModule("m2", file2.getParent());
    myFixture.make(m1);
    assertOutput(m1, fs().file("A.class"));
    assertNoOutput(m2);
    myFixture.make(m2);
    assertOutput(m2, fs().file("B.class"));
    myFixture.assertModulesUpToDate();
  }

  @Test
  public void testMakeDependentModules() {
    VirtualFile file1 = myFixture.createFile("main/src/A.java", "class A{}");
    Module main = myFixture.addModule("main", file1.getParent());
    VirtualFile file2 = myFixture.createFile("dep/src/B.java", "class B{}");
    Module dep = myFixture.addModule("dep", file2.getParent());
    ModuleRootModificationUtil.addDependency(main, dep);
    myFixture.makeWithDependencies(false, main);
    assertOutput(main, fs().file("A.class"));
    assertOutput(dep, fs().file("B.class"));
  }

  @Test
  public void testDoNotIncludeRuntimeDependenciesToCompileScope() {
    VirtualFile file1 = myFixture.createFile("main/src/A.java", "class A{}");
    Module main = myFixture.addModule("main", file1.getParent());
    VirtualFile file2 = myFixture.createFile("dep/src/B.java", "class B{}");
    Module dep = myFixture.addModule("dep", file2.getParent());
    ModuleRootModificationUtil.addDependency(main, dep, DependencyScope.RUNTIME, false);
    myFixture.makeWithDependencies(false, main);
    assertOutput(main, fs().file("A.class"));
    assertNoOutput(dep);
    myFixture.make(dep);
    assertOutput(dep, fs().file("B.class"));
    myFixture.assertModulesUpToDate();
  }

  @Test
  public void testIncludeRuntimeDependenciesToCompileScope() {
    VirtualFile file1 = myFixture.createFile("main/src/A.java", "class A{}");
    Module main = myFixture.addModule("main", file1.getParent());
    VirtualFile file2 = myFixture.createFile("dep/src/B.java", "class B{}");
    Module dep = myFixture.addModule("dep", file2.getParent());
    ModuleRootModificationUtil.addDependency(main, dep, DependencyScope.RUNTIME, false);
    myFixture.makeWithDependencies(true, main);
    assertOutput(main, fs().file("A.class"));
    assertOutput(dep, fs().file("B.class"));
    myFixture.assertModulesUpToDate();
  }

  @Test
  public void testExcludedFile() {
    VirtualFile a = myFixture.createFile("src/a/A.java", "package a; class A{}");
    myFixture.createFile("src/b/B.java", "package b; class B{}");
    Module m = myFixture.addModule("m", a.getParent().getParent());
    PsiTestUtil.addExcludedRoot(m, a.getParent());
    myFixture.make(m);
    assertOutput(m, fs().dir("b").file("B.class"));

    myFixture.changeFile(a);
    myFixture.make(m);
    assertOutput(m, fs().dir("b").file("B.class"));

    myFixture.rebuild();
    assertOutput(m, fs().dir("b").file("B.class"));
  }

  @Test
  public void testFileUnderIgnoredFolder() {
    VirtualFile src = myFixture.createFile("src/A.java", "class A{}").getParent();
    Module m = myFixture.addModule("m", src);
    myFixture.make(m);
    assertOutput(m, fs().file("A.class"));

    VirtualFile b = myFixture.createFile("src/CVS/B.java", "package CVS; class B{}");
    myFixture.make(m);
    assertOutput(m, fs().file("A.class"));

    myFixture.changeFile(b);
    myFixture.make(m);
    assertOutput(m, fs().file("A.class"));

    myFixture.rebuild();
    assertOutput(m, fs().file("A.class"));
  }
}
