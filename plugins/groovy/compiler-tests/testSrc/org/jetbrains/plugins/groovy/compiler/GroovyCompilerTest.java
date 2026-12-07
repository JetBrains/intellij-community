// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.compiler;

import com.intellij.compiler.CompilerConfiguration;
import com.intellij.compiler.ParallelCompilationOption;
import com.intellij.compiler.server.BuildManager;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.Executor;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.impl.DefaultJavaProgramRunner;
import com.intellij.execution.process.ProcessEvent;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.process.ProcessListener;
import com.intellij.execution.process.ProcessOutputType;
import com.intellij.execution.process.ProcessOutputTypes;
import com.intellij.execution.runners.ProgramRunner;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.compiler.CompilerMessage;
import com.intellij.openapi.compiler.CompilerMessageCategory;
import com.intellij.openapi.compiler.options.ExcludeEntryDescription;
import com.intellij.openapi.compiler.options.ExcludesConfiguration;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.options.advanced.AdvancedSettings;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.project.IntelliJProjectConfiguration;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.TestLoggerFactory;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.codehaus.groovy.runtime.DefaultGroovyMethods;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.jps.incremental.groovy.JpsGroovycRunner;
import org.jetbrains.jps.model.java.compiler.ProcessorConfigProfile;
import org.jetbrains.org.objectweb.asm.ClassReader;
import org.jetbrains.org.objectweb.asm.ClassVisitor;
import org.jetbrains.org.objectweb.asm.Opcodes;
import org.jetbrains.plugins.groovy.GroovyProjectDescriptors;
import org.jetbrains.plugins.groovy.RepositoryTestLibrary;
import org.jetbrains.plugins.groovy.TestLibrary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.extension.AfterTestExecutionCallback;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.plugins.groovy.compiler.GroovyCompilerFixturesKt.groovyCompilerFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Groovy compiler tests that each subclass runs with its Groovy library and its compiler.
 */
@TestApplication
public abstract class GroovyCompilerTest {
  protected final TestFixture<GroovyCompilerFixture> compilerFixture = groovyCompilerFixture();

  @RegisterExtension
  final AfterTestExecutionCallback printLogsOnFailure = context -> {
    if (context.getExecutionException().isPresent()) {
      printLogs(getTestStartMessage(context.getRequiredTestClass(), context.getRequiredTestMethod().getName()));
    }
  };

  @BeforeEach
  void setUpGroovyCompilerTest(TestInfo testInfo) throws IOException {
    Files.deleteIfExists(TestLoggerFactory.getTestLogDir().resolve("../log/build-log/build.log"));
    Logger.getInstance(GroovyCompilerTest.class).info(getTestStartMessage(getClass(), testInfo.getTestMethod().orElseThrow().getName()));
    addGroovyLibrary(getModule());
  }

  protected abstract TestLibrary getGroovyLibrary();

  protected final void addGroovyLibrary(Module to) {
    getGroovyLibrary().addTo(to);
  }

  protected final GroovyCompilerFixture getCompiler() {
    return compilerFixture.get();
  }

  protected final JavaCodeInsightTestFixture getFixture() {
    return getCompiler().getFixture();
  }

  protected final Project getProject() {
    return getCompiler().getProject();
  }

  protected final Module getModule() {
    return getCompiler().getModule();
  }

  protected final Disposable getTestRootDisposable() {
    return getCompiler().getTestRootDisposable();
  }

  protected final List<CompilerMessage> make() {
    return getCompiler().make();
  }

  protected final List<CompilerMessage> rebuild() {
    return getCompiler().rebuild();
  }

  protected final List<CompilerMessage> compileModule(Module module) {
    return getCompiler().compileModule(module);
  }

  protected final List<CompilerMessage> compileFiles(VirtualFile... files) {
    return getCompiler().compileFiles(files);
  }

  protected final void touch(VirtualFile file) throws IOException {
    getCompiler().touch(file);
  }

  protected final void setFileText(PsiFile file, String text) throws IOException {
    getCompiler().setFileText(file, text);
  }

  protected final void setFileName(PsiFile file, String name) {
    getCompiler().setFileName(file, name);
  }

  protected final void deleteClassFile(String className) throws IOException {
    getCompiler().deleteClassFile(className);
  }

  protected final @Nullable File findClassFile(String className) {
    return getCompiler().findClassFile(className);
  }

  protected final @Nullable File findClassFile(String className, Module module) {
    return getCompiler().findClassFile(className, module);
  }

  protected final void assertOutput(String className, String output) throws ExecutionException {
    getCompiler().assertOutput(className, output);
  }

  protected final void assertOutput(String className, String output, Module module) throws ExecutionException {
    getCompiler().assertOutput(className, output, module);
  }

  protected final ProcessHandler runProcess(String className, Module module, Class<? extends Executor> executorClass,
                                            ProcessListener listener, ProgramRunner runner) throws ExecutionException {
    return getCompiler().runProcess(className, module, executorClass, listener, runner);
  }

  protected final Module addModule(String name, boolean withSource) {
    return getCompiler().addModule(name, withSource);
  }

  protected final Module addDependentModule() {
    return getCompiler().addDependentModule();
  }

  protected final void setupTestSources() {
    getCompiler().setupTestSources();
  }

  @Test
  public void testPlainGroovy() throws Throwable {
    getFixture().addFileToProject("A.groovy", "println '239'");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
    assertOutput("A", "239");
  }

  @Test
  public void testJavaDependsOnGroovy() throws Throwable {
    getFixture().addClass(
      "public class Foo {" + "public static void main(String[] args) { " + "  System.out.println(new Bar().foo());" + "}" + "}");
    getFixture().addFileToProject("Bar.groovy", "class Bar {" + "  def foo() {" + "    239" + "  }" + "}");
    make();
    assertOutput("Foo", "239");
  }

