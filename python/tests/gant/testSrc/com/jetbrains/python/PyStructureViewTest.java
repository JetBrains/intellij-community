// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.icons.AllIcons;
import com.intellij.ide.util.treeView.smartTree.TreeElement;
import com.intellij.idea.TestFor;
import com.intellij.navigation.ItemPresentation;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.psi.PsiElement;
import com.intellij.psi.SyntaxTraverser;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.StructureViewComponentTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ui.tree.TreeUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PyTypeAliasStatement;
import com.jetbrains.python.structureView.PyStructureViewElement;
import org.junit.jupiter.api.Test;

import javax.swing.Icon;
import javax.swing.JTree;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.FutureTask;

import static com.intellij.testFramework.PlatformTestUtil.assertTreeEqual;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class PyStructureViewTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  private static final String TEST_DIRECTORY = "structureView/";

  @Test
  @TestFor(issues = "PY-94801", classes = PyStructureViewElement.class)
  public void testDeepAttributeChain() throws Exception {
    var fixture = py.get().getFixture();
    int depth = 12_000;
    String chain = "root" + ".part".repeat(depth);
    var file = (PyFile)fixture.configureByText("deep.py", """
      first = second = %1$s
      assert check(value=(%1$s))
      assert %1$s[0]

      if True:
          def visible():
              pass
      """.formatted(chain));

    var visitedReferences = new ArrayList<PyReferenceExpression>();
    var structure = new PyStructureViewElement(file) {
      @Override
      protected boolean isWorthyItem(PsiElement element, PsiElement parent) {
        if (element instanceof PyReferenceExpression reference) {
          visitedReferences.add(reference);
        }
        return super.isWorthyItem(element, parent);
      }
    };
    int referenceCount = ReadAction.computeBlocking(() -> SyntaxTraverser.psiTraverser(file).filter(PyReferenceExpression.class).size());
    assertThat(referenceCount).isEqualTo(3 * (depth + 1) + 1);
    var names = computeWithSmallStack(file, () -> childNames(structure));
    assertThat(names).containsExactly("first", "second", "visible");
    assertThat(visitedReferences).hasSize(1);
  }

  @Test
  @TestFor(issues = "PY-94801", classes = PyStructureViewElement.class)
  public void testDeepBinaryExpression() throws Exception {
    var fixture = py.get().getFixture();
    var file = (PyFile)fixture.configureByText("deep.py", """
      total = 1%s

      def visible():
          pass
      """.formatted(" + 1".repeat(12_000)));

    var names = computeWithSmallStack(file, () -> childNames(new PyStructureViewElement(file)));
    assertThat(names).containsExactly("total", "visible");
  }

  @Test
  @TestFor(issues = "PY-94801", classes = PyStructureViewElement.class)
  public void testDeepAttributeChainInMethod() throws Exception {
    var fixture = py.get().getFixture();
    var file = (PyFile)fixture.configureByText("deep.py", """
      class Holder:
          def method(self):
              self.attr = %1$s
              assert %1$s
      """.formatted("root" + ".part".repeat(12_000)));

    var names = computeWithSmallStack(file, () -> childNames(new PyStructureViewElement(file).getChildren()[0]));
    assertThat(names).startsWith("method", "attr");
  }

  /**
   * Loads all PSI of {@code file}, then runs {@code computation} in a read action on a thread with a 256 KB stack.
   * A recursion over a deep PSI tree overflows this stack.
   */
  private static <T> T computeWithSmallStack(PyFile file, ThrowableComputable<T, RuntimeException> computation) throws Exception {
    ReadAction.computeBlocking(() -> SyntaxTraverser.psiTraverser(file).traverse().size());
    var task = new FutureTask<T>(() -> ReadAction.computeBlocking(computation));
    new Thread(null, task, "PyStructureViewTest small stack", 256 * 1024).start();
    return task.get();
  }

  private static List<String> childNames(TreeElement element) {
    return Arrays.stream(element.getChildren())
      .map(node -> ((PyElement)((PyStructureViewElement)node).getValue()).getName())
      .toList();
  }

  @Test
  public void testBaseClassNames() {
    py.get().getFixture().configureByFiles(TEST_DIRECTORY + "baseClassNames.py",
                               TEST_DIRECTORY + "lib1.py");
    doTest("""
             -baseClassNames.py
              -B1
               f(self, x)
              -B2(object)
               g(x)
              -C(B1, B2)
              -D1(C)
              -D2(C)
              -D3(lib1.C)
              -D4(foo.bar.C)
             """,
           false);
  }

  // PY-3371
  @Test
  public void testAttributes() {
    py.get().getFixture().configureByFile(TEST_DIRECTORY + "attributes.py");
    doTest("""
             -attributes.py
              -B(object)
               f(self, x)
               __init__(self, x, y)
               g(cls, x)
               c1
               c2
               i1
               i2
               i3
              g1
              -C(B)
               __init__(self, x, y)
               h(self)
               c2
               c3
               i3
               i4
               i5
              g2
             """,
           false);
  }

  // PY-3936
  @Test
  public void testInherited() {
    py.get().getFixture().configureByFile(TEST_DIRECTORY + "inherited.py");
    doTest("""
             -inherited.py
              -C(object)
               f(self, x)
               __str__(self)
               x
               __class__(self)
               __init__(self)
               __new__(cls)
               __setattr__(self, name, value, /)
               __delattr__(self, name, /)
               __eq__(self, value, /)
               __ne__(self, value, /)
               __repr__(self)
               __hash__(self)
               __format__(self, format_spec, /)
               __getattribute__(self, name, /)
               __sizeof__(self)
               __reduce__(self)
               __reduce_ex__(self, protocol, /)
               __getstate__(self)
               __dir__(self)
               __init_subclass__(cls)
               __subclasshook__(cls, subclass, /)
               __annotations__
               __dict__
               __doc__
               __module__
             """,
           true);
  }

  // EA-83566
  @Test
  public void testInvalidatedElement() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("a.py",
                              "def f():\n" +
                              "    pass");
    final PyFunction function = ReadAction.computeBlocking(() -> myFixture.findElementByText("f", PyFunction.class));
    final PyStructureViewElement node = new PyStructureViewElement(function);
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), function::delete);
    ReadAction.runBlocking(() -> assertNull(node.getValue()));
    final ItemPresentation presentation = ReadAction.computeBlocking(() -> node.getPresentation());
    assertNotNull(presentation);
    final Icon icon = presentation.getIcon(false);
    assertNull(icon);
  }

  // PY-19078
  @Test
  public void testParentImportedWithAs() {
    py.get().getFixture().configureByFiles(TEST_DIRECTORY + "parentImportedWithAs.py", TEST_DIRECTORY + "lib2.py");
    doTest("""
             -parentImportedWithAs.py
              -CLS(P)
               foo(self)
               __class__(self)
               __init__(self)
               __new__(cls)
               __setattr__(self, name, value, /)
               __delattr__(self, name, /)
               __eq__(self, value, /)
               __ne__(self, value, /)
               __str__(self)
               __repr__(self)
               __hash__(self)
               __format__(self, format_spec, /)
               __getattribute__(self, name, /)
               __sizeof__(self)
               __reduce__(self)
               __reduce_ex__(self, protocol, /)
               __getstate__(self)
               __dir__(self)
               __init_subclass__(cls)
               __subclasshook__(cls, subclass, /)
               __annotations__
               __dict__
               __doc__
               __module__
             """,
           true);
  }

  // IJPL-255407
  @Test
  public void testChildrenOfInheritedMembersAreInherited() {
    final PyFile file = (PyFile)py.get().getFixture().configureByText("a.py", """
      class Base:
          class Config:
              frozen = True
          def method(self):
              def helper():
                  pass
      class A(Base):
          def own(self):
              pass
      """);
    final PyClass cls = ReadAction.computeBlocking(() -> file.findTopLevelClass("A"));
    assertNotNull(cls);

    ReadAction.runBlocking(() -> {
      final List<String> ownMembers = new ArrayList<>();
      final List<String> notInheritedNestedInInherited = new ArrayList<>();
      for (TreeElement child : new PyStructureViewElement(cls).getChildren()) {
        final PyStructureViewElement member = (PyStructureViewElement)child;
        if (!member.isInherited()) {
          ownMembers.add(member.getPresentation().getPresentableText());
          continue;
        }
        for (TreeElement nested : member.getChildren()) {
          if (!((PyStructureViewElement)nested).isInherited()) {
            notInheritedNestedInInherited.add(nested.getPresentation().getPresentableText());
          }
        }
      }

      assertEquals(List.of("own(self)"), ownMembers);
      assertThat(notInheritedNestedInInherited).isEmpty();
    });
  }

  @TestFor(issues = "PY-92836")
  @Test
  public void testTypeAliasStatement() {
    py.get().getFixture().configureFromExistingVirtualFile(py.get().getFixture().addFileToProject("a.py", """
      type Pair[T] = tuple[T, T]
      class C:
          type Alias = int
      if True:
          type Conditional = str
      """).getVirtualFile());
    doTest("""
             -a.py
              Pair
              -C
               Alias
              Conditional
             """,
           false);
  }

  @TestFor(issues = "PY-92836")
  @Test
  public void testTypeAliasStatementPresentation() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("a.py", "type Pair[T] = tuple[T, T]\n");
    final PyTypeAliasStatement alias = PsiTreeUtil.findChildOfType(myFixture.getFile(), PyTypeAliasStatement.class);
    assertNotNull(alias);
    final ItemPresentation presentation = ReadAction.computeBlocking(() -> new PyStructureViewElement(alias).getPresentation());
    ReadAction.runBlocking(() -> assertEquals("Pair", presentation.getPresentableText()));
    assertSame(AllIcons.Nodes.Type, presentation.getIcon(false));
  }

  @TestFor(issues = "PY-92836")
  @Test
  public void testNamesBoundOutsideModuleLevelAssignment() {
    py.get().getFixture().configureFromExistingVirtualFile(py.get().getFixture().addFileToProject("a.py", """
      x = 1
      a, b = 1, 2
      if (n := 10) > 5:
          y = 2
      for i in range(3):
          pass
      with open("f") as f:
          pass
      match x:
          case [p, q]:
              pass
      """).getVirtualFile());
    doTest("""
             -a.py
              x
             """,
           false);
  }

  private void doTest(final String expected, final boolean inherited) {
    StructureViewComponentTestUtil.testStructureView(py.get().getFixture(), component -> {
      component.setActionActive("SHOW_INHERITED", !inherited);
      final JTree tree = component.getTree();
      PlatformTestUtil.waitWhileBusy(tree);
      PlatformTestUtil.waitForPromise(TreeUtil.promiseExpandAll(tree));
      assertFalse(tree.isRootVisible());
      assertTreeEqual(tree, expected);
    });
  }
}
