// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.refactoring.rename;

import com.intellij.groovy.testFramework.BaseTest;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiReference;
import com.intellij.psi.impl.source.PostprocessReformattingAspect;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.refactoring.BaseRefactoringProcessor;
import com.intellij.refactoring.RefactoringFactory;
import com.intellij.refactoring.RenameRefactoring;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.refactoring.rename.RenameUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.usageView.UsageInfo;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.groovy.GroovyFileType;
import org.jetbrains.plugins.groovy.GroovyProjectDescriptors;
import org.jetbrains.plugins.groovy.lang.psi.GroovyFile;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrField;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.GrTypeDefinition;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.members.GrAccessorMethod;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.members.GrMethod;
import org.jetbrains.plugins.groovy.lang.psi.impl.GroovyNamesUtil;
import org.jetbrains.plugins.groovy.refactoring.rename.inplace.GrVariableInplaceRenameHandler;
import org.jetbrains.plugins.groovy.util.TestUtils;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;

@TestApplication
public class RenameTest implements BaseTest {
  private static final TestFixture<LightJavaProject> project = lightJavaProjectFixture(GroovyProjectDescriptors.GROOVY_2_5);
  private final TestFixture<LightJavaCodeInsightTestFixture> groovy = lightJavaCodeInsightFixture(project);

  @BeforeEach
  void setUpTestDataPath() {
    groovy.get().setTestDataPath(TestUtils.getAbsoluteTestDataPath() + "groovy/refactoring/rename/");
  }

  @Override
  public @NotNull JavaCodeInsightTestFixture getFixture() {
    return groovy.get();
  }

  public String getTestName() {
    return groovy.get().getTestName(false);
  }

  @Test
  public void unicodeNames() {
    ArrayList<String> parts = GroovyNamesUtil.camelizeString("WhatsÜnicode");
    Assertions.assertEquals(List.of("whats", "ünicode"), parts);
  }

  @Test
  public void closureIt() {
    doTest();
  }

  @Test
  public void toGetter() {
    doTest();
  }

  @Test
  public void toProp() {
    doTest();
  }

  @Test
  public void toSetter() {
    doTest();
  }

  @Test
  public void scriptMethod() {
    doTest();
  }

  @Test
  public void lightMethod() {
    doTest();
  }

  @Test
  public void lightMethodRef() {
    doTest();
  }

  @Test
  public void parameterIsNotAUsageOfGroovyParameter() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.configureByText(GroovyFileType.GROOVY_FILE_TYPE, """
      def foo(f) {
        // Parameter
        println 'Parameter' // also
        return <caret>f
      }
      """);
    String txt = "Just the Parameter word, which shouldn't be renamed";
    PsiFile txtFile = fixture.addFileToProject("a.txt", txt);

