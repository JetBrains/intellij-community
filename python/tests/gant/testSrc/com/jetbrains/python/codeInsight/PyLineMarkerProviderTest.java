/*
 * Copyright 2000-2016 JetBrains s.r.o.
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
package com.jetbrains.python.codeInsight;

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzerSettings;
import com.intellij.codeInsight.daemon.GutterIconNavigationHandler;
import com.intellij.codeInsight.daemon.LineMarkerInfo;
import com.intellij.codeInsight.daemon.impl.LineMarkersPass;
import com.intellij.idea.TestFor;
import com.intellij.lang.ASTNode;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.SyntaxTraverser;
import com.intellij.psi.tree.TokenSet;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.ExtensionTestUtil;
import com.intellij.testFramework.NavigationTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.Consumer;
import com.intellij.util.QueryExecutor;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.jetbrains.python.PyTokenTypes;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.search.PyClassInheritorsSearch;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import javax.swing.JLabel;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Ilya.Kazakevich
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/lineMarkers")
@Subsystems.CodeInsight
@Layers.Functional
public final class PyLineMarkerProviderTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/lineMarkers/");

  private static final int SUBCLASS_COUNT = 20;
  private static final ExtensionPointName<QueryExecutor<PyClass, PyClassInheritorsSearch.SearchParameters>> INHERITORS_SEARCH_EP =
    ExtensionPointName.create("Pythonid.pyClassInheritorsSearch");

  /**
   * Checks method has "up" arrow when overrides, and this arrow works
   */
  @Test
  public void testOverriding() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(true), "");
    myFixture.configureByFile("spam.py");

    final ASTNode functionNode = ReadAction.computeBlocking(() -> myFixture.getElementAtCaret().getNode());
    // We need IDENTIFIER node
    final ASTNode[] functionChildren = functionNode.getChildren(TokenSet.create(PyTokenTypes.IDENTIFIER));
    assert functionChildren.length == 1 : "Wrong number of identifiers: " + functionChildren.length;
    final PsiElement element = functionChildren[0].getPsi();
    LineMarkerInfo<?> lineMarkerInfo = ReadAction.computeBlocking(() -> new PyLineMarkerProvider().getLineMarkerInfo(element));
    assertNotNull(lineMarkerInfo, "No gutter displayed");
    GutterIconNavigationHandler<PsiElement> handler = (GutterIconNavigationHandler<PsiElement>)lineMarkerInfo.getNavigationHandler();
    assertNotNull(handler, "Gutter has no navigation handle");
    final Editor editor = EdtTestUtil.runInEdtAndGet(() -> {
      handler.navigate(new MouseEvent(new JLabel(), 0, 0, 0, 0, 0, 0, false), element);
      NavigationTestUtil.awaitPendingNavigation(myFixture.getProject());
      return FileEditorManager.getInstance(myFixture.getProject()).getSelectedTextEditor();
    });
    assertNotNull(editor, "No editor is open");
    final VirtualFile file = FileDocumentManager.getInstance().getFile(editor.getDocument());
    assertNotNull(file, "The editor has no file");
    assertEquals("eggs.py", file.getName(), "The gutter icon did not navigate to the super method");
    assertEquals(editor.getDocument().getText().indexOf("ham(self)"), EdtTestUtil.runInEdtAndGet(() -> editor.getCaretModel().getOffset()),
                 "The caret did not land on Eggs.ham");
  }

  // PY-4311
  @Test
  public void testSeparatorsNotDisplayedForNestedFunctions() {
    doSingleFileLineMarkersTest(lineMarkers -> {
      assertHasNoSeparator(findElementByName("top_level1", PyFunction.class), lineMarkers);
      assertHasSeparator(findElementByName("top_level2", PyFunction.class), lineMarkers);

      assertHasNoSeparator(findElementByName("nested1", PyFunction.class), lineMarkers);
      assertHasNoSeparator(findElementByName("nested2", PyFunction.class), lineMarkers);

      assertHasNoSeparator(findElementByName("method1", PyFunction.class), lineMarkers);
      assertHasSeparator(findElementByName("method2", PyFunction.class), lineMarkers);

      assertHasNoSeparator(findElementByName("nested_in_method1", PyFunction.class), lineMarkers);
      assertHasNoSeparator(findElementByName("nested_in_method2", PyFunction.class), lineMarkers);

      assertHasNoSeparator(findElementByName("method_of_nested_class1", PyFunction.class), lineMarkers);
      assertHasNoSeparator(findElementByName("method_of_nested_class2", PyFunction.class), lineMarkers);
    });
  }

  // PY-4311
  @Test
  public void testSeparatorsNotDisplayedForNestedClasses() {
    doSingleFileLineMarkersTest(lineMarkers -> {
      assertHasNoSeparator(findElementByName("TopLevel1", PyClass.class), lineMarkers);
      assertHasSeparator(findElementByName("TopLevel2", PyClass.class), lineMarkers);

      assertHasNoSeparator(findElementByName("NestedInMethod1", PyClass.class), lineMarkers);
      assertHasNoSeparator(findElementByName("NestedInMethod2", PyClass.class), lineMarkers);

      assertHasNoSeparator(findElementByName("NestedInFunction1", PyClass.class), lineMarkers);
      assertHasNoSeparator(findElementByName("NestedInFunction2", PyClass.class), lineMarkers);

      assertHasNoSeparator(findElementByName("NestedInClass1", PyClass.class), lineMarkers);
      assertHasNoSeparator(findElementByName("NestedInClass2", PyClass.class), lineMarkers);
    });
  }

  @Test
  public void testLineMarkersOnDecoratedDeclarations() {
    doSingleFileLineMarkersTest(lineMarkers -> {
      assertHasNoSeparator(findElementByName("decorator", PyFunction.class), lineMarkers);
      assertHasSeparator(findElementByName("MyClass", PyClass.class), lineMarkers);
      assertHasSeparator(findElementByName("func", PyFunction.class), lineMarkers);
    });
  }

  @TestFor(issues = "PY-92743", classes = PyLineMarkerProvider.class)
  @Test
  public void testOverridingMethodsSearchStopsAtFirstOverridingSubclass() {
    assertEquals(1, countSubclassesVisitedByOverridingMethodsSearch(false, 1));
  }

  @TestFor(issues = "PY-92743", classes = PyLineMarkerProvider.class)
  @Test
  public void testOverridingMethodsSearchStopsAtFirstOverridingSubclassWithAnotherClassInBatch() {
    assertEquals(1, countSubclassesVisitedByOverridingMethodsSearch(true, 1));
  }

  @TestFor(issues = "PY-92743", classes = PyLineMarkerProvider.class)
  @Test
  public void testOverridingMethodsSearchContinuesUntilEachMethodOfClassIsOverridden() {
    assertEquals(3, countSubclassesVisitedByOverridingMethodsSearch(false, 1, 3));
  }

  /**
   * Feeds the subclasses {@code A1}..{@code A20} of {@code A} to the slow line marker pass through a masked inheritors search.
   * Counts the subclasses that the provider takes before it stops the search.
   * The class {@code A} has one method {@code m<k>} for each value of {@code overridingSubclasses}.
   * The subclass {@code A<overridingSubclasses[k-1]>} overrides {@code m<k>}, and no other subclass overrides it.
   */
  private int countSubclassesVisitedByOverridingMethodsSearch(boolean withSecondClass, int... overridingSubclasses) {
    final var text = new StringBuilder("class A:\n");
    for (int k = 1; k <= overridingSubclasses.length; k++) {
      text.append("    def m").append(k).append("(self): ...\n");
    }
    if (withSecondClass) {
      text.append("""
        class B:
            def n(self): ...
        """);
    }
    for (int i = 1; i <= SUBCLASS_COUNT; i++) {
      text.append("class A").append(i).append("(A):\n");
      boolean empty = true;
      for (int k = 1; k <= overridingSubclasses.length; k++) {
        if (overridingSubclasses[k - 1] == i) {
          text.append("    def m").append(k).append("(self): ...\n");
          empty = false;
        }
      }
      if (empty) {
        text.append("    pass\n");
      }
    }
    final PyFile file = (PyFile)py.get().getFixture().configureByText("a.py", text.toString());
    final PyClass a = ReadAction.computeBlocking(() -> file.findTopLevelClass("A"));
    final List<PyClass> subclasses = new ArrayList<>();
    ReadAction.runBlocking(() -> {
      for (int i = 1; i <= SUBCLASS_COUNT; i++) {
        subclasses.add(file.findTopLevelClass("A" + i));
      }
    });
    final AtomicInteger visited = new AtomicInteger();
    final QueryExecutor<PyClass, PyClassInheritorsSearch.SearchParameters> executor = (parameters, consumer) -> {
      if (parameters.getSuperClass() != a) return true;
      for (PyClass subclass : subclasses) {
        visited.incrementAndGet();
        if (!consumer.process(subclass)) return false;
      }
      return true;
    };
    ExtensionTestUtil.maskExtensions(INHERITORS_SEARCH_EP, List.of(executor), py.get().getTestRootDisposable());

    final List<PsiElement> methods = new ArrayList<>(ReadAction.computeBlocking(() -> List.of(a.getMethods())));
    if (withSecondClass) {
      ReadAction.runBlocking(() -> methods.add(file.findTopLevelClass("B").findMethodByName("n", false, null)));
    }
    final List<LineMarkerInfo<?>> markers = new ArrayList<>();
    ReadAction.runBlocking(() -> {
      new PyLineMarkerProvider().collectSlowLineMarkers(methods, markers);
    });
    ReadAction.runBlocking(() -> {
      final List<PsiElement> markedElements = ContainerUtil.map(markers, LineMarkerInfo::getElement);
      final List<PsiElement> methodNames = ContainerUtil.map(a.getMethods(), PyFunction::getNameIdentifier);
      assertThat(markedElements).as("The overriding markers of the methods of A").containsExactlyInAnyOrderElementsOf(methodNames);
    });
    return visited.get();
  }

  private void doSingleFileLineMarkersTest(@SuppressWarnings("BoundedWildcard") Consumer<List<? extends LineMarkerInfo<?>>> consumer) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(py.get().getTestName(false) + ".py");
    final DaemonCodeAnalyzerSettings analyzer = DaemonCodeAnalyzerSettings.getInstance();
    analyzer.SHOW_METHOD_SEPARATORS = true;
    try {
      myFixture.doHighlighting();
      final Document document = myFixture.getEditor().getDocument();
      final List<LineMarkerInfo<?>> lineMarkers = LineMarkersPass.getDisplayedLineMarkers(document, myFixture.getProject());
      consumer.consume(lineMarkers);
    }
    finally {
      analyzer.SHOW_METHOD_SEPARATORS = false;
    }
  }

  @Nullable
  private <T extends PsiNamedElement> T findElementByName(@NotNull String name, @NotNull Class<? extends T> cls) {
    return ReadAction.computeBlocking(() -> SyntaxTraverser
      .psiTraverser(py.get().getFixture().getFile())
      .filter(cls)
      .filter(e -> name.equals(e.getName()))
      .first());
  }

  private static void assertHasNoSeparator(@NotNull PsiElement element, @NotNull List<? extends LineMarkerInfo<?>> lineMarkers) {
    ReadAction.runBlocking(() -> assertFalse(hasSeparator(element, lineMarkers), "Element " + element + " shouldn't have a method separator"));
  }

  private static void assertHasSeparator(@NotNull PsiElement element, @NotNull List<? extends LineMarkerInfo<?>> lineMarkers) {
    ReadAction.runBlocking(() -> assertTrue(hasSeparator(element, lineMarkers), "Element " + element + " should have a method separator"));
  }

  private static boolean hasSeparator(@NotNull PsiElement element, @NotNull List<? extends LineMarkerInfo<?>> lineMarkers) {
    final PsiElement separatorAnchor = PsiTreeUtil.getDeepestFirst(element);
    final LineMarkerInfo<?> marker = ReadAction.computeBlocking(() -> ContainerUtil.find(lineMarkers, maker -> maker.getElement() == separatorAnchor));
    return marker != null && marker.separatorPlacement != null;
  }
}