  @Test
  public void testCorrectFailAndCorrect() throws Exception {
    getFixture().addClass(
      "public class Foo {" + "public static void main(String[] args) { " + "  System.out.println(new Bar().foo());" + "}" + "}");
    final String barText = "class Bar {" + "  def foo() { 239  }" + "}";
    final PsiFile file = getFixture().addFileToProject("Bar.groovy", barText);
    make();
    assertOutput("Foo", "239");

    setFileText(file, "class Bar {}");
    GroovyCompilerFixture.shouldFail(make());

    setFileText(file, barText);
    make();
    assertOutput("Foo", "239");
  }

  @Test
  public void testRenameToJava() throws Throwable {
    getFixture().addClass(
      "public class Foo {" + "public static void main(String[] args) { " + "  System.out.println(new Bar().foo());" + "}" + "}");

    final PsiFile bar =
      getFixture().addFileToProject("Bar.groovy", "public class Bar {" + "public int foo() { " + "  return 239;" + "}" + "}");

    make();
    assertOutput("Foo", "239");

    setFileName(bar, "Bar.java");

    make();
    assertOutput("Foo", "239");
  }

  @Test
  public void testTransitiveJavaDependency() throws Throwable {
    final VirtualFile ifoo = getFixture().addClass("public interface IFoo { int foo(); }").getContainingFile().getVirtualFile();
    getFixture().addClass("public class Foo implements IFoo {" + "  public int foo() { return 239; }" + "}");
    final PsiFile bar = getFixture().addFileToProject("Bar.groovy", "class Bar {" +
                                                                 "Foo foo\n" +
                                                                 "public static void main(String[] args) { " +
                                                                 "  System.out.println(new Foo().foo());" +
                                                                 "}" +
                                                                 "}");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
    assertOutput("Bar", "239");

    touch(ifoo);
    touch(bar.getVirtualFile());

    //assertTrue(assertOneElement(make()).contains("WARNING: Groovyc stub generation failed"));
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
    assertOutput("Bar", "239");
  }

  protected boolean isRebuildExpectedAfterChangeInJavaClassExtendedByGroovy() {
    return false;
  }

  @Test
  public void testTransitiveJavaDependencyThroughGroovy() throws IOException {
    PsiFile iFoo = getFixture().addClass("public class IFoo { void foo() {} }").getContainingFile();
    getFixture().addFileToProject("Foo.groovy", """
      class Foo {
        static IFoo f
        public int foo() { return 239; }
      }
    """);
    PsiFile bar = getFixture().addFileToProject("Bar.groovy", """
      class Bar extends Foo {
        public static void main(String[] args) {
          System.out.println(new Foo().foo());
        }
      }
    """);
    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    touch(iFoo.getVirtualFile());
    touch(bar.getVirtualFile());

    // in 2.4:
    // - the Foo is not well-formed (IFoo doesn't exist), so we throw NCDFE;
    // - NCDFE forces loading Foo class node from Foo.groovy file;
    // - Foo.groovy is added to the current compile session;
    // => no chunk rebuild
    //
    // in 2.5:
    // - the Foo is loaded as decompiled node;
    // - when the Bar stub is being written on the disk, it throws NCDFE when trying to resolve IFoo;
    // => chunk rebuild
    //see also org.codehaus.groovy.control.ClassNodeResolver#tryAsLoaderClassOrScript
    if (isRebuildExpectedAfterChangeInJavaClassExtendedByGroovy()) {
      assertEquals(chunkRebuildMessage("Groovy stub generator"), ContainerUtil.map(make(), CompilerMessage::getMessage));
    } else {
      assertThat(make()).as("Expected zero compilation errors").isEmpty();
    }

  }

