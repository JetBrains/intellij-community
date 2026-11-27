package com.jetbrains.python.psi.impl;

import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.impl.source.PostprocessReformattingAspect;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyClassRefactoringTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyArgumentList;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyKeywordArgument;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyClassRefactoringTestFixtures.pyClassRefactoringFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

/**
 * Tests {@link com.jetbrains.python.psi.impl.PyArgumentListImpl#addArgument(com.jetbrains.python.psi.PyExpression)}
 *
 * @author Ilya.Kazakevich
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class PyArgumentListImplTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyClassRefactoringTestFixture> refactoring = pyClassRefactoringFixture(moduleFixture, "argumentList");

  private PyElementGeneratorImpl myGenerator;

  @BeforeEach
  void setUp() {
    myGenerator = new PyElementGeneratorImpl(refactoring.get().getFixture().getProject());
  }

  /**
   * Ensures new keyword argument is set into appropriate place
   */
  @Test
  public void testAddKeyArgument() {
    EdtTestUtil.runInEdtAndWait(() -> {
      final PyKeywordArgument classKeyword = myGenerator.createKeywordArgument(LanguageLevel.getLatest(), "metaclass", "ABCMeta");
      final PyKeywordArgument functionKeyword = myGenerator.createKeywordArgument(LanguageLevel.getLatest(), "new_param", "spam");

      doTest(classKeyword, functionKeyword);
    });
  }

  /**
   * Ensures new param (NOT keyword argument) is set into appropriate place
   */
  @Test
  public void testAddParam() {
    EdtTestUtil.runInEdtAndWait(() -> {
      final PyExpression classParameter = myGenerator.createParameter("SuperClass");
      final PyExpression functionParameter = myGenerator.createParameter("new_param");

      doTest(classParameter, functionParameter);
    });
  }

  /**
   * Adds expressions to the superclass list and to the function calls in file
   *
   * @param superClassExpression expressions to add to the list of superclasses to any class found on file
   * @param functionExpression   expressions to add to any function call found in file
   */
  private void doTest(@NotNull final PyExpression superClassExpression, @NotNull final PyExpression functionExpression) {
    CodeInsightTestFixture myFixture = refactoring.get().getFixture();
    refactoring.get().configureMultiFile("addArgumentFile", "stub");
    myFixture.configureByFile(refactoring.get().getMultiFileBaseName() + "/addArgumentFile.py");

    //TODO: newly created expressions has no indent info, it leads to errors in postprocessing formatting. Need to investigate.
    PostprocessReformattingAspect.getInstance(myFixture.getProject()).disablePostprocessFormattingInside(
      () -> WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {

        for (final PyClass aClass : PsiTreeUtil.findChildrenOfType(myFixture.getFile(), PyClass.class)) {
          final PyArgumentList superClassExpressionList = aClass.getSuperClassExpressionList();
          assert superClassExpressionList != null : "Class has no expression list!";
          superClassExpressionList.addArgument(superClassExpression);
        }

        for (final PyCallExpression expression : PsiTreeUtil.findChildrenOfType(myFixture.getFile(), PyCallExpression.class)) {
          final PyArgumentList list = expression.getArgumentList();
          assert list != null : "Callable statement has no argument list?";
          list.addArgument(functionExpression);
        }
      }));
    myFixture.checkResultByFile(refactoring.get().getMultiFileBaseName() + "/addArgumentFile.after.py");
  }
}
