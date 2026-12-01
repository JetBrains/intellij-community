// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler.backwardRefs;

import com.intellij.JavaTestUtil;
import com.intellij.compiler.CompilerDirectHierarchyInfo;
import com.intellij.compiler.CompilerReferenceService;
import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.CommonClassNames;
import com.intellij.psi.PsiAnonymousClass;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFunctionalExpression;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiVariable;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.SkipSlowTestLocally;
import com.intellij.testFramework.fixtures.CompilerAwareCodeInsightFixture;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.intellij.testFramework.fixtures.CompilerAwareCodeInsightFixtureKt.compilerAwareCodeInsightFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@SkipSlowTestLocally
@TestApplication
public class CompilerReferencesTest {
  private static final String TEST_DATA_PATH = JavaTestUtil.getJavaTestDataPath() + "/compiler/bytecodeReferences/";
  private final TestFixture<CompilerAwareCodeInsightFixture> compiler = compilerAwareCodeInsightFixture(TEST_DATA_PATH, LanguageLevel.JDK_1_8);

  @BeforeEach
  void setUp(TestInfo testInfo) {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    CompilerReferenceService.getInstance(myFixture.getProject());
    compiler.get().installCompiler();
    myFixture.setTestDataPath(TEST_DATA_PATH + testInfo.getTestMethod().orElseThrow().getName() + "/");
  }

  @Test
  public void testIsNotReady() {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    myFixture.configureByFile("Foo.java");
    assertNull(getReferentFilesForElementUnderCaret());
  }

  @Test
  public void testSimpleUsagesInFullyCompiledProject() {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    myFixture.configureByFiles("Foo.java", "Bar.java", "Baz.java", "FooImpl.java");
    compiler.get().rebuildProject();

    final Set<VirtualFile> referents = getReferentFilesForElementUnderCaret();
    assertNotNull(referents);
    final Set<String> filesWithReferences = referents.stream().map(VirtualFile::getName).collect(Collectors.toSet());

    assertEquals(filesWithReferences, Set.of("Baz.java", "Foo.java", "FooImpl.java"));
    myFixture.addFileToProject("SomeModification.java", "");
    assertNull(getReferentFilesForElementUnderCaret());
  }

  @Test
  public void testLambda() {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    myFixture.configureByFiles("Foo.java", "FooImpl.java", "Bar.java", "BarRef.java");
    compiler.get().rebuildProject();
    final CompilerDirectHierarchyInfo funExpressions = getFunctionalExpressionsForElementUnderCaret();
    List<PsiFunctionalExpression> funExprs = funExpressions.getHierarchyChildren().map(PsiFunctionalExpression.class::cast).collect(Collectors.toList());
    assertThat(funExprs).hasSize(2);
  }

  @Test
  public void testInnerFunExpressions() {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    myFixture.configureByFiles("Foo.java");
    compiler.get().rebuildProject();
    List<PsiFunctionalExpression> funExpressions =
      getFunExpressionsFor(ReadAction.computeBlocking(() -> myFixture.getJavaFacade().findClass(CommonClassNames.JAVA_LANG_RUNNABLE)))
        .getHierarchyChildren()
        .map(PsiFunctionalExpression.class::cast)
        .collect(Collectors.toList());
    assertThat(funExpressions).hasSize(6);

    Set<String> funTypeNames = ReadAction.computeBlocking(() -> funExpressions
      .stream()
      .map(PsiElement::getParent)
      .map(PsiVariable.class::cast)
      .map(PsiVariable::getType)
      .map(PsiUtil::resolveClassInType)
      .filter(Objects::nonNull)
      .map(PsiClass::getQualifiedName)
      .collect(Collectors.toSet()));
    String funTypeName = assertThat(funTypeNames).singleElement().actual();
    assertEquals(CommonClassNames.JAVA_LANG_RUNNABLE, funTypeName);
  }

  @Test
  public void testHierarchy() {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    myFixture.configureByFiles("Foo.java", "FooImpl.java", "Bar.java", "Baz.java", "Test.java");
    compiler.get().rebuildProject();
    CompilerDirectHierarchyInfo directInheritorInfo = getHierarchyForElementUnderCaret();

    Collection<PsiClass> inheritors = directInheritorInfo.getHierarchyChildren().map(PsiClass.class::cast).collect(Collectors.toList());
    assertThat(inheritors).hasSize(6);
    ReadAction.runBlocking(() -> {
      for (PsiClass inheritor : inheritors) {
        if (inheritor instanceof PsiAnonymousClass) {
          assertThat(inheritor.getTextOffset()).isIn(58, 42, 94);
        } else {
          assertThat(inheritor.getName()).isIn("FooImpl", "FooImpl2", "FooInsideMethodImpl");
        }
      }
    });
  }

  @Test
  public void testHierarchyOfLibClass() {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    myFixture.configureByFiles("Foo.java");
    compiler.get().rebuildProject();
    CompilerDirectHierarchyInfo directInheritorInfo = getDirectInheritorsFor(ReadAction.computeBlocking(() -> myFixture.getJavaFacade().findClass(CommonClassNames.JAVA_UTIL_LIST)));
    PsiClass inheritor = assertThat(directInheritorInfo.getHierarchyChildren().map(PsiClass.class::cast).collect(Collectors.toList())).singleElement().actual();
    assertEquals("Foo.ListImpl", ReadAction.computeBlocking(() -> inheritor.getQualifiedName()));
  }


