// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.refactoring.classes.extractSuperclass;

import com.intellij.idea.TestFor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtil;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyClassRefactoringTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.refactoring.classes.membersManager.MembersManager;
import com.jetbrains.python.refactoring.classes.membersManager.PyMemberInfo;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import static com.jetbrains.python.fixtures.PyClassRefactoringTestFixtures.pyClassRefactoringFixture;
import static com.jetbrains.python.fixtures.PyTestFixture.getVirtualFileByName;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author Dennis.Ushakov
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Refactoring
@Layers.Functional
public final class PyExtractSuperclassTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyClassRefactoringTestFixture> refactoring = pyClassRefactoringFixture(moduleFixture, "extractsuperclass");


  // PY-21099
  @Test
  public void testClassPropertyDependsOnMethod() {
    doSimpleTest("C", "Spam", null, true, true, ".__add__", "#__radd__");
  }

  // Checks if class explicitly extends object we shall move it even in Py3K (PY-19137)
  @Test
  public void testPy3ParentHasObject() {
    doSimpleTest("Child", "Parent", null, true, false, ".spam");
  }

  // Ensures refactoring works even if memeberInfo has null element (no npe: PY-19136)
  @Test
  public void testFieldsNpe() {
    doSimpleTest("Basic", "Ancestor", null, true, false, ".__init__", "#a", "#b", ".func1");
  }

  // Checks that moving methods between files moves imports as well
  @Test
  public void testImportMultiFile() {
    multiFileTestHelper(".do_useful_stuff", false);
  }

  // Checks that moving methods between files moves superclass expressions as well
  @Test
  public void testMoveExtends() {
    multiFileTestHelper("TheParentOfItAll", false);
  }

  // Checks that moving methods between files moves superclass expressions regardless import style (q.name or name)
  @Test
  public void testMoveExtendsCheckReference() {
    multiFileTestHelper("TheParentOfItAll", false);
  }

  // Extracts method as abstract
  @Test
  public void testMoveAndMakeAbstract() {
    refactoring.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      multiFileTestHelper(".foo_method", true);
    });
  }

  // Extracts method as abstract and ensures that newly created class imports ABC in Py3
  @Test
  public void testMoveAndMakeAbstractImportExistsPy3() {
    multiFileTestHelper(".foo_method", true);
  }

  /**
   * Moves member from class <pre>MyClass</pre> in module <pre>source_module</pre> to class <pre>NewParent</pre> in module <pre>dest_module</pre>.
   * Ensures it is moved correctly.
   *
   * @param memberToMove name of the member to move
   */
  private void multiFileTestHelper(@NotNull final String memberToMove, final boolean toAbstract) {
    CodeInsightTestFixture myFixture = refactoring.get().getFixture();
    final String[] modules = {"dest_module", "source_module"};
    refactoring.get().configureMultiFile(ArrayUtil.mergeArrays(modules, "shared_module"));
    myFixture.configureByFile("source_module.py");
    final String sourceClass = "MyClass";
    EdtTestUtil.runInEdtAndWait(() -> {
      final PyMemberInfo<PyElement> member = refactoring.get().findMemberInfo(sourceClass, memberToMove);
      member.setToAbstract(toAbstract);
      final String destUrl = myFixture.getFile().getVirtualFile().getParent().findChild("dest_module.py").getUrl();
      WriteCommandAction.writeCommandAction(myFixture.getProject()).run(
        () -> PyExtractSuperclassHelper.extractSuperclass(refactoring.get().findClass(sourceClass), Collections.singleton(member), "NewParent", destUrl));
      refactoring.get().checkMultiFile(modules);
    });
  }

  @Test
  public void testSimple() {
    doSimpleTest("Foo", "Suppa", null, true, false, ".foo");
  }

  @Test
  public void testInstanceNotDeclaredInInit() {
    doSimpleTest("Child", "Parent", null, true, false, "#eggs");
  }

  @Test
  public void testWithSuper() {
    doSimpleTest("Foo", "Suppa", null, true, false, ".foo");
  }

  @Test
  public void testWithImport() {
    doSimpleTest("A", "Suppa", null, false, false, ".foo");
  }

  // PY-12175
  @Test
  public void testImportNotBroken() {
    refactoring.get().getFixture().copyFileToProject("refactoring/extractsuperclass/shared.py", "shared.py");
    doSimpleTest("Source", "DestClass", null, true, false, "SharedClass");
  }

  // PY-12175 but between several files
  @Test
  public void testImportNotBrokenManyFiles() {
    multiFileTestHelper("SharedClass", false);
  }

  @Test
  public void testMoveFields() {
    doSimpleTest("FromClass", "ToClass", null, true, false, "#instance_field", "#CLASS_FIELD");
  }

  @Test
  public void testProperties() {
    doSimpleTest("FromClass", "ToClass", null, true, false, "#C", "#a", "._get", ".foo");
  }

  // PY-16747
  @Test
  public void testAbstractMethodDocStringIndentationPreserved() {
    refactoring.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      doSimpleTest("B", "A", null, true, true, ".m");
    });
  }

  // PY-44858
  @Test
  public void testExtractNotCreateInitInAnotherDir() throws IOException {
    String pathToSuperclass = "b";
    doTestNotCreateInitCommon(pathToSuperclass);
  }

  // PY-44858
  @Test
  public void testExtractNotCreateInitInSameDir() throws IOException {
    String pathToSuperclass = "a";
    doTestNotCreateInitCommon(pathToSuperclass);
  }

  // PY-44858
  @Test
  public void testExtractNotCreateInitInParentDir() throws IOException {
    String pathToSuperclass = "a/b";
    doTestNotCreateInitCommon(pathToSuperclass);
  }

  // PY-44858
  @Test
  public void testExtractNotCreateInitInChildDir() throws IOException {
    String pathToSuperclass = "b";
    doTestNotCreateInitCommon(pathToSuperclass);
  }

  private void doTestNotCreateInitCommon(@NotNull String pathToSuperclass) {
    doComparingDirectories((vFile) -> {
      String className = "Foo";
      String superclassName = "Suppa";
      PyClass clazz = refactoring.get().findClass(className);
      List<PyMemberInfo<PyElement>> members = new ArrayList<>();
      PyElement member = refactoring.get().findMember(className, ".foo");
      members.add(MembersManager.findMember(clazz, member));

      WriteCommandAction.writeCommandAction(refactoring.get().getFixture().getProject()).run(() -> {
        String path = vFile.getPath() + "/" + pathToSuperclass + "/suppa.py";
        PyExtractSuperclassHelper.extractSuperclass(clazz, members, superclassName, path);
      });
    });
  }

  // PY-16770
  @Test
  public void testAbstractMethodDocStringPrefixPreserved() {
    refactoring.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      doSimpleTest("B", "A", null, true, true, ".m");
    });
  }

  private void doSimpleTest(final String className,
                            final String superclassName,
                            final String expectedError,
                            final boolean sameFile,
                            boolean asAbstract, final String... membersName) {
    CodeInsightTestFixture myFixture = refactoring.get().getFixture();
    try {
      String baseName = "refactoring/extractsuperclass/" + refactoring.get().getTestName(true);
      myFixture.configureByFile(baseName + ".before.py");
      EdtTestUtil.runInEdtAndWait(() -> {
        final PyClass clazz = refactoring.get().findClass(className);
        final List<PyMemberInfo<PyElement>> members = new ArrayList<>();
        for (String memberName : membersName) {
          final PyElement member = refactoring.get().findMember(className, memberName);
          final PyMemberInfo<PyElement> memberInfo = MembersManager.findMember(clazz, member);
          memberInfo.setToAbstract(asAbstract);
          members.add(memberInfo);
        }

        WriteCommandAction.writeCommandAction(myFixture.getProject()).run(() -> {
          final String url = sameFile ? myFixture.getFile().getVirtualFile().getUrl() :
                             myFixture.getFile().getVirtualFile().getParent().getUrl();
          PyExtractSuperclassHelper.extractSuperclass(clazz, members, superclassName, url);
        });
        myFixture.checkResultByFile(baseName + ".after.py");
      });
    }
    catch (Exception e) {
      if (expectedError == null) throw e;
      assertEquals(expectedError, e.getMessage());
    }
  }

  @Test
  public void testMultifileNew() {
    doComparingDirectories(projectRoot -> {
      final String className = "Foo";
      final String superclassName = "Suppa";
      final PyClass clazz = refactoring.get().findClass(className);
      final List<PyMemberInfo<PyElement>> members = new ArrayList<>();
      final PyElement member = refactoring.get().findMember(className, ".foo");
      members.add(MembersManager.findMember(clazz, member));
      WriteCommandAction.writeCommandAction(refactoring.get().getFixture().getProject()).run(() -> {
        PyExtractSuperclassHelper.extractSuperclass(clazz, members, superclassName, projectRoot.getPath() + "/a/b/target.py");
      });
    });
  }

  @Test
  public void testMultifileAppend() {
    doComparingDirectories(projectRoot -> {
      final String className = "Foo";
      final String superclassName = "Suppa";
      final PyClass clazz = refactoring.get().findClass(className);
      final List<PyMemberInfo<PyElement>> members = new ArrayList<>();
      final PyElement member = refactoring.get().findMember(className, ".foo");
      members.add(MembersManager.findMember(clazz, member));
      WriteCommandAction.writeCommandAction(refactoring.get().getFixture().getProject()).run(() -> {
        //TODO: Test via presenter
        PyExtractSuperclassHelper.extractSuperclass(clazz, members, superclassName, projectRoot.getPath() + "/a/b/foo.py");
      });
    });
  }

  @TestFor(issues = "PY-84718")
  @Test
  public void testMoveExtendsExistingDottedModuleImport() {
    doComparingDirectories(projectRoot -> {
      final PyClass clazz = refactoring.get().findClass("Foo");
      final PyMemberInfo<PyElement> member = refactoring.get().findMemberInfo("Foo", "Base");
      WriteCommandAction.writeCommandAction(refactoring.get().getFixture().getProject()).run(() -> {
        PyExtractSuperclassHelper.extractSuperclass(clazz, Collections.singleton(member), "Suppa", projectRoot.getPath() + "/pkg/dest.py");
      });
    });
  }

  // PY-46099
  @Test
  public void testNoClassCastExceptionInCopiedFunctionWithClassInitAndMethodCall() {
    doSimpleTest("Baz", "Bar", null, true, false, ".baz");
  }

  // PY-16221
  @Test
  public void testFromFutureImports() {
    multiFileTestHelper(".foo", false);
  }

  private void doComparingDirectories(@NotNull Consumer<VirtualFile> testDirConsumer) {
    CodeInsightTestFixture myFixture = refactoring.get().getFixture();
    final String root = "/refactoring/extractsuperclass/" + refactoring.get().getTestName(true);
    final String rootBefore = root + "/before";
    final String rootAfter = root + "/after";

    final VirtualFile testDir = myFixture.copyDirectoryToProject(rootBefore, "");
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments();

      testDirConsumer.accept(testDir);

      final VirtualFile expectedDir = getVirtualFileByName(PythonTestUtil.getTestDataPath() + rootAfter);
      try {
        PlatformTestUtil.assertDirectoriesEqual(expectedDir, testDir);
      }
      catch (IOException e) {
        throw new RuntimeException(e);
      }
    });
  }
}