// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.application.options.CodeStyle;
import com.intellij.idea.TestFor;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Editing
@Layers.Functional
public class PyIndentTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  private void doTest(@NotNull String before, @NotNull String after) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(py.get().getTestName(false) + ".py", before);
    EdtTestUtil.runInEdtAndWait(() -> py.get().pressButton(IdeActions.ACTION_EDITOR_ENTER));
    myFixture.checkResult(after);
  }

  @Test
  public void testSimpleIndent() {
    doTest("a=1<caret>", "a=1\n<caret>");
  }

  @Test
  public void testIndentColon() {
    doTest("if a:<caret>", "if a:\n    <caret>");
  }

  @Test
  public void testIndentStatementList() {
    doTest("if a:<caret>\n    print a", "if a:\n    <caret>\n    print a");
  }

  @Test
  public void testIndentStatementList2() {
    doTest("while a:\n    print a<caret>", "while a:\n    print a\n    <caret>");
  }

  @Test
  public void testIndentStatementList3() {
    doTest("if a:\n    print a<caret>\n\nprint b", "if a:\n    print a\n    <caret>\n\nprint b");
  }

  @Test
  public void testIndentOneLineStatementList() {
    doTest("if a:\n    if b: print c<caret>\n    print d", "if a:\n    if b: print c\n    <caret>\n    print d");
  }

  @Test
  public void testIndentOneLineStatementListBreak() {
    doTest("if a:\n    if b:<caret> print c\n    print d", "if a:\n    if b:\n        <caret>print c\n    print d");
  }

  @Test
  public void testAlignInList() {
    doTest("__all__ = [a,<caret>", "__all__ = [a,\n" + "           <caret>");
  }

  @Test
  public void testAlignInListMiddle() {
    doTest("__all__ = [a,<caret>\n" +
           "           c]",
           """
             __all__ = [a,
                        <caret>
                        c]""");
  }

  @Test
  public void testAlignInListMiddle2() {
    doTest("""
             __all__ = [a,
                        b,<caret>
                        c]""",
           """
             __all__ = [a,
                        b,
                        <caret>
                        c]""");
  }

  @Test
  public void testAlignInListComp() {
    doTest("__all__ = [a for<caret>", "__all__ = [a for\n" + "           <caret>");
  }

  @Test
  public void testAlignInListOnceMore() {  // PY-2407
    doTest("""
             for id in ["SEARCH_RESULT_ATTRIBUTES",\s
                        "WRITE_SEARCH_RESULT_ATTRIBUTES",\s
                        "IDENTIFIER_UNDER_CARET_ATTRIBUTES",<caret>]:""",
           """
             for id in ["SEARCH_RESULT_ATTRIBUTES",\s
                        "WRITE_SEARCH_RESULT_ATTRIBUTES",\s
                        "IDENTIFIER_UNDER_CARET_ATTRIBUTES",
                        <caret>]:""");
  }

  @Test
  public void testAlignInDict() {
    doTest("some_call({'aaa': 'v1',<caret>})",
           "some_call({'aaa': 'v1',\n" +
           "           <caret>})");
  }

  @Test
  public void testAlignInDictInParams() {  // PY-1947
    doTest("foobar({<caret>})",
           """
             foobar({
                 <caret>
             })""");
  }

  @Test
  public void testIndentDictMissingValue() {  // PY-1469
    doTest("""
             some_dict = {
                 'key': <caret>
             }""",
           """
             some_dict = {
                 'key':\s
                     <caret>
             }""");
  }

  @Test
  public void testIndentDictStringValue() {  // PY-1469
    doTest("""
             some_dict = {
                 'key': <caret>''
             }""",
           """
             some_dict = {
                 'key':\s
                     <caret>''
             }""");
  }

  @Test
  public void testClass() {
    doTest("class A:\n" + "    print a<caret>", """
      class A:
          print a
          <caret>""");
  }

  @Test
  public void testClass2() {
    doTest("""
             class CombatExpertiseFeat(Ability):
                 if a: print b
                 def getAvailableActions(self):<caret>""",
           """
             class CombatExpertiseFeat(Ability):
                 if a: print b
                 def getAvailableActions(self):
                     <caret>""");
  }

  @Test
  public void testClass2_1() {
    doTest(
      """
        class CombatExpertiseFeat(Ability):
            if a: print b
            def getAvailableActions(self):<caret>
        class C2: pass""",

      """
        class CombatExpertiseFeat(Ability):
            if a: print b
            def getAvailableActions(self):
                <caret>
        class C2: pass""");
  }

  @Test
  public void testMultiDedent() {
    doTest("""
             class CombatExpertiseFeat(Ability):
                 def getAvailableActions(self):
                     result = ArrayList()<caret>""",
           """
             class CombatExpertiseFeat(Ability):
                 def getAvailableActions(self):
                     result = ArrayList()
                     <caret>""");
  }

  @Test
  public void testMultiDedent1() {
    doTest("""
             class CombatExpertiseFeat(Ability):
                 def getAvailableActions(self):
                     if a:<caret>""",
           """
             class CombatExpertiseFeat(Ability):
                 def getAvailableActions(self):
                     if a:
                         <caret>""");
  }

  @Test
  public void testMultiDedent2() {
    doTest("class CombatExpertiseFeat(Ability):\n" + "    def getAvailableActions(self): result = ArrayList()<caret>",
           """
             class CombatExpertiseFeat(Ability):
                 def getAvailableActions(self): result = ArrayList()
                 <caret>""");
  }

  @Test
  public void testIfElse() {
    doTest("""
             if a:<caret>
                 b
             else:
                 c""", """
             if a:
                 <caret>
                 b
             else:
                 c""");
  }

  @Test
  public void testIfElse2() {
    doTest("""
             if a:
                 b
             else:<caret>
                 c""", """
             if a:
                 b
             else:
                 <caret>
                 c""");
  }

  @Test
  public void testEnterInEmptyParens() {      // PY-433
    doTest("foo(<caret>)", "foo(\n    <caret>\n)");
  }

  @Test
  public void testEnterInEmptyList() {
    doTest("[<caret>]", "[\n    <caret>\n]");
  }

  @Test
  public void testEnterInEmptyDict() {
    doTest("{<caret>}", "{\n    <caret>\n}");
  }

  @Test
  public void testEnterInEmptyTuple() {
    doTest("(<caret>)", "(\n    <caret>\n)");
  }

  @Test
  public void testEnterInNonEmptyTuple() {
    doTest("""
             (
                 'foo',<caret>
             )""",
           """
             (
                 'foo',
                 <caret>
             )""");
  }

  @Test
  public void testEnterInNonEmptyArgList() {  // PY-1947
    doTest("Task(<caret>params=1)",
           "Task(\n" +
           "    <caret>params=1)");
  }

  @Test
  public void testEnterInNonClosedArgList() {   // PY-4863
    doTest("""
             class C:
                 def new_method(self):
                     variable = self._stats.get('outer_key', 'inner_key',<caret>""",
           """
             class C:
                 def new_method(self):
                     variable = self._stats.get('outer_key', 'inner_key',
                                                <caret>""");
  }

  @Test
  public void testEnterInSet() {  // PY-1947
    doTest("test_set = {<caret>'some_value'}",
           "test_set = {\n" +
           "    <caret>'some_value'}");

  }

  @Test
  public void testEnterInList() {  // PY-1947
    doTest("test_list = [<caret>'some_value']",
           "test_list = [\n" +
           "    <caret>'some_value']");
  }

  @Test
  public void testEnterInDictInTuple() {  // PY-1947
    doTest("td = ({<caret>})",
           """
             td = ({
                 <caret>
             })""");
  }

  @Test
  public void testEnterInTuple() {  // PY-1947
    doTest("test_tuple = (<caret>'some_value')",
           "test_tuple = (\n" +
           "    <caret>'some_value')");
  }

  @Test
  public void testIndentAfterComment() {   // PY-641
    doTest("def foo():\n    #some_call()<caret>\n    another_call()", "def foo():\n    #some_call()\n    <caret>\n    another_call()");
  }

  @Test
  public void testUnindentAfterReturn() {  // PY-289
    doTest("""
             def foo():
                 if True:
                     return<caret>""",
           """
             def foo():
                 if True:
                     return
                 <caret>""");
  }

  @Test
  public void testUnindentAfterReturnNotLast() {  // PY-289
    doTest("""
             def foo():
                 if True:
                     return<caret>
             def bar(): pass""",
           """
             def foo():
                 if True:
                     return
                 <caret>
             def bar(): pass"""
    );
  }

  @Test
  public void testIndentAfterTrailingComment() {  // PY-2137
    doTest("""
             def foo()
                 a = 1
                 #comment<caret>
             """,
           """
             def foo()
                 a = 1
                 #comment
                 <caret>
             """);
  }

  @Test
  public void testIndentAfterModuleLevelStatement() {  // PY-3572
    doTest("""
             def a(var):
                 if var == 'default':
                     pass

             b = 1<caret>
             """,
           """
             def a(var):
                 if var == 'default':
                     pass

             b = 1
             <caret>
             """);
  }

  @Test
  public void testNestedLists() {  // PY-4034
    doTest("""
             mat = [
                 [1, 2, 3, 4, 4.5],
                 [5, 6, 7, 8],
                 [9, 10, 11, 12],<caret>
             ]""",
           """
             mat = [
                 [1, 2, 3, 4, 4.5],
                 [5, 6, 7, 8],
                 [9, 10, 11, 12],
                 <caret>
             ]""");
  }

  @Test
  public void testAlignInCall() {  // PY-6360
    CodeStyle.getSettings(py.get().getFixture().getProject())
             .getCommonSettings(PythonLanguage.getInstance()).ALIGN_MULTILINE_PARAMETERS_IN_CALLS = true;
    doTest("list(a,<caret>)",
           "list(a,\n" +
           "     <caret>)");
  }

  @Test
  public void testRespectDedent() {  // PY-3009
    doTest("""
             if True:
                 bar
             <caret>""",
           """
             if True:
                 bar

             <caret>""");
  }

  @Test
  public void testIndentOnBackslash() {  // PY-7360
    doTest("def index():\n" +
           "    return 'some string' + \\<caret>",
           """
             def index():
                 return 'some string' + \\
                     <caret>""");
  }

  @Test
  public void testIndentOnBackslash2() {  // PY-6359
    doTest("a = b\\<caret>",
           "a = b\\\n    <caret>");
  }

  @Test
  public void testAlignListBeforeEquals() {
      doTest("__all__ <caret>= [a,\n" +
             "           b]",
             """
               __all__ \\
                   <caret>= [a,
                          b]""");
  }

  @Test
  public void testAlignInIncompleteCall() {  // PY-6360
    doTest("""
             q = query.Nested(query.Term("type", "class"),<caret>

             def bar():
                 print('hello')""",
           """
             q = query.Nested(query.Term("type", "class"),
                              <caret>

             def bar():
                 print('hello')""");
  }

  // PY-24432
  @Test
  public void testUnindentAfterEllipsis() {
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON34,
      () ->
        doTest("""
                 def foo():
                     if True:
                         ...<caret>""",
               """
                 def foo():
                     if True:
                         ...
                     <caret>""")
    );
  }

  @TestFor(issues = "PY-78251")
  @Test
  public void testIndentAfterOnlyCommentInBlock() {
    doTest(
      """
        if True:
            if False:
                # Comment<caret>""",
      """
        if True:
            if False:
                # Comment
                <caret>""");
  }

  @TestFor(issues = "PY-78251")
  @Test
  public void testIndentAfterOnlyCommentInFunctionFollowedByFunction() {
    doTest(
      """
        def f():
            # TODO<caret>


        def g():
            pass
        """,
      """
        def f():
            # TODO
            <caret>


        def g():
            pass
        """);
  }

  @TestFor(issues = "PY-78251")
  @Test
  public void testIndentAfterOnlyCommentInBlockFollowedByDedentedStatement() {
    doTest(
      """
        if True:
            if False:
                # Comment<caret>
        print(1)
        """,
      """
        if True:
            if False:
                # Comment
                <caret>
        print(1)
        """);
  }

  @TestFor(issues = "PY-78251")
  @Test
  public void testIndentAfterOnlyCommentInBlockAfterTrailingSpace() {
    doTest(
      "if True: \n    # Comment<caret>\nprint(1)\n",
      "if True: \n    # Comment\n    <caret>\nprint(1)\n");
  }

  @TestFor(issues = "PY-78251")
  @Test
  public void testIndentAfterSecondCommentInBlock() {
    doTest(
      """
        if True:
            # First
            # Second<caret>
        print(1)
        """,
      """
        if True:
            # First
            # Second
            <caret>
        print(1)
        """);
  }

  @TestFor(issues = "PY-78251")
  @Test
  public void testIndentBeforeCommentInBlockOnSameLine() {
    doTest(
      """
        if True:
            if False:<caret> # Space before
        """,
      """
        if True:
            if False:
                <caret># Space before
        """);
  }

  @TestFor(issues = "PY-78251")
  @Test
  public void testIndentAfterCommentInBlockOnSameLine() {
    doTest(
      """
        if True:
            if False: # Comment<caret>
        """,
      """
        if True:
            if False: # Comment
                <caret>
        """);
  }
}
