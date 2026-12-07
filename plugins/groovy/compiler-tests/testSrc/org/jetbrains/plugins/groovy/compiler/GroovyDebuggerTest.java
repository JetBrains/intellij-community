// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.compiler;

import com.intellij.openapi.application.ActionsKt;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiFile;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.TestLoggerFactory;
import com.intellij.testFramework.fixtures.impl.TempDirTestFixtureImpl;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtil;
import org.jetbrains.plugins.groovy.GroovyFileType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.AfterTestExecutionCallback;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

import static org.jetbrains.plugins.groovy.compiler.GroovyCompilerFixturesKt.groovyCompilerFixture;
import static org.jetbrains.plugins.groovy.compiler.GroovyCompilerFixturesKt.groovyDebuggerFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
public class GroovyDebuggerTest {
  private final TestFixture<GroovyCompilerFixture> compilerFixture = groovyCompilerFixture();
  private final TestFixture<GroovyDebugger> debuggerFixture = groovyDebuggerFixture(compilerFixture);

  @RegisterExtension
  final AfterTestExecutionCallback dumpLogOnFailure = context -> {
    if (context.getExecutionException().isPresent()) {
      TestLoggerFactory.dumpLogToStdout(debuggerFixture.get().getTestStartedLogMessage());
    }
  };

  @Test
  public void testVariableInScript() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    PsiFile file = compiler.getFixture().addFileToProject("Foo.groovy",
                                              "def a = 2\n" +
                                              "a");
    debugger.addBreakpoint("Foo.groovy", 1);
    debugger.runDebugger(file, () -> {
      debugger.waitForBreakpoint();
      debugger.eval("a", "2");
      debugger.eval("2?:3", "2");
      debugger.eval("null?:3", "3");
    });
  }

  @Test
  public void testVariableInsideClosure() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    PsiFile file = compiler.getFixture().addFileToProject("Foo.groovy", """
      def a = 2
      Closure c = {
        a++;
        a    //3
      }
      c()
      a++""");
    debugger.addBreakpoint("Foo.groovy", 3);
    debugger.runDebugger(file, () -> {
      debugger.waitForBreakpoint();
      debugger.eval("a", "3");
    });
  }

  @Test
  public void testQualifyNames() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    compiler.getFixture().addFileToProject("com/Goo.groovy", """
      
      package com
      interface Goo {
        int mainConstant = 42
        int secondConstant = 1
      }
      """);
    compiler.getFixture().addFileToProject("com/Foo.groovy", """
      
      package com
      class Foo {
        static bar = 2
        int field = 3
      
        String toString() { field as String }
      }""");


    PsiFile file = compiler.getFixture().addFileToProject("com/Bar.groovy", """
      package com
      import static com.Goo.*
      
      def lst = [new Foo()] as Set
      println 2 //4
      """);

    debugger.addBreakpoint("com/Bar.groovy", 4);
    compiler.make();
    debugger.runDebugger(file, () -> {
      debugger.waitForBreakpoint();
      debugger.eval("Foo.bar", "2");
      debugger.eval("mainConstant", "42");
      debugger.eval("secondConstant", "1");
      debugger.eval("mainConstant - secondConstant", "41");
      debugger.eval("(lst as List<Foo>)[0].field", "3");
      debugger.eval("lst", "[3]");
      debugger.eval("lst.size()", "1");
    });
  }

  @Test
  public void testCall() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    PsiFile file = compiler.getFixture().addFileToProject("B.groovy", """
      class B {
          def getFoo() {2}
      
          def call(Object... args){
              -1  // 4
          }
      
          public static void main(String[] args) {
              new B().call()
          }
      }""");
    debugger.addBreakpoint("B.groovy", 4);
    debugger.runDebugger(file, () -> {
      debugger.waitForBreakpoint();
      debugger.eval("foo", "2");
      debugger.eval("getFoo()", "2");
      debugger.eval("this.getFoo()", "2");
      debugger.eval("this.foo", "2");
      debugger.eval("this.call(2)", "-1");
      debugger.eval("call(2)", "-1");
      debugger.eval("call(foo)", "-1");
    });
  }

  @Test
  public void testStaticContext() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    PsiFile file = compiler.getFixture().addFileToProject("B.groovy", """
      
      class B {
          public static void main(String[] args) {
              def cl = { a ->
                hashCode() //4
              }
              cl.delegate = "string"
              cl(42) //7
          }
      }""");
    debugger.addBreakpoint("B.groovy", 4);
    debugger.addBreakpoint("B.groovy", 7);
    debugger.runDebugger(file, () -> {
      debugger.waitForBreakpoint();
      debugger.eval("args.size()", "0");
      debugger.eval("cl.delegate.size()", "6");
      debugger.resume();
      debugger.waitForBreakpoint();
      debugger.eval("a", "42");
      debugger.eval("size()", "6");
      debugger.eval("delegate.size()", "6");
      debugger.eval("owner.name", "B");
      debugger.eval("this.name", "B");
      debugger.eval("[0, 1, 2, 3].collect { int numero -> numero.toString() }", "[0, 1, 2, 3]");
    });
  }

  @Test
  public void test_closures_in_instance_context_with_delegation() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    PsiFile file = compiler.getFixture().addFileToProject("B.groovy", """
      
      def cl = { a ->
        hashCode() //2
      }
      cl.delegate = "string"
      cl(42) // 5
      
      def getFoo() { 13 }
      """);
    debugger.addBreakpoint("B.groovy", 2);
    debugger.runDebugger(file, () -> {
      debugger.waitForBreakpoint();
      debugger.eval("a", "42");
      debugger.eval("size()", "6");
      debugger.eval("delegate.size()", "6");
      debugger.eval("owner.foo", "13");
      debugger.eval("this.foo", "13");
      debugger.eval("foo", "13");
    });
  }

  @Test
  public void testClassOutOfSourceRoots() throws IOException {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    final TempDirTestFixtureImpl tempDir = new TempDirTestFixtureImpl();
    EdtTestUtil.runInEdtAndWait(() -> {
      try {
        tempDir.setUp();
        compiler.disposeOnTearDown(() -> {
          try {
            tempDir.tearDown();
          }
          catch (Exception e) {
            throw new RuntimeException(e);
          }
        });
        PsiTestUtil.addContentRoot(compiler.getModule(), tempDir.getFile(""));
      }
      catch (Exception e) {
        throw new RuntimeException(e);
      }
    });

    final AtomicReference<VirtualFile> myClass = new AtomicReference<>();

    final String mcText = """
      
      package foo //1
      
      class MyClass { //3
      static def foo(def a) {
        println a //5
      }
      }
      """;


    EdtTestUtil.runInEdtAndWait(() -> myClass.set(tempDir.createFile("MyClass.groovy", mcText)));

    debugger.addBreakpoint(myClass.get(), 5);

    PsiFile file = compiler.getFixture().addFileToProject("Foo.groovy", "def cl = new GroovyClassLoader()\n" +
                                                            "cl.parseClass('''" + mcText + "''', 'MyClass.groovy').foo(2)");

    debugger.runDebugger(file, () -> {
      debugger.waitForBreakpoint();
      assertEquals(myClass.get(), debugger.getSourcePosition().getFile().getVirtualFile());
      debugger.eval("a", "2");
    });
  }

  @Test
  public void test_groovy_source_named_java_in_lib_source() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    final TempDirTestFixtureImpl tempDir = new TempDirTestFixtureImpl();
    EdtTestUtil.runInEdtAndWait(() -> {
      try {
        tempDir.setUp();
        compiler.disposeOnTearDown(() -> {
          try {
            tempDir.tearDown();
          }
          catch (Exception e) {
            throw new RuntimeException(e);
          }
        });
        tempDir.createFile("pkg/java.groovy", "class java {}");
        PsiTestUtil.addLibrary(compiler.getModule(), "lib", tempDir.getFile("").getPath(), ArrayUtil.EMPTY_STRING_ARRAY, new String[]{""});
      }
      catch (Exception e) {
        throw new RuntimeException(e);
      }
    });

    ActionsKt.runReadAction(() -> {
      JavaPsiFacade facade = JavaPsiFacade.getInstance(compiler.getProject());
      assertNull(facade.findClass("java", GlobalSearchScope.allScope(compiler.getProject())));
      assertNotNull(facade.findPackage("").findClassByShortName("java", GlobalSearchScope.allScope(compiler.getProject())));
      return null;
    });

    PsiFile file = compiler.getFixture().addFileToProject("Foo.groovy", """
      int a = 42
      int b = 3 //1
      """);

    debugger.addBreakpoint(file.getVirtualFile(), 1);

    debugger.runDebugger(file, () -> {
      debugger.waitForBreakpoint();
      debugger.eval("a", "42");
    });
  }

  @Test
  public void testAnonymousClassInScript() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    PsiFile file = compiler.getFixture().addFileToProject("Foo.groovy", """
      new Runnable() {
        void run() {
          print 'foo'
        }
      }.run()
      
      """);
    debugger.addBreakpoint("Foo.groovy", 2);
    debugger.runDebugger(file, () -> {
      debugger.waitForBreakpoint();
      debugger.eval("1+1", "2");
    });
  }

  @Test
  public void testEvalInStaticMethod() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    PsiFile file = compiler.getFixture().addFileToProject("Foo.groovy", """
      static def foo() {
        int x = 5
        print x
      }
      
      foo()
      
      """);
    debugger.addBreakpoint("Foo.groovy", 2);
    debugger.runDebugger(file, () -> {
      debugger.waitForBreakpoint();
      debugger.eval("x", "5");
    });
  }

  @Test
  public void test_non_identifier_script_name() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    PsiFile file = compiler.getFixture().addFileToProject("foo-bar.groovy", """
      int x = 1
      println "hello"
      """);
    debugger.addBreakpoint(file.getName(), 1);
    debugger.runDebugger(file, () -> {
      debugger.waitForBreakpoint();
      debugger.eval("x", "1");
    });
  }

  @Test
  public void test_navigation_outside_source() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    final Module module1 = compiler.addModule("module1", false);
    Module module2 = compiler.addModule("module2", true);
    compiler.addGroovyLibrary(module1);
    compiler.addGroovyLibrary(module2);
    EdtTestUtil.runInEdtAndWait(() -> ModuleRootModificationUtil.addDependency(compiler.getModule(), module1));

    final PsiFile scr = compiler.getFixture().addFileToProject("module1/Scr.groovy", "println \"hello\"");
    compiler.getFixture().addFileToProject("module2/Scr.groovy", "println \"hello\"");

    debugger.addBreakpoint("module1/Scr.groovy", 0);
    debugger.runDebugger(scr, () -> {
      debugger.waitForBreakpoint();
      assertEquals(scr, debugger.getSourcePosition().getFile());
    });
  }

  @Test
  public void test_in_static_inner_class() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    PsiFile file = compiler.getFixture().addFileToProject("Foo.groovy", """
      
      class Outer {               //1
          static class Inner {
              def x = 1
      
              def test2() {
                  println x       //6
              }
      
              String toString() { 'str' }
          }
      
          def test() {
              def z = new Inner()
      
              println z.x
              z.test2()
          }
      }
      
      public static void main(String[] args) {
          new Outer().test()
      }
      """);
    debugger.addBreakpoint("Foo.groovy", 6);
    debugger.runDebugger(file, () -> {
      debugger.waitForBreakpoint();
      debugger.eval("x", "1");
      debugger.eval("this", "str");
    });
  }

  @Test
  public void test_evaluation_within_trait_method() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    PsiFile file = compiler.getFixture().addFileToProject("Foo.groovy", """
      
      trait Introspector {  // 1
          def whoAmI() {
              this          // 3
          }
      }
      
      class FooT implements Introspector {
          def a = 1
          def b = 3
      
          String toString() { 'fooInstance' }
      }
      
      new FooT().whoAmI()
      """);
    debugger.addBreakpoint("Foo.groovy", 3);
    debugger.runDebugger(file, () -> {
      debugger.waitForBreakpoint();
      debugger.eval("a", "1");
      debugger.eval("b", "3");
      debugger.eval("this", "fooInstance");
    });
  }

  @Test
  public void test_evaluation_in_java_context() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    PsiFile starterFile = compiler.getFixture().addFileToProject("Gr.groovy", """
      new Main().foo()
      """);
    PsiFile file = compiler.getFixture().addFileToProject("Main.java", """
      import java.util.Arrays;
      import java.util.List;
      
      public class Main {
        void foo() {
           List<Integer> a = Arrays.asList(1,2,3,4,5,6,7,8,9,10);
           int x = 5; // 7
        }
      }
      """);
    compiler.make();

    debugger.addBreakpoint(file.getVirtualFile(), 7);
    debugger.runDebugger(starterFile, () -> {
      debugger.waitForBreakpoint();
      debugger.eval("a.find {it == 4}", "4", GroovyFileType.GROOVY_FILE_TYPE);
    });
  }

  @Test
  public void test_evaluation_in_static_java_context() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    PsiFile starterFile = compiler.getFixture().addFileToProject("Gr.groovy", """
      Main.test()
      """);
    PsiFile file = compiler.getFixture().addFileToProject("Main.java", """
      import java.util.Arrays;
      import java.util.List;
      
      public class Main {
        public static void test() {
           List<Integer> a = Arrays.asList(1,2,3,4,5,6,7,8,9,10);
           int x = 5; // 7
        }
      }
      """);
    compiler.make();

    debugger.addBreakpoint(file.getVirtualFile(), 7);
    debugger.runDebugger(starterFile, () -> {
      debugger.waitForBreakpoint();
      debugger.eval("a.find {it == 6}", "6", GroovyFileType.GROOVY_FILE_TYPE);
    });
  }

  @Test
  public void test_evaluation_with_java_references_in_java_context() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    PsiFile starterFile = compiler.getFixture().addFileToProject("Gr.groovy", """
      new Main().foo()
      """);
    PsiFile file = compiler.getFixture().addFileToProject("Main.java", """
      import java.util.Arrays;
      import java.util.List;
      
      public class Main {
        void foo() {
           List<String> a = Arrays.asList("1","22","333");
           int x = 5; // 7
        }
      }
      """);
    compiler.make();

    debugger.addBreakpoint(file.getVirtualFile(), 7);
    debugger.runDebugger(starterFile, () -> {
      debugger.waitForBreakpoint();
      debugger.eval("a.findAll {it.length() > 2}.size()", "1", GroovyFileType.GROOVY_FILE_TYPE);
    });
  }

  @Test
  public void test_evaluation_of_params_in_java_context() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    GroovyDebugger debugger = debuggerFixture.get();
    PsiFile starterFile = compiler.getFixture().addFileToProject("Gr.groovy", """
      new Main().foo((String[])["a", "b", "c"])
      """);
    PsiFile file = compiler.getFixture().addFileToProject("Main.java", """
      import java.util.Arrays;
      import java.util.List;
      
      public class Main {
        void foo(String[] a) {
           int x = 5; // 6
        }
      }
      """);
    compiler.make();

    debugger.addBreakpoint(file.getVirtualFile(), 6);
    debugger.runDebugger(starterFile, () -> {
      debugger.waitForBreakpoint();
      debugger.eval("a[1]", "b", GroovyFileType.GROOVY_FILE_TYPE);
    });
  }
}