  @Test
  public void testTransitiveGroovyDependency() throws Throwable {
    PsiFile foo = getFixture().addFileToProject("Foo.groovy", "class Foo {} ");
    PsiFile bar = getFixture().addFileToProject("Bar.groovy", "class Bar extends Foo {}");
    PsiFile goo = getFixture().addFileToProject("Goo.groovy", "class Goo extends Bar {}");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    touch(foo.getVirtualFile());
    touch(goo.getVirtualFile());
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  @Test
  public void testTransitiveDependencyViaAnnotation() throws IOException {
    PsiFile foo = getFixture().addFileToProject("Foo.groovy", "class Foo {}");
    getFixture().addFileToProject("Bar.groovy", "class Bar { Bar plugin(@DelegatesTo(Foo) c) {} }");
    PsiFile goo = getFixture().addFileToProject("Goo.groovy", "@groovy.transform.CompileStatic class Goo { def x(Bar bar) { bar.plugin {} } }");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    touch(foo.getVirtualFile());
    touch(goo.getVirtualFile());

    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  @Test
  public void testJavaDependsOnGroovyEnum() throws Throwable {
    getFixture().addFileToProject("Foo.groovy", "enum Foo { FOO }");
    getFixture().addClass("class Bar { Foo f; }");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  @Test
  public void testDeleteTransitiveJavaClass() throws Throwable {
    getFixture().addClass("public interface IFoo { int foo(); }");
    getFixture().addClass("public class Foo implements IFoo {" + "  public int foo() { return 239; }" + "}");
    final PsiFile bar = getFixture().addFileToProject("Bar.groovy", """
      class Bar {\
      Foo foo
      public static void main(String[] args) { \
        System.out.println(new Foo().foo());\
      }\
      }""");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
    assertOutput("Bar", "239");

    deleteClassFile("IFoo");
    touch(bar.getVirtualFile());

    //assertTrue(assertOneElement(make()).contains("WARNING: Groovyc stub generation failed"));
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
    assertOutput("Bar", "239");
  }

  @Test
  public void testGroovyDependsOnGroovy() throws Throwable {
    getFixture().addClass("public class JustToMakeGroovyGenerateStubs {}");
    getFixture().addFileToProject("Foo.groovy", "class Foo { }");
    final PsiFile bar = getFixture().addFileToProject("Bar.groovy", """
      class Bar {\
      def foo(Foo f) {}
      public static void main(String[] args) { \
        System.out.println(239);\
      }\
      }""");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
    assertOutput("Bar", "239");

    touch(bar.getVirtualFile());

    assertThat(make()).as("Expected zero compilation errors").isEmpty();
    assertOutput("Bar", "239");
  }

  private static String getTestStartMessage(Class<?> testClass, String testMethodName) {
    return "Starting " + testClass.getName() + " " + testMethodName;
  }

  private void printLogs(String testStartMessage) throws IOException {
    DefaultGroovyMethods.println(this, "Idea log");
    TestLoggerFactory.dumpLogToStdout(testStartMessage);

    Path makeLog = TestLoggerFactory.getTestLogDir().resolve("../log/build-log/build.log");
    if (Files.exists(makeLog)) {
      DefaultGroovyMethods.println(this, "\n\nServer Log:");
      DefaultGroovyMethods.println(this, Files.readString(makeLog));
    }

    System.out.flush();
  }

  @Test
  public void testMakeInTests() throws Throwable {
    setupTestSources();
    getFixture().addFileToProject("tests/Super.groovy", "class Super {}");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    getFixture().addFileToProject("tests/Sub.groovy", """
      class Sub {
        Super xxx() {}
        static void main(String[] args) {\
          println 'hello'\
        }\
      }""");

    getFixture().addFileToProject("tests/Java.java", "public class Java {}");

    assertThat(make()).as("Expected zero compilation errors").isEmpty();
    assertOutput("Sub", "hello");
  }

  @Test
  public void testTestsDependOnProduction() throws Throwable {
    setupTestSources();
    getFixture().addFileToProject("src/com/Bar.groovy", "package com\nclass Bar {}");
    getFixture().addFileToProject("src/com/ToGenerateStubs.java", "package com;\npublic class ToGenerateStubs {}");
    getFixture().addFileToProject("tests/com/BarTest.groovy", "package com\nclass BarTest extends Bar {}");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  @Test
  public void testStubForGroovyExtendingJava() throws Exception {
    PsiFile foo = getFixture().addFileToProject("Foo.groovy", "class Foo extends Goo { }");
    getFixture().addFileToProject("Goo.groovy", "class Goo extends Main { void bar() { println 'hello' } }");
    PsiClass main = getFixture().addClass("public class Main { public static void main(String[] args) { new Goo().bar(); } }");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    if (AdvancedSettings.getBoolean("compiler.unified.ic.implementation")) {
      long oldFooStamp = findClassFile("Foo").lastModified();
      long oldGooStamp = findClassFile("Goo").lastModified();
      long oldMainStamp = findClassFile("Main").lastModified();

      touch(foo.getVirtualFile());
      touch(main.getContainingFile().getVirtualFile());
      GroovyCompilerFixture.shouldSucceed(make());

      assertNotEquals(oldFooStamp, findClassFile("Foo").lastModified());
      assertNotEquals(oldMainStamp, findClassFile("Main").lastModified());
      assertNotEquals(oldGooStamp, findClassFile("Goo").lastModified());
    }
    else {
      touch(foo.getVirtualFile());
      touch(main.getContainingFile().getVirtualFile());
      if (isRebuildExpectedAfterChangeInJavaClassExtendedByGroovy()) {
        assertEquals(chunkRebuildMessage("Groovy stub generator"), ContainerUtil.map(make(), CompilerMessage::getMessage));
      } else {
        assertThat(make()).as("Expected zero compilation errors").isEmpty();
      }
    }
  }

  @Test
  public void testDontApplyTransformsFromSameModule() throws Exception {
    addTransform();

    getFixture().addClass("public class JavaClassToGenerateStubs {}");

    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  private void addTransform() throws IOException {
    getFixture().addFileToProject("Transf.java", """
      import org.codehaus.groovy.ast.*;
      import org.codehaus.groovy.control.*;
      import org.codehaus.groovy.transform.*;
      @GroovyASTTransformation(phase = CompilePhase.CONVERSION)
      public class Transf implements ASTTransformation {
        public void visit(ASTNode[] nodes, SourceUnit sourceUnit) {
          ModuleNode module = (ModuleNode)nodes[0];
          for (ClassNode clazz : module.getClasses()) {
    
            if (clazz.getName().contains("Bar")) {
              module.addStaticStarImport("Foo", ClassHelper.makeWithoutCaching(Foo.class));
            }
          }
            //throw new RuntimeException("In class " + nodes[0]);
        }
      }
    """);

    getFixture().addFileToProject("Foo.java", """
      public class Foo {
      public static int autoImported() { return 239; }
      }""");

    CompilerConfiguration.getInstance(getProject()).addResourceFilePattern("*.ASTTransformation");

    getFixture().addFileToProject("META-INF/services/org.codehaus.groovy.transform.ASTTransformation", "Transf");
  }

  @Test
  public void testApplyTransformsFromDependencies() throws Exception {
    addTransform();

    getFixture().addFileToProject("dependent/Bar.groovy", """
      class Bar {
        static Object zzz = autoImported()
        static void main(String[] args) {
          println zzz
        }
      }""");

    getFixture().addFileToProject("dependent/AJavaClass.java", "class AJavaClass {}");

    Module dep = addDependentModule();

    addGroovyLibrary(dep);

    assertThat(make()).as("Expected zero compilation errors").isEmpty();
    assertOutput("Bar", "239", dep);
  }

  @Test
  public void testIndirectDependencies() throws Exception {
    getFixture().addFileToProject("dependent1/Bar1.groovy", "class Bar1 {}");
    getFixture().addFileToProject("dependent2/Bar2.groovy", "class Bar2 extends Bar1 {}");
    PsiFile main = getFixture().addFileToProject("Main.groovy", "class Main extends Bar2 {}");

    Module dep1 = addModule("dependent1", true);
    Module dep2 = addModule("dependent2", true);
    ModuleRootModificationUtil.addDependency(dep2, dep1);
    ModuleRootModificationUtil.addDependency(getModule(), dep2);

    addGroovyLibrary(dep1);
    addGroovyLibrary(dep2);

    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    touch(main.getVirtualFile());
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  @Test
  public void testExtendFromGroovyAbstractClass() {
    getFixture().addFileToProject("Super.groovy", "abstract class Super {}");
    getFixture().addFileToProject("AJava.java", "public class AJava {}");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    getFixture().addFileToProject("Sub.groovy", "class Sub extends Super {}");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  @Test
  public void test17InnerClass() throws Exception {
    getFixture().addFileToProject("Foo.groovy", """
      class Foo {
        static class Bar {}
      }
    """);
    PsiFile javaFile = getFixture().addFileToProject("AJava.java", "public class AJava extends Foo.Bar {}");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    touch(javaFile.getVirtualFile());
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

@Test
public void testRecompileDependentClass() throws Exception {
    PsiFile cloud = getFixture().addFileToProject("Cloud.groovy", """
      class Cloud {
        def accessFooProperty(Foo c) {
          c.prop = 2
        }
      }
    """);
    getFixture().addFileToProject("Foo.groovy", """
      class Foo {
        def withGooParameter(Goo x) {}
      }
    """);
    PsiFile goo = getFixture().addFileToProject("Goo.groovy", "class Goo {}");

  assertThat(make()).as("Expected zero compilation errors").isEmpty();

    touch(cloud.getVirtualFile());
    touch(goo.getVirtualFile());
  assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

@Test
public void testRecompileExpressionReferences() throws Exception {
    PsiFile rusCon = getFixture().addFileToProject("RusCon.groovy", """
      interface RusCon {
        Closure foo = { Seq.foo() }
      }
    """);
    getFixture().addFileToProject("Seq.groovy", """
      class Seq implements RusCon {
        static def foo() { }
      }
    """);
  assertThat(make()).as("Expected zero compilation errors").isEmpty();

    touch(rusCon.getVirtualFile());
  assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

@Test
public void testRecompileImportedClass() throws Exception {
    PsiFile bar = getFixture().addFileToProject("pack/Bar.groovy", """
      package pack
      import pack.Foo
      class Bar {}
    """);
    getFixture().addFileToProject("pack/Foo.groovy", """
      package pack
      class Foo extends Goo {
      }
    """);
    PsiFile goo = getFixture().addFileToProject("pack/Goo.groovy", """
      package pack
      class Goo {}
    """);

  assertThat(make()).as("Expected zero compilation errors").isEmpty();

    touch(bar.getVirtualFile());
    touch(goo.getVirtualFile());
  assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

@Test
public void testRecompileDependentClassesWithOnlyOneChanged() throws Exception {
    PsiFile bar = getFixture().addFileToProject("Bar.groovy", """
      class Bar {
        Foo f
      }
    """);
    getFixture().addFileToProject("Foo.groovy", """
      class Foo extends Bar {
      }
    """);

  assertThat(make()).as("Expected zero compilation errors").isEmpty();

    touch(bar.getVirtualFile());
  assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  @Test
  public void testDollarGroovyInnerClassUsagesInStubs() throws Exception {
    PsiClass javaFile = getFixture().addClass("""
      public class JavaClass {
        public static class InnerJavaClass {}
      }
    """);
    getFixture().addFileToProject("WithInner.groovy", """
      class WithInner {
        static class Inner {}
      }
    """);
    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    getFixture().addFileToProject("Usage.groovy", """
      class Usage {
        def foo(WithInner.Inner i) {}
        def foo(JavaClass.InnerJavaClass i) {}
      }
    """);

    touch(javaFile.getContainingFile().getVirtualFile());
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  @Test
  public void testDollarGroovyInnerClassUsagesInStubs2() throws Exception {
    getFixture().addClass(" public class JavaClass { } ");
    getFixture().addFileToProject("WithInner.groovy", """
      class WithInner {
        static class Inner {}
      }
    """);

    getFixture().addFileToProject("Usage.groovy", """
      class Usage {
        def foo(WithInner.Inner i) {}
      }
    """);
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  @Test
  public void testGroovyAnnotations() {
    getFixture().addClass("public @interface Anno { Class<?>[] value(); }");
    getFixture().addFileToProject("Foo.groovy", "@Anno([String]) class Foo {}");
    getFixture().addFileToProject("Bar.java", "class Bar extends Foo {}");

    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  @Test
  public void testWithAnnotationProcessingEnabled() {
    ProcessorConfigProfile profile = (ProcessorConfigProfile)CompilerConfiguration.getInstance(getProject()).getAnnotationProcessingConfiguration(getModule());
    profile.setEnabled(true);
    profile.setObtainProcessorsFromClasspath(true);

    getFixture().addFileToProject("Foo.groovy", "class Foo {}");

    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

@Test
public void testGenericStubs() {
    getFixture().addFileToProject("Foo.groovy", "class Foo { List<String> list }");
    getFixture().addFileToProject("Bar.java", "class Bar {{ for (String s : new Foo().getList()) { s.hashCode(); } }}");
  assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  @Test
  public void testDuplicateClassDuringCompilation() throws Exception {
    VirtualFile base = getFixture().addFileToProject("p/Base.groovy", "package p; class Base { }").getVirtualFile();
    getFixture().addFileToProject("p/Indirect.groovy", """
      package p
      class Indirect {
        private static class Inner { Base b }
      
        private Indirect.Inner foo(Indirect.Inner g1, Inner g2, Base b) {}
      }
     """).getVirtualFile();
    VirtualFile foo = getFixture().addFileToProject("Foo.groovy", "class Foo { p.Indirect foo() {} }").getVirtualFile();
    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    touch(foo);
    touch(base);
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  @Test
  public void testDontRecompileUnneeded() throws IOException {
    getFixture().addFileToProject("Base.groovy", "class Base { }");
    VirtualFile foo = getFixture().addFileToProject("Foo.groovy", "class Foo extends Base { }").getVirtualFile();
    getFixture().addFileToProject("Bar.groovy", "class Bar extends Foo { }");
    VirtualFile main = getFixture().addFileToProject("Main.groovy", "class Main extends Bar { }").getVirtualFile();
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
    long oldBaseStamp = findClassFile("Base").lastModified();
    long oldMainStamp = findClassFile("Main").lastModified();

    touch(main);
    touch(foo);
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
    assertNotEquals(oldMainStamp, findClassFile("Main").lastModified());
    assertEquals(oldBaseStamp, findClassFile("Base").lastModified());
  }

  @Test
  public void testChangedGroovyRefersToJavaWhichRefersToChangedGroovyAndFailsInStubGenerator() throws IOException {
    PsiFile used = getFixture().addFileToProject("Used.groovy", "class Used { }");
    PsiFile java = getFixture().addFileToProject("Java.java", "class Java { void foo(Used used) {} }");
    VirtualFile main = getFixture().addFileToProject("Main.groovy", "class Main extends Java {  }").getVirtualFile();
    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    touch(used.getVirtualFile());
    touch(main);
    if (isRebuildExpectedAfterChangesInGroovyWhichUseJava()) {
      assertEquals(chunkRebuildMessage("Groovy stub generator"), ContainerUtil.map(make(), CompilerMessage::getMessage));
    } else {
      assertThat(make()).as("Expected zero compilation errors").isEmpty();
    }

    setFileText(used, "class Used2 {}");
    GroovyCompilerFixture.shouldFail(make());
    assertNull(findClassFile("Used"));

    setFileText(used, "class Used3 {}");
    setFileText(java, "class Java { void foo(Used3 used) {} }");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    assertNull(findClassFile("Used2"));
  }

  protected abstract List<String> chunkRebuildMessage(String builder);

  @Test
  public void testChangedGroovyRefersToJavaWhichRefersToChangedGroovyAndFailsInCompiler() throws IOException {
    PsiFile used = getFixture().addFileToProject("Used.groovy", "class Used { }");
    getFixture().addFileToProject("Java.java", """
      abstract class Java {
        Object getProp() { return null; }
        abstract void foo(Used used);
      }
    """);
    VirtualFile main = getFixture().addFileToProject("Main.groovy", """
      class Main {
        def foo(Java j) {
          return j.prop
        }
      }
    """).getVirtualFile();

    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    touch(used.getVirtualFile());
    touch(main);

    List<CompilerMessage> messages = make();
    if (isRebuildExpectedAfterChangesInGroovyWhichUseJava()){
      assertEquals(chunkRebuildMessage("Groovy compiler"), ContainerUtil.map(messages, CompilerMessage::getMessage));
    } else {
      assertThat(messages).isEmpty();
    }
  }

  @Test
  public void testMakeInDependentModuleAfterChunkRebuild() throws IOException {
    PsiFile used = getFixture().addFileToProject("Used.groovy", "class Used { }");
    PsiFile java = getFixture().addFileToProject("Java.java", "class Java { void foo(Used used) {} }");
    VirtualFile main = getFixture().addFileToProject("Main.groovy", "class Main extends Java {  }").getVirtualFile();

    addGroovyLibrary(addDependentModule());

    PsiFile dep = getFixture().addFileToProject("dependent/Dep.java", "class Dep { }");

    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    setFileText(used, "class Used { String prop }");
    touch(main);
    setFileText(dep, "class Dep { String prop = new Used().getProp(); }");

    if (isRebuildExpectedAfterChangesInGroovyWhichUseJava()) {
      assertEquals(chunkRebuildMessage("Groovy stub generator"), ContainerUtil.map(make(), CompilerMessage::getMessage));
    } else {
      assertThat(make()).as("Expected zero compilation errors").isEmpty();
    }
  }

  @Test
  public void testExtendPackagePrivateClassFromAnotherModule() {
    addGroovyLibrary(addDependentModule());

    getFixture().addClass("package foo; class Foo {}");
    getFixture().addFileToProject("dependent/foo/Bar.java", "package foo; class Bar extends Foo {}");
    getFixture().addFileToProject("dependent/foo/Goo.groovy", "package foo; class Goo extends Bar {}");

    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  @Test
  public void testDoNotRecompileUnrelatedFilesAfterBreakingCompilation() throws IOException {
    PsiFile fooFile = getFixture().addFileToProject("Foo.groovy", "class Foo {}");
    getFixture().addFileToProject("Bar.groovy", "class Bar {}");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    File barCompiled = findClassFile("Bar");
    long barStamp = barCompiled.lastModified();

    setFileText(fooFile, "class Foo ext { }");
    GroovyCompilerFixture.shouldFail(make());
    setFileText(fooFile, "interface Foo extends Runnable { }");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    assertEquals(barStamp, barCompiled.lastModified());
  }

  @Test
  public void testModuleCycle() throws ExecutionException {
    final Module dep = addDependentModule();
    ModuleRootModificationUtil.addDependency(getModule(), dep);
    addGroovyLibrary(dep);

    getFixture().addFileToProject("Foo.groovy", "class Foo extends Bar { static void main(String[] args) { println \"Hello from Foo\" } }");
    getFixture().addFileToProject("FooX.java", "class FooX extends Bar { }");
    getFixture().addFileToProject("FooY.groovy", "class FooY extends BarX { }");
    getFixture().addFileToProject("dependent/Bar.groovy", "class Bar { Foo f; static void main(String[] args) { println 'Hello from Bar' } }");
    getFixture().addFileToProject("dependent/BarX.java", "class BarX { Foo f; }");
    getFixture().addFileToProject("dependent/BarY.groovy", "class BarY extends FooX { }");

    Runnable checkClassFiles = () -> {
      assertNotNull(findClassFile("Foo", getModule()));
      assertNotNull(findClassFile("FooX", getModule()));
      assertNotNull(findClassFile("Bar", dep));
      assertNotNull(findClassFile("BarX", dep));

      assertNull(findClassFile("Bar", getModule()));
      assertNull(findClassFile("BarX", getModule()));
      assertNull(findClassFile("Foo", dep));
      assertNull(findClassFile("FooX", dep));
    };

    assertThat(make()).isEmpty();
    checkClassFiles.run();

    assertThat(make()).isEmpty();
    checkClassFiles.run();

    assertOutput("Foo", "Hello from Foo", getModule());
    assertOutput("Bar", "Hello from Bar", dep);

    checkClassFiles.run();
  }

@Test
public void testCompileTimeConstants() throws ExecutionException {
    getFixture().addFileToProject("Gr.groovy", """
      class Gr {
        public static final String HELLO = "Hello"
        public static final int MAGIC = 239
        public static final Boolean BOOL = true
        public static final boolean bool = true
      }
    """);
    getFixture().addFileToProject("Main.java", """
      public class Main {
        public static void main(String[] args) {
          System.out.println(Gr.HELLO + ", " + Gr.BOOL + Gr.bool + Gr.MAGIC);
        }
      }
    """);
    make();
    assertOutput("Main", "Hello, truetrue239");
  }

  @Test
  public void testReportingRebuildErrorsCausedByMissingFilesExcludedFromCompilation() {
    PsiFile foo = getFixture().addFileToProject("Foo.groovy", "class Foo {}");
    getFixture().addFileToProject("Bar.groovy", "class Bar extends Foo {}");

    make();

    excludeFromCompilation(foo);

    GroovyCompilerFixture.shouldFail(rebuild());
  }

  @Test
  public void testCompileGroovyExcludedFromStubGeneration() {
    PsiFile foo = getFixture().addFileToProject("Foo.groovy", "class Foo {}");
    getFixture().addFileToProject("Bar.groovy", "class Bar extends Foo {}");

    excludeFromCompilation(GroovyCompilerConfiguration.getInstance(getProject()).getExcludeFromStubGeneration(), foo);

    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  private void excludeFromCompilation(PsiFile foo) {
    excludeFromCompilation(CompilerConfiguration.getInstance(getProject()).getExcludedEntriesConfiguration(), foo);
  }

  private void excludeFromCompilation(ExcludesConfiguration configuration, PsiFile foo) {
    configuration.addExcludeEntryDescription(new ExcludeEntryDescription(foo.getVirtualFile(), false, true, getFixture().getTestRootDisposable()));
  }

  @Test
  public void testMakeStubLevelErrorAndCorrectIt() throws IOException {
    PsiFile foo = getFixture().addFileToProject("Foo.groovy", "class Foo { }");
    getFixture().addFileToProject("Bar.java", "class Bar extends Foo {}");

    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    setFileText(foo, "class Foo implements Runnabl {}");

    String compilerTempRoot = BuildManager.getInstance().getProjectSystemDirectory(getProject()).getAbsolutePath();
    VfsRootAccess.allowRootAccess(getTestRootDisposable(),
                                  compilerTempRoot);//because compilation error points to file under 'groovyStubs' directory
    GroovyCompilerFixture.shouldFail(make());

    setFileText(foo, "class Foo {}");

    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  @Test
  public void testReportingModuleCompileErrorsCausedByMissingFilesExcludedFromCompilation() {
    PsiFile foo = getFixture().addFileToProject("Foo.groovy", "class Foo {}");
    getFixture().addFileToProject("Bar.groovy", "class Bar extends Foo {}");

    make();

    excludeFromCompilation(foo);

    GroovyCompilerFixture.shouldFail(compileModule(getModule()));
  }

  @Test
  public void testStubsGeneratedWhileProcessingGroovyClassFileDependencies() throws IOException {
    PsiFile foo = getFixture().addFileToProject("Foo.groovy", "class Foo { }");
    PsiFile bar = getFixture().addFileToProject("Bar.groovy", "class Bar extends Foo { }");
    PsiFile client = getFixture().addFileToProject("Client.groovy", "class Client { Bar bar = new Bar() }");
    PsiFile java =
      getFixture().addFileToProject("Java.java", "class Java extends Client { String getName(Bar bar) { return bar.toString();  } }");

    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    setFileText(bar, "class Bar { }");

    assertThat(make()).as("Expected zero compilation errors").isEmpty();
    assertNotNull(findClassFile("Client"));
  }

  @Test
  public void testIgnoreGroovyInternalNonExistentInterfaceHelperInnerClass() {
    getFixture().addFileToProject("Foo.groovy", """
      interface Foo {}
    
      class Zoo {
        Foo foo() {}
        static class Inner implements Foo {}
      }
    """);
    PsiFile bar = getFixture().addFileToProject("Bar.groovy", "class Bar { def foo = new Zoo.Inner() {}  }");

    assertThat(make()).as("Expected zero compilation errors").isEmpty();
    assertThat(compileFiles(bar.getVirtualFile())).isEmpty();
  }

@Test
public void testMultilineStrings() {
    getFixture().addFileToProject("Foo.groovy", """
      class Foo {
        public static final String s = '''
          multi
          line
          string
        '''
      }
    """);
    getFixture().addFileToProject("Bar.java", "class Bar extends Foo {} ");

  assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  protected boolean isRebuildExpectedAfterChangesInGroovyWhichUseJava() {
    return true;
  }

  @Test
  public void testInnerJavaClassReferencesWithIncrementalRecompilation() throws IOException {
    PsiFile bar1 = getFixture().addFileToProject("bar/Bar1.groovy", "package bar; class Bar1 extends Bar2 { } ");
    getFixture().addFileToProject("bar/Bar2.java", "package bar; class Bar2 extends Bar3 { } ");
    PsiFile bar3 = getFixture().addFileToProject("bar/Bar3.groovy", "package bar; class Bar3 { Bar1 property } ");

    getFixture().addClass("package foo; public class Outer { public static class Inner extends bar.Bar1 { } }");
    PsiFile using = getFixture().addFileToProject("UsingInner.groovy", "import foo.Outer; class UsingInner extends bar.Bar1 { Outer.Inner property } ");

    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    if (AdvancedSettings.getBoolean("compiler.unified.ic.implementation")) {
      long oldBar1Stamp = findClassFile("bar/Bar1").lastModified();
      long oldBar2Stamp = findClassFile("bar/Bar2").lastModified();
      long oldBar3Stamp = findClassFile("bar/Bar3").lastModified();

      touch(bar1.getVirtualFile());
      touch(bar3.getVirtualFile());
      GroovyCompilerFixture.shouldSucceed(make());

      assertNotEquals(oldBar1Stamp, findClassFile("bar/Bar1").lastModified());
      assertNotEquals(oldBar2Stamp, findClassFile("bar/Bar2").lastModified());
      assertNotEquals(oldBar3Stamp, findClassFile("bar/Bar3").lastModified());
    } else {
      touch(bar1.getVirtualFile());
      touch(bar3.getVirtualFile());
      touch(using.getVirtualFile());

      if (isRebuildExpectedAfterChangesInGroovyWhichUseJava()){
        assertEquals(chunkRebuildMessage("Groovy compiler"), ContainerUtil.map(make(), CompilerMessage::getMessage));
      } else {
        assertThat(make()).as("Expected zero compilation errors").isEmpty();
      }
    }
  }

  @Test
  public void testRenameClassToJavaAndTouchItsUsage() throws IOException {
    PsiFile usage = getFixture().addFileToProject("Usage.groovy", "class Usage { Renamed r } ");
    PsiFile renamed = getFixture().addFileToProject("Renamed.groovy", "public class Renamed { } ");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    touch(usage.getVirtualFile());
    setFileName(renamed, "Renamed.java");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  @Test
  public void testCompilingStaticExtension() throws ExecutionException {
    setupTestSources();
    getFixture().addFileToProject("src/extension/Extension.groovy", """
      package extension
      import groovy.transform.CompileStatic
      
      @CompileStatic class Extension {
          static <T> T test2(List<T> self) {
              self.first()
          }
      }
    """);
    getFixture().addFileToProject("src/META-INF/services/org.codehaus.groovy.runtime.ExtensionModule", """
      moduleName=extension-verify
      moduleVersion=1.0-test
      extensionClasses=extension.Extension
      staticExtensionClasses=
    """);
    getFixture().addFileToProject("tests/AppTest.groovy", """
      class AppTest {
          @groovy.transform.CompileStatic
          static main(args) {
              List<String> list = new ArrayList<>()
              list.add("b")
              list.add("c")
              println list.test2()
          }
      }
""");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
    assertOutput("AppTest", "b");
  }

  @Test
  public void testNoGroovyLibrary() {
    getFixture().addFileToProject("dependent/a.groovy", "");
    addModule("dependent", true);

    List<String> messages = ContainerUtil.map(make(), CompilerMessage::getMessage);
    assertThat(ContainerUtil.filter(messages, it -> it.contains(
      "Cannot compile Groovy files: no Groovy library is defined for module 'dependent'"))).isNotEmpty();
  }

  @Test
  public void testGroovyOutputIsInstrumented() throws ExecutionException {
    getFixture().addFileToProject("Bar.groovy", """
      import org.jetbrains.annotations.NotNull;
      public class Bar {
        void xxx(@NotNull String param) { println param }
        static void main(String[] args) { new Bar().xxx(null) }
      }
    """);
    File annotations = new File(PathManager.getJarPathForClass(NotNull.class));
    PsiTestUtil.addLibrary(getModule(), "annotations", annotations.getParent(), annotations.getName());

    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    final Ref<Boolean> exceptionFound = Ref.create(Boolean.FALSE);
    ProcessHandler process = runProcess("Bar", getModule(), DefaultRunExecutor.class, new ProcessListener() {
                                          @Override
                                          public void onTextAvailable(@NotNull ProcessEvent event, @NotNull Key outputType) {
                                            DefaultGroovyMethods.println(this, "stdout: " + event.getText());
                                             if (!ProcessOutputType.isSystem(outputType)) {
                                              if (!exceptionFound.get()) {
                                                exceptionFound.set(event.getText().contains(
                                                  "java.lang.IllegalArgumentException: Argument for @NotNull parameter 'param' of Bar.xxx must not be null"));
                                              }
                                            }
                                          }
                                        }, ProgramRunner.PROGRAM_RUNNER_EP.findExtension(DefaultJavaProgramRunner.class));
    process.waitFor();

    assertTrue(exceptionFound.get());
  }

  @Test
  public void testExtendGroovyClassesWithAdditionalDependencies() {
    PsiTestUtil.addProjectLibrary(getModule(), "junit", IntelliJProjectConfiguration.getModuleLibrary("intellij.libraries.junit4", "JUnit4").getClassesPaths());
    TestLibrary library = getGroovyLibrary();
    String coordinate = DefaultGroovyMethods.first((DefaultGroovyMethods.asType(library, RepositoryTestLibrary.class)).getCoordinates());
    if (!coordinate.contains(":groovy-all:")){
      RepositoryTestLibrary testLibrary = new RepositoryTestLibrary(coordinate.replace(":groovy:", ":groovy-test:"));
      testLibrary.addTo(getModule());
    }
    if (coordinate.contains(":2.")) {
      getFixture().addFileToProject("a.groovy", "class Foo extends groovy.util.GroovyTestCase {}");
    }
    else {
      getFixture().addFileToProject("a.groovy", "class Foo extends groovy.test.GroovyTestCase {}");
    }

    assertThat(make()).as("Expected zero compilation errors").isEmpty();
  }

  @Test
  public void testJavaDependsOnStubWhoseGenerationFailed() {
    CompilerConfiguration.getInstance(getProject()).setParallelCompilationOption(ParallelCompilationOption.DISABLED);
    Function<String, Runnable> createFiles = (prefix) -> {
      final PsiFile genParam = getFixture().addFileToProject(prefix + "GenParam.java", "class GenParam {}");
      getFixture().addFileToProject(prefix + "Intf.java", "class Intf<T extends GenParam> {}");
      getFixture().addFileToProject(prefix + "SuperFoo.java", "class SuperFoo extends Intf<GenParam> {}");
      final PsiFile fooGroovy = getFixture().addFileToProject(prefix + "Foo.groovy", "class Foo extends SuperFoo {}");
      return () -> {
        try {
          touch(genParam.getVirtualFile());
          touch(fooGroovy.getVirtualFile());
        }
        catch (IOException e) { throw new RuntimeException(e); }
        getFixture().addFileToProject(prefix + "Bar.java", "class Bar extends Foo { }");
      };
    };

    addGroovyLibrary(addModule("mod2", true));

    Runnable touch1 = createFiles.apply("");
    Runnable touch2 = createFiles.apply("mod2/");

    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    touch1.run();
    touch2.run();

    assertThat(ContainerUtil.filter(make(), it -> it.getCategory() == CompilerMessageCategory.ERROR)).isEmpty();
  }

  @Test
  public void testRecompileOneFileThatTriggersChunkRebuildInside() throws IOException {
    doTestRecompileOneFileThatTriggersChunkRebuildInside(this instanceof GroovycTestBase);
  }

  protected final void doTestRecompileOneFileThatTriggersChunkRebuildInside(boolean expectRebuild) throws IOException {
    getFixture().addFileToProject("BuildContext.groovy", """
      @groovy.transform.CompileStatic 
      class BuildContext {
        static BuildContext createContext(PropTools tools) { return BuildContextImpl.create(tools) } 
      }
    """);
    getFixture().addFileToProject("PropTools.groovy", "class PropTools { SomeTool someTool }");
    getFixture().addFileToProject("SomeTool.groovy", "interface SomeTool { void call(BuildContext ctx) }");
    String subText = """
      @groovy.transform.CompileStatic 
      class BuildContextImpl extends BuildContext {
        static BuildContextImpl create(PropTools tools) { return new BuildContextImpl() }
        void foo(SomeTool tool) { tool.call(this) } 
      }
    """;
    PsiFile sub = getFixture().addFileToProject("BuildContextImpl.groovy", subText);
    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    setFileText(sub, subText + " ");

    List<CompilerMessage> makeMessages = make();
    List<CompilerMessage> fileMessages = compileFiles(sub.getVirtualFile());
    if (expectRebuild) {
      assertEquals(chunkRebuildMessage("Groovy compiler"), ContainerUtil.map(makeMessages, CompilerMessage::getMessage));
      assertTrue(
        ContainerUtil.exists(fileMessages, it -> it.getMessage().contains("Consider building whole project or rebuilding the module")));
    }
    else {
      assertThat(makeMessages).isEmpty();
      assertThat(fileMessages).isEmpty();
    }
  }

  @Test
  public void testReportRealCompilationErrors() {
    addModule("another", true);

    getFixture().addClass("class Foo {}");
    getFixture().addFileToProject("a.groovy", "import goo.Goo; class Bar { }");
    GroovyCompilerFixture.shouldFail(compileModule(getModule()));
  }

  record JDKItem(LanguageLevel level, String name, Integer code) {}

  @Test
  public void testHonorBytecodeVersion() throws IOException {
    JDKItem base;
    JDKItem old;
    if (getGroovyLibrary().equals(GroovyProjectDescriptors.LIB_GROOVY_2_4)) {
      base = new JDKItem(LanguageLevel.JDK_1_8, "1.8", Opcodes.V1_8);
      old = new JDKItem(LanguageLevel.JDK_1_6, "1.6", Opcodes.V1_6);
    }
    else {
      base = new JDKItem(LanguageLevel.JDK_11, "11", Opcodes.V11);
      old = new JDKItem(LanguageLevel.JDK_1_8, "1.8", Opcodes.V1_8);
    }

    IdeaTestUtil.setModuleLanguageLevel(getModule(), base.level);
    CompilerConfiguration.getInstance(getProject()).setBytecodeTargetLevel(getModule(), base.name);

    getFixture().addFileToProject("a.groovy", "class Foo { }");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();
    assertEquals(base.code.intValue(), getClassFileVersion("Foo"));

    IdeaTestUtil.setModuleLanguageLevel(getModule(), old.level);
    CompilerConfiguration.getInstance(getProject()).setBytecodeTargetLevel(getModule(), old.name);
    assertThat(rebuild()).as("Expected zero compilation errors on rebuild").isEmpty();
    assertEquals(old.code.intValue(), getClassFileVersion("Foo"));
  }

  private int getClassFileVersion(String className) throws IOException {
    File classFile = findClassFile(className);
    final int[] version = {-1};
    new ClassReader(FileUtil.loadFileBytes(classFile)).accept(new ClassVisitor(Opcodes.ASM9) {
      @Override
      public void visit(int v, int access, String name, String signature, String superName, String[] interfaces) {
        version[0] = v;
      }
    }, 0);
    return version[0];
  }

  @Test
  public void testUsingTraitFromJava() {
    getFixture().addFileToProject("a.groovy", "trait Foo { }");
    getFixture().addFileToProject("b.java", "class Bar implements Foo { Foo f; }");
    assertThat(make()).as("Expected zero compilation errors").isEmpty();

    final var config = CompilerConfiguration.getInstance(getProject());
    config.setBuildProcessVMOptions(config.getBuildProcessVMOptions() + " -D" + JpsGroovycRunner.GROOVYC_IN_PROCESS + "=false");
    assertThat(rebuild()).as("Expected zero compilation errors on rebuild").isEmpty();
  }
}