  @Test
  public void testNestedAnonymousInheritors() {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    myFixture.configureByFiles("Anonymouses.java",
                               "Foo1.java",
                               "Foo2.java",
                               "Foo3.java",
                               "Foo4.java",
                               "Foo5.java",
                               "Foo6.java");
    compiler.get().rebuildProject();

    PsiClass[] classes = IntStream
      .range(1, 7)
      .mapToObj(idx -> "Foo" + idx)
      .map(className -> ReadAction.computeBlocking(() -> myFixture.findClass(className)))
      .toArray(PsiClass[]::new);

    assertThat(classes).hasSize(6);
    for (PsiClass aClass : classes) {
      List<PsiClass> inheritors = getDirectInheritorsFor(aClass)
        .getHierarchyChildren()
        .map(PsiClass.class::cast)
        .collect(Collectors.toList());
      PsiClass inheritor = assertThat(inheritors).singleElement().actual();
      PsiAnonymousClass anonymousInheritor = assertInstanceOf(PsiAnonymousClass.class, inheritor);
      PsiClass superFromReference = ReadAction.computeBlocking(() -> PsiUtil.resolveClassInType(anonymousInheritor.getBaseClassType()));
      assertEquals(superFromReference, aClass);
    }
  }

  @Test
  public void testExtensionRename() {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    VirtualFile file = myFixture.configureByFiles("Bar.java", "Foo.txt")[1].getVirtualFile();
    compiler.get().rebuildProject();
    assertThat(getReferentFilesForElementUnderCaret()).hasSize(1);
    EdtTestUtil.runInEdtAndWait(() -> myFixture.renameElement(PsiManager.getInstance(myFixture.getProject()).findFile(file), "Foo.java"));
    final PsiClass foo = ReadAction.computeBlocking(() -> myFixture.findClass("Foo"));
    assertNotNull(foo);
    final CompilerReferenceServiceImpl compilerReferenceService = (CompilerReferenceServiceImpl) CompilerReferenceService
      .getInstance(myFixture.getProject());
    ReadAction.runBlocking(() -> compilerReferenceService.getScopeWithCodeReferences(foo));
    assertThat(ReadAction.computeBlocking(() -> compilerReferenceService.getDirtyScopeHolder().getAllDirtyModules())).hasSize(1);
  }

  @Test
  public void testReverseExtensionRename() {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    VirtualFile file = myFixture.configureByFiles("Bar.java", "Foo.java")[1].getVirtualFile();
    compiler.get().rebuildProject();
    assertThat(getReferentFilesForElementUnderCaret()).hasSize(2);
    EdtTestUtil.runInEdtAndWait(() -> myFixture.renameElement(PsiManager.getInstance(myFixture.getProject()).findFile(file), "Foo.txt"));
    assertEquals("Bar.java", assertThat(getReferentFilesForElementUnderCaret()).singleElement().actual().getName());
  }

  private CompilerDirectHierarchyInfo getHierarchyForElementUnderCaret() {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    return ReadAction.computeBlocking(() -> {
      final PsiElement atCaret = myFixture.getElementAtCaret();
      assertNotNull(atCaret);
      final PsiClass classAtCaret = PsiTreeUtil.getParentOfType(atCaret, PsiClass.class, false);
      assertNotNull(classAtCaret);
      return getDirectInheritorsFor(classAtCaret);
    });
  }

  private CompilerDirectHierarchyInfo getFunctionalExpressionsForElementUnderCaret() {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    return ReadAction.computeBlocking(() -> {
      final PsiElement atCaret = myFixture.getElementAtCaret();
      assertNotNull(atCaret);
      final PsiClass classAtCaret = PsiTreeUtil.getParentOfType(atCaret, PsiClass.class, false);
      assertNotNull(classAtCaret);
      return getFunExpressionsFor(classAtCaret);
    });
  }

  private CompilerDirectHierarchyInfo getDirectInheritorsFor(PsiClass classAtCaret) {
    Project project = compiler.get().getFixture().getProject();
    return ReadAction.computeBlocking(() -> CompilerReferenceService.getInstance(project).getDirectInheritors(
      classAtCaret, assertInstanceOf(GlobalSearchScope.class, classAtCaret.getUseScope()), JavaFileType.INSTANCE));
  }

  private CompilerDirectHierarchyInfo getFunExpressionsFor(PsiClass classAtCaret) {
    Project project = compiler.get().getFixture().getProject();
    return ReadAction.computeBlocking(() -> CompilerReferenceService.getInstance(project).getFunExpressions(
      classAtCaret, assertInstanceOf(GlobalSearchScope.class, classAtCaret.getUseScope()), JavaFileType.INSTANCE));
  }

  private Set<VirtualFile> getReferentFilesForElementUnderCaret() {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    return ReadAction.computeBlocking(() -> {
      final PsiElement atCaret = myFixture.getElementAtCaret();
      assertNotNull(atCaret);
      final PsiMember memberAtCaret = PsiTreeUtil.getParentOfType(atCaret, PsiMember.class, false);
      assertNotNull(memberAtCaret);
      return ((CompilerReferenceServiceImpl)CompilerReferenceService.getInstance(myFixture.getProject())).getReferentFilesForTests(memberAtCaret);
    });
  }
}