    runInEdtAndWait(() -> {
      PsiElement parameter = fixture.getFile().findReferenceAt(fixture.getEditor().getCaretModel().getOffset()).resolve();
      rename(parameter, "newName", true, true);
    });
    fixture.checkResult("""
                               def foo(newName) {
                                 // Parameter
                                 println 'Parameter' // also
                                 return <caret>newName
                               }
                               """);
    ReadAction.run(() -> Assertions.assertEquals(txt, txtFile.getText()));
  }

  @Test
  public void preserveUnknownImports() {
    JavaCodeInsightTestFixture fixture = getFixture();
    PsiClass someClass = fixture.addClass("public class SomeClass {}");
    fixture.configureByText(GroovyFileType.GROOVY_FILE_TYPE, """
      import foo.bar.Zoo
      SomeClass c = new SomeClass()
      Zoo zoo
      """);
    runInEdtAndWait(() -> rename(someClass, "NewClass"));
    fixture.checkResult("""
                               import foo.bar.Zoo
                               NewClass c = new NewClass()
                               Zoo zoo
                               """);
  }

  @Test
  public void renameGetter() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.addFileToProject("Foo.groovy", "class Foo { def getFoo(){return 2}}");
    runInEdtAndWait(() -> {
      PsiMethod[] methods = fixture.findClass("Foo").findMethodsByName("getFoo", false);
      fixture.configureByText("a.groovy", "print new Foo().foo");
      rename(methods[0], "get");
    });
    fixture.checkResult("print new Foo().get()");
  }

  @Test
  public void renameSetter() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.addFileToProject("Foo.groovy", "class Foo { def setFoo(def foo){}}");
    runInEdtAndWait(() -> {
      PsiMethod[] methods = fixture.findClass("Foo").findMethodsByName("setFoo", false);
      fixture.configureByText("a.groovy", "print new Foo().foo = 2");
      rename(methods[0], "set");
    });
    fixture.checkResult("print new Foo().set(2)");
  }

  @Test
  public void property() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.configureByText("a.groovy", """
      class Foo {
        def p<caret>rop
      
        def foo() {
          print prop
      
          print getProp()
      
          setProp(2)
        }
      }""");
    runInEdtAndWait(() -> {
      PsiElement field = fixture.getElementAtCaret();
      rename(field, "newName");
    });
    fixture.checkResult("""
                               class Foo {
                                 def newName
                               
                                 def foo() {
                                   print newName
                               
                                   print getNewName()
                               
                                   setNewName(2)
                                 }
                               }""");
  }

  @Test
  public void propertyWithLocalCollision() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.configureByText("a.groovy", """
      class Foo {
        def p<caret>rop
      
        def foo() {
          def newName = a;
          print prop
      
          print getProp()
      
          setProp(2)
      
          print newName
        }
      }""");
    runInEdtAndWait(() -> {
      PsiElement field = fixture.getElementAtCaret();
      rename(field, "newName");
    });
    fixture.checkResult("""
                               class Foo {
                                 def newName
                               
                                 def foo() {
                                   def newName = a;
                                   print this.newName
                               
                                   print getNewName()
                               
                                   setNewName(2)
                               
                                   print newName
                                 }
                               }""");
  }

  @Test
  public void propertyWithFieldCollision() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.configureByText("a.groovy", """
      class A {
        String na<caret>me;
      
        class X {
      
          String ndame;
          void foo() {
              print name
      
              print getName()
      
              setName("a")
          }
        }
      }""");
    runInEdtAndWait(() -> {
      PsiElement field = fixture.getElementAtCaret();
      rename(field, "ndame");
    });
    fixture.checkResult("""
                               class A {
                                 String ndame;
                               
                                 class X {
                               
                                   String ndame;
                                   void foo() {
                                       print A.this.ndame
                               
                                       print A.this.getNdame()
                               
                                       A.this.setNdame("a")
                                   }
                                 }
                               }""");
  }

  @Test
  public void renameFieldWithNonstandardName() {
    JavaCodeInsightTestFixture fixture = getFixture();
    PsiFile file = fixture.configureByText("a.groovy", """
      class SomeBean {
        String xXx<caret> = "field"
        public String getxXx() {
          return "method"
        }
        public static void main(String[] args) {
          println(new SomeBean().xXx)
          println(new SomeBean().getxXx())
        }
      }
      """);
    runInEdtAndWait(() -> {
      final PsiClass clazz = fixture.findClass("SomeBean");
      rename(new PropertyForRename(List.of(clazz.findFieldByName("xXx", false), clazz.findMethodsByName("getxXx", false)[0]),
                                                  "xXx", PsiManager.getInstance(getProject())), "xXx777");
      Assertions.assertEquals("""
                            class SomeBean {
                              String xXx777 = "field"
                              public String getxXx777() {
                                return "method"
                              }
                              public static void main(String[] args) {
                                println(new SomeBean().xXx777)
                                println(new SomeBean().getxXx777())
                              }
                            }
                            """, file.getText());
    });
  }

  @Test
  public void renameClassWithConstructorWithOptionalParams() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.configureByText("a.groovy", """
      class Test {
        def Test(def abc = null){}
      }
      
      print new Test()
      print new Test(1)
      """);
    runInEdtAndWait(() -> rename(fixture.findClass("Test"), "Foo"));
    fixture.checkResult("""
                               class Foo {
                                 def Foo(def abc = null){}
                               }
                               
                               print new Foo()
                               print new Foo(1)
                               """);
  }

  /** Renames {@code element} as {@code renameElement} of the fixture does; the twin on the ModPlan engine overrides it. */
  protected void rename(PsiElement element, String newName, boolean searchInComments, boolean searchTextOccurrences) {
    getFixture().renameElement(element, newName, searchInComments, searchTextOccurrences);
  }

  protected final void rename(PsiElement element, String newName) {
    rename(element, newName, false, false);
  }

  /** Renames the element at the caret as {@code renameElementAtCaret} of the fixture does; the twin on the ModPlan engine overrides it. */
  protected void renameAtCaret(String newName) {
    getFixture().renameElementAtCaret(newName);
  }

  /** Renames {@code field} and {@code accessor}, an implicit accessor of it, with one processor; the twin on the ModPlan engine overrides it. */
  protected void renameWithAccessor(GrField field, GrAccessorMethod accessor, String accessorNewName) {
    RenameProcessor processor = new RenameProcessor(getProject(), field, "newName", true, true);
    processor.addElement(accessor, accessorNewName);
    processor.run();
  }

  public void doTest() {
    runInEdtAndWait(() -> {
      final String testFile = getTestName().replace("$", "/") + ".test";
      final List<String> list = TestUtils.readInput(TestUtils.getAbsoluteTestDataPath() + "groovy/refactoring/rename/" + testFile);

      JavaCodeInsightTestFixture fixture = getFixture();
      fixture.configureByText(GroovyFileType.GROOVY_FILE_TYPE, list.get(0));

      PsiReference ref = fixture.getFile().findReferenceAt(fixture.getEditor().getCaretModel().getOffset());
      final PsiElement resolved = ref == null ? null : ref.resolve();
      if (resolved instanceof PsiMethod method && !(resolved instanceof GrAccessorMethod)) {
        String name = method.getName();
        String newName = createNewNameForMethod(name);
        renameAtCaret(newName);
      }
      else if (resolved instanceof GrAccessorMethod method) {
        GrField field = method.getProperty();
        renameWithAccessor(field, method, createNewNameForMethod(method.getName()));
      }
      else {
        renameAtCaret("newName");
      }
      PostprocessReformattingAspect.getInstance(getProject()).doPostponedFormatting();
      fixture.checkResult(list.get(1));
    });
  }

  private static String createNewNameForMethod(final String name) {
    return ReadAction.computeBlocking(() -> {
      String newName = "newName";
      if (name.startsWith("get")) {
        newName = "get" + StringUtil.capitalize(newName);
      }
      else if (name.startsWith("is")) {
        newName = "is" + StringUtil.capitalize(newName);
      }
      else if (name.startsWith("set")) {
        newName = "set" + StringUtil.capitalize(newName);
      }
      return newName;
    });
  }

  @Disabled("The fix requires major changes in property resolution and platform renamer")
  @Test
  public void recursivePathRename() {
    JavaCodeInsightTestFixture fixture = getFixture();
    PsiFile file = fixture.configureByText("SomeBean.groovy", """
      class SomeBean {
      
        SomeBean someBean<caret>
      
        static {
          new SomeBean().someBean.someBean.someBean.someBean.toString()
        }
      }
      """);
    runInEdtAndWait(() -> {
      renameAtCaret("b");
      Assertions.assertEquals("""
                            class SomeBean {
                          
                              SomeBean b
                          
                              static {
                                new SomeBean().b.b.b.b.toString()
                              }
                            }
                            """, file.getText());
    });
  }

  @Test
  public void dontAutoRenameDynamicallyTypeUsage() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.configureByText("a.groovy", """
      class Goo {
        def pp<caret>roject() {}
      }
      
      new Goo().pproject()
      
      def foo(p) {
        p.pproject()
      }
      """);
    runInEdtAndWait(() -> {
      GrMethod method =
        PsiTreeUtil.findElementOfClassAtOffset(fixture.getFile(), fixture.getEditor().getCaretModel().getOffset(), GrMethod.class, false);
      UsageInfo[] usages = RenameUtil.findUsages(method, "project", false, false, Map.of(method, "project"));
      Assertions.assertEquals(1, (usages[0].isNonCodeUsage ? 1 : 0) + (usages[1].isNonCodeUsage ? 1 : 0));
    });
  }

  @Test
  public void renameAliasImportedProperty() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.addFileToProject("Foo.groovy", """
      class Foo {
      static def bar
      }""");
    fixture.configureByText("a.groovy", """
      import static Foo.ba<caret>r as foo
      
      print foo
      print getFoo()
      setFoo(2)
      foo = 4""");
    runInEdtAndWait(() -> rename(fixture.findClass("Foo").getFields()[0], "newName"));
    fixture.checkResult("""
                               import static Foo.newName as foo
                               
                               print foo
                               print getFoo()
                               setFoo(2)
                               foo = 4""");
  }

  @Test
  public void renameAliasImportedClass() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.addFileToProject("Foo.groovy", """
      class Foo {
      static def bar
      }""");
    fixture.configureByText("a.groovy", """
      import Foo as Bar
      Bar bar = new Bar()
      """);
    runInEdtAndWait(() -> rename(fixture.findClass("Foo"), "F"));
    fixture.checkResult("""
                               import F as Bar
                               Bar bar = new Bar()
                               """);
  }

  @Test
  public void renameAliasImportedMethod() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.addFileToProject("Foo.groovy", """
      class Foo {
      static def bar(){}
      }""");
    fixture.configureByText("a.groovy", """
      import static Foo.bar as foo
      foo()
      """);
    runInEdtAndWait(() -> rename(fixture.findClass("Foo").findMethodsByName("bar", false)[0], "b"));
    fixture.checkResult("""
                               import static Foo.b as foo
                               foo()
                               """);
  }

  @Test
  public void renameAliasImportedField() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.addFileToProject("Foo.groovy", """
      class Foo {
      public static bar
      }""");
    fixture.configureByText("a.groovy", """
      import static Foo.ba<caret>r as foo
      
      print foo
      foo = 4""");
    runInEdtAndWait(() -> rename(fixture.findClass("Foo").getFields()[0], "newName"));
    fixture.checkResult("""
                               import static Foo.newName as foo

                               print foo
                               foo = 4""");
  }

  @Test
  public void renameStaticImportedJavaMethod() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.addFileToProject("p/Util.java", """
      package p;
      public class Util {
        public static int bar() { return 1; }
      }""");
    fixture.configureByText("a.groovy", """
      import static p.Util.bar
      print bar()
      """);
    runInEdtAndWait(() -> rename(fixture.findClass("p.Util").findMethodsByName("bar", false)[0], "baz"));
    fixture.checkResult("""
                          import static p.Util.baz
                          print baz()
                          """);
  }

  @Test
  public void renameImportedJavaClass() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.addFileToProject("p/Widget.java", """
      package p;
      public class Widget {}""");
    fixture.configureByText("a.groovy", """
      import p.Widget
      print new Widget()
      """);
    runInEdtAndWait(() -> rename(fixture.findClass("p.Widget"), "Gadget"));
    fixture.checkResult("""
                          import p.Gadget
                          print new Gadget()
                          """);
  }

  @Test
  public void inplaceRename() {
    doInplaceRenameTest();
  }

  @Test
  public void inplaceRenameWithGetter() {
    doInplaceRenameTest();
  }

  @Test
  public void inplaceRenameWithStaticField() {
    doInplaceRenameTest();
  }

  @Test
  public void inplaceRenameOfClosureImplicitParameter() {
    doInplaceRenameTest();
  }

  @Test
  public void renameClassWithLiteralUsages() {
    JavaCodeInsightTestFixture fixture = getFixture();
    PsiFile file = fixture.addFileToProject("aaa.groovy", """
            class Foo {
              Foo(int a) {}
            }
            def x = [2] as Foo
            def y  = ['super':2] as Foo
      """);
    runInEdtAndWait(() -> {
      fixture.configureFromExistingVirtualFile(file.getVirtualFile());
      rename(fixture.findClass("Foo"), "Bar");
    });
    fixture.checkResult("""
                                     class Bar {
                                       Bar(int a) {}
                                     }
                                     def x = [2] as Bar
                                     def y  = ['super':2] as Bar
                               """);
  }

  @Test
  public void extensionOnClassRename() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.configureByText("Foo.gy", "class Foo {}");
    runInEdtAndWait(() -> {
      rename(fixture.findClass("Foo"), "Bar");
      Assertions.assertEquals("gy", fixture.getFile().getVirtualFile().getExtension());
    });
  }

  @Test
  public void renameJavaUsageFail() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.addFileToProject("Bar.java", """
      class Bar {
        void bar() {
          new Foo().foo();
        }
      }""");
    fixture.configureByText("Foo.groovy", """
      class Foo {
        def foo() {}
      }""");
    runInEdtAndWait(() -> {
      try {
        rename(fixture.findClass("Foo").getMethods()[0], "'newName'");
      }
      catch (BaseRefactoringProcessor.ConflictsInTestsException e) {
        Assertions.assertEquals("<b><code>'newName'</code></b> is not a correct identifier to use in <b><code>new Foo().foo</code></b>",
                            e.getMessage());
        return;
      }
      Assertions.fail();
    });
  }

  @Test
  public void renameJavaPrivateField() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.addFileToProject("Foo.java", """
      public class Foo {
        private int field;
      }""");
    fixture.configureByText("Bar.groovy", """
      print new Foo(field: 2)
      """);
    runInEdtAndWait(() -> rename(fixture.findClass("Foo").getFields()[0], "anotherOneName"));
    fixture.checkResult("""
                               print new Foo(anotherOneName: 2)
                               """);
  }

  @Test
  public void renameProp() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.configureByText("Foo.groovy", """
      class Book {
          String title
      }
      
      class Test {
       def testBook(){
            def book = new Book()
      
            book.with {
                title = 'Test'
            }
        }
      }""");
    runInEdtAndWait(() -> new PropertyRenameHandler().invoke(getProject(), new PsiElement[]{fixture.findClass("Book").getFields()[0]}, null));
    fixture.checkResult("""
                               class Book {
                                   String s
                               }
                               
                               class Test {
                                def testBook(){
                                     def book = new Book()
                               
                                     book.with {
                                         s = 'Test'
                                     }
                                 }
                               }""");
  }

  private void doInplaceRenameTest() {
    runInEdtAndWait(() -> {
      String prefix = "/" + StringUtil.capitalize(getTestName());
      JavaCodeInsightTestFixture fixture = getFixture();
      fixture.configureByFile(prefix + ".groovy");
      CommandProcessor.getInstance().executeCommand(getProject(), () -> {
        CodeInsightTestUtil.doInlineRename(new GrVariableInplaceRenameHandler(), "foo", fixture);
      }, "Rename", null);
      fixture.checkResultByFile(prefix + "_after.groovy");
    });
  }

  @Test
  public void renameJavaGetter() {
    getFixture().configureByText("J.java", """
      class J {
        int ge<caret>tFoo() {return 2;}
      }
      """);
    PsiFile groovyFile = getFixture().addFileToProject("g.groovy", """
      print new J().foo""");
    runInEdtAndWait(() -> {
      renameAtCaret("getAbc");
      Assertions.assertEquals("""
                            print new J().abc""", groovyFile.getText());
    });
  }

  @Test
  public void methodWithSpacesRename() {
    JavaCodeInsightTestFixture fixture = getFixture();
    GroovyFile file = (GroovyFile)fixture.configureByText("_A.groovy", """
      class X {
        def foo(){}
      }
      
      new X().foo()
      """);
    runInEdtAndWait(() -> {
      GrMethod method = ((GrTypeDefinition)file.getClasses()[0]).getCodeMethods()[0];
      rename(method, "f oo");
    });
    fixture.checkResult("""
                               class X {
                                 def 'f oo'(){}
                               }
                               
                               new X().'f oo'()
                               """);
  }

  @Test
  public void methodWithSpacesRenameInJava() {
    JavaCodeInsightTestFixture fixture = getFixture();
    GroovyFile file = (GroovyFile)fixture.addFileToProject("_A.groovy", """
      class X {
        def foo(){}
      }
      
      new X().foo()
      """);
    runInEdtAndWait(() -> {
      GrMethod method = ((GrTypeDefinition)file.getClasses()[0]).getCodeMethods()[0];
      fixture.configureByText("Java.java", """
        class Java {
          void ab() {
            new X().foo()
          }
        }""");
      try {
        rename(method, "f oo");
        Assertions.fail();
      }
      catch (BaseRefactoringProcessor.ConflictsInTestsException ignored) {
      }
    });
  }

  @Test
  public void tupleConstructor() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.configureByText("a.groovy", """
          import groovy.transform.TupleConstructor
          
          @TupleConstructor
          class X<caret>x {}
          """);
    runInEdtAndWait(() -> renameAtCaret("Yy"));
    fixture.checkResult("""
                      import groovy.transform.TupleConstructor
                      
                      @TupleConstructor
                      class Y<caret>y {}
                      """);
  }

  @Test
  public void constructor() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.configureByText("a.groovy", """
          class Foo {
            def Fo<caret>o() {}
          }
          """);
    runInEdtAndWait(() -> renameAtCaret("Bar"));
    fixture.checkResult("""
                      class Bar {
                        def Ba<caret>r() {}
                      }
                      """);
  }

  @Test
  public void stringNameForMethod() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.configureByText(GroovyFileType.GROOVY_FILE_TYPE, "def fo<caret>o() {}");
    runInEdtAndWait(() -> renameAtCaret("import"));
    fixture.checkResult("def 'import'() {}");
  }

  @Test
  public void constructorAndSuper() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.configureByText(GroovyFileType.GROOVY_FILE_TYPE, """
          class B<caret>ase {
            def Base() {}
          }
          class Inheritor extends Base {
            def Inheritor() {
              super()
            }
          }
          """);
    runInEdtAndWait(() -> renameAtCaret("Bassse"));
    fixture.checkResult("""
                      class Bassse {
                        def Bassse() {}
                      }
                      class Inheritor extends Bassse {
                        def Inheritor() {
                          super()
                        }
                      }
                      """);
  }

  @Test
  public void overridenMethodWithOptionalParams() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.configureByText(GroovyFileType.GROOVY_FILE_TYPE, """
          class Base {
            void fo<caret>o(){}
          }
          
          class Inheritor extends Base {
            void foo(int x = 5) {}
          }
          
          new Base().foo()
          new Inheritor().foo()
          new Inheritor().foo(2)
          """);
    runInEdtAndWait(() -> renameAtCaret("bar"));
    fixture.checkResult("""
                      class Base {
                        void ba<caret>r(){}
                      }
                      
                      class Inheritor extends Base {
                        void bar(int x = 5) {}
                      }
                      
                      new Base().bar()
                      new Inheritor().bar()
                      new Inheritor().bar(2)
                      """);
  }

  @Test
  public void renameScriptFile() {
    JavaCodeInsightTestFixture fixture = getFixture();
    final PsiFile file = fixture.configureByText("Abc.groovy", "print new Abc()\n");
    runInEdtAndWait(() -> rename(file, "Abcd.groovy"));
    fixture.checkResult("print new Abcd()\n");
  }

  @Test
  public void renameScriptFileToTextFile() {
    doTestRenameScriptFileToTextFile("Abc.txt");
  }

  @Test
  public void renameScriptFileToTextFileWithInvalidClassName() {
    doTestRenameScriptFileToTextFile("my-notes.txt");
  }

  private void doTestRenameScriptFileToTextFile(String newName) {
    JavaCodeInsightTestFixture fixture = getFixture();
    runInEdtAndWait(() -> {
      VirtualFile file = fixture.configureByText("Abc.groovy", "print new Abc()\n").getVirtualFile();
      rename(fixture.getFile(), newName);
      Assertions.assertEquals(newName, file.getName());
      Assertions.assertEquals(PlainTextLanguage.INSTANCE, PsiManager.getInstance(fixture.getProject()).findFile(file).getLanguage());
      Assertions.assertEquals("print new Abc()\n", FileDocumentManager.getInstance().getDocument(file).getText());
    });
  }

  @Test
  public void traitField() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.configureByText("a.groovy", """
          trait T {
              public int f<caret>oo = 5
          
              def bar() {
                  print foo
              }
          }
          
          class X implements T {
             def bar() {
                print T__foo
             }
          }
          
          trait T2 extends T {
              def bar() {
                  print T__foo
              }
          }
          """);
    runInEdtAndWait(() -> renameAtCaret("baz"));
    fixture.checkResult("""
                      trait T {
                          public int baz = 5
                      
                          def bar() {
                              print baz
                          }
                      }
                      
                      class X implements T {
                         def bar() {
                            print T__baz
                         }
                      }
                      
                      trait T2 extends T {
                          def bar() {
                              print T__baz
                          }
                      }
                      """);
  }

  @Test
  public void renameReflectedMethodWithOverloads() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.configureByText("_.groovy", """
          class A {
            def fo<caret>o(a, b, c = 1) {}
            def foo(d = 2) {}
          }
          """);
    runInEdtAndWait(() -> fixture.renameElementAtCaretUsingHandler("foo1"));
    fixture.checkResult("""
                      class A {
                        def foo1(a, b, c = 1) {}
                        def foo1(d = 2) {}
                      }
                      """);
  }

  @Test
  public void importCollisionInJavaAfterClassRename() {
    JavaCodeInsightTestFixture fixture = getFixture();
    PsiFile usage = fixture.addFileToProject("Usage.java", """
      import java.util.*;
      
      class C implements List, p.MyList {}
      """);
    fixture.addFileToProject("p/intentionallyNonClassName.groovy", "package p; class MyList {}");
    runInEdtAndWait(() -> {
      rename(fixture.findClass("p.MyList"), "List");
      Assertions.assertEquals(
        """
          import java.util.*;
        
          class C implements List, p.List {}
          """,
        usage.getText());
    });
  }

  @Test
  public void patternVariableWithContextualKeyword() {
    JavaCodeInsightTestFixture fixture = getFixture();
    fixture.configureByText("a.groovy", """
      class A{}
      class B extends A{}
      def foo() {
        A a = new B()
        if (a instanceof B some<caret>Name) {
          someName.toString()
        }
      }
      """);
    runInEdtAndWait(() -> renameAtCaret("var"));
    fixture.checkResult("""
      class A{}
      class B extends A{}
      def foo() {
        A a = new B()
        if (a instanceof B var) {
          var.toString()
        }
      }
      """);
  }

  /** Renames the element at the caret with the automatic renames that the settings enable; the twin on the ModPlan engine overrides it. */
  protected void runRenameRefactoringWithAutomaticRenames(String newName) {
    runInEdtAndWait(() -> {
      PsiElement element = getFixture().getElementAtCaret();
      RenameRefactoring renameRefactoring = RefactoringFactory.getInstance(getProject())
        .createRename(element, newName, false, false);
      renameRefactoring.respectEnabledAutomaticRenames();
      renameRefactoring.run();
    });
  }

  @Test
  public void autoRenameParams() {
    @Language("Groovy")
    String fileText = """
      package test
      
      class BaseClass {
        def foo(String <caret>s, int i) {}
      }
      
      class SubClass extends BaseClass {
        @Override
        def foo(String s, int i) {}
      }
      """;

    getFixture().configureByText("a.groovy", fileText);
    runRenameRefactoringWithAutomaticRenames("newName");

    @Language("Groovy")
    String resultText = """
      package test
      
      class BaseClass {
        def foo(String <caret>newName, int i) {}
      }
      
      class SubClass extends BaseClass {
        @Override
        def foo(String newName, int i) {}
      }
      """;
    getFixture().checkResult(resultText);
  }

  @Test
  public void autoRenameParams_doNotRenameSupers() {
    @Language("Groovy")
    String fileText = """
      package test
      
      class BaseClass {
        def foo(String s, int i) {}
      }
      
      class SubClass extends BaseClass {
        @Override
        def foo(String <caret>s, int i) {}
      }
      
      class AnotherSubClass extends SubClass {
        @Override
        def foo(String s, int i) {}
      }
      """;

    getFixture().configureByText("a.groovy", fileText);
    runRenameRefactoringWithAutomaticRenames("newName");

    @Language("Groovy")
    String resultText = """
      package test
      
      class BaseClass {
        def foo(String s, int i) {}
      }
      
      class SubClass extends BaseClass {
        @Override
        def foo(String <caret>newName, int i) {}
      }
      
      class AnotherSubClass extends SubClass {
        @Override
        def foo(String newName, int i) {}
      }
      """;
    getFixture().checkResult(resultText);
  }

  @Test
  public void autoRenameParamsWithJavaSuper() {
    @Language("Java")
    String javaText = """
      package test
      
      public class BaseClass {
        public void foo(String <caret>s, int i) {}
      }
      """;
    @Language("Groovy")
    String groovyText = """
      package test
      
      class SubClass extends BaseClass {
        @Override
        def foo(String s, int i) {}
      }
      
      class AnotherSubClass extends SubClass {
        @Override
        def foo(String s, int i) {}
      }
      """;

    getFixture().addFileToProject("test/a.groovy", groovyText);
    getFixture().configureByText("BaseClass.java", javaText);
    runRenameRefactoringWithAutomaticRenames("str");

    @Language("Java")
    String resultJavaText = """
      package test
      
      public class BaseClass {
        public void foo(String <caret>str, int i) {}
      }
      """;
    @Language("Groovy")
    String resultGroovyText = """
      package test
      
      class SubClass extends BaseClass {
        @Override
        def foo(String str, int i) {}
      }
      
      class AnotherSubClass extends SubClass {
        @Override
        def foo(String str, int i) {}
      }
      """;
    getFixture().checkResult(resultJavaText, true);
    getFixture().checkResult("test/a.groovy", resultGroovyText, true);
  }

  @Test
  public void autoRenameParamsWithJavaSub() {
    @Language("Java")
    String javaText = """
      package test
      
      public class SubClass extends BaseClass {
           @Override
           public Object foo(String s, int i) {
               return super.foo(s, i);
           }
       }
      """;
    @Language("Groovy")
    String groovyText = """
      package test
      
      class BaseClass {
        def foo(String <caret>s, int i) {}
      }
      
      class AnotherSubClass extends SubClass {
        @Override
        def foo(String s, int i) {}
      }
      """;

    getFixture().addFileToProject("test/SubClass.java", javaText);
    getFixture().configureByText("a.groovy", groovyText);
    runRenameRefactoringWithAutomaticRenames("str");

    @Language("Java")
    String resultJavaText = """
      package test
      
      public class SubClass extends BaseClass {
           @Override
           public Object foo(String str, int i) {
               return super.foo(str, i);
           }
       }
      """;
    @Language("Groovy")
    String resultGroovyText = """
      package test
      
      class BaseClass {
        def foo(String <caret>str, int i) {}
      }
      
      class AnotherSubClass extends SubClass {
        @Override
        def foo(String str, int i) {}
      }
      """;
    getFixture().checkResult(resultGroovyText, true);
    getFixture().checkResult("test/SubClass.java", resultJavaText, true);
  }
}
