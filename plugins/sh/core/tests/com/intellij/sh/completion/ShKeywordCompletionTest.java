// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.sh.completion;

import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.SmartList;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ShKeywordCompletionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  @Test
  public void testIfCompletion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "if<caret>");
    myFixture.completeBasic();
    myFixture.type(Lookup.NORMAL_SELECT_CHAR);
    myFixture.checkResult("if [  ]; then\n    <caret>\nfi");
  }

  @Test
  public void testCompletionInsideIf() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "if [ condition ]; then\n    <caret>\nfi");
    assertTrue(myFixture.completeBasic().length > 0);
  }

  @Test
  public void testNoCompletionInIfCondition() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "if [ if<caret> ]; then\n    \nfi");
    assertThat(myFixture.completeBasic()).isEmpty();
    myFixture.configureByText("a.sh", "if [  ]; <caret>then\n    \nfi");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  @Test
  public void testElifCompletion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "if [  ]; then\n    \nelif<caret>\nfi");
    myFixture.completeBasic();
    myFixture.checkResult("if [  ]; then\n    \nelif [  ]; then\n    <caret>\nfi");
  }

  @Test
  public void testCompletionInsideElif() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "if [ condition ]; then\n    \nelif [ condition ]; then\n    <caret>\nfi");
    assertTrue(myFixture.completeBasic().length > 0);
  }

  @Test
  public void testNoCompletionInElifCondition() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "if [ condition ]; then\n    \nelif [ if<caret> ]; then\n    \nfi");
    assertThat(myFixture.completeBasic()).isEmpty();
    myFixture.configureByText("a.sh", "if [ condition ]; then\n    \nelif [  ]; <caret>then\n    \nfi");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  @Test
  public void testNoEilfCompletion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "for (( i = 0; i < ; i++ )); do\n    elif<caret>\ndone");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  @Test
  public void testForCompletion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "for<caret>");
    myFixture.completeBasic();
    myFixture.checkResult("for (( i = 0; i < n; i++ )); do\n    <caret>\ndone");
  }

  @Test
  public void testCompletionInsideFor() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "for (( i = 0; i < 5; i++ )); do\n    <caret>\ndone");
    assertTrue(myFixture.completeBasic().length > 0);
  }

  @Test
  public void testNoCompletionInForCondition() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "for (( i = 0; i < <caret>; i++ )); do\n    \ndone");
    assertThat(myFixture.completeBasic()).isEmpty();
    myFixture.configureByText("a.sh", "for (( i = 0; i < 5; i++ fo<caret> )); do\n    \ndone");
    assertThat(myFixture.completeBasic()).isEmpty();
    myFixture.configureByText("a.sh", "for (( i = 0; i < 5; i++ )) fo<caret> ; do\n    \ndone");
    assertThat(myFixture.completeBasic()).isEmpty();
    myFixture.configureByText("a.sh", "for (( i = 0; i < 5; i++ )); fo<caret> do\n    \ndone");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  @Test
  public void testWhileCompletion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "while<caret>");
    myFixture.completeBasic();
    myFixture.checkResult("while [  ]; do\n    <caret>\ndone");
  }

  @Test
  public void testCompletionInsideWhile() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "while [ condition ]; do\n    <caret>\ndone");
    assertTrue(myFixture.completeBasic().length > 0);
  }

  @Test
  public void testNoCompletionInWhileCondition() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "while [ <caret> ]; do\n    \ndone");
    assertTrue(myFixture.completeBasic().length > 0);
    myFixture.configureByText("a.sh", "while [  ]whi<caret>; do\n    \ndone");
    assertThat(myFixture.completeBasic()).isEmpty();
    myFixture.configureByText("a.sh", "while [  ]; wh<caret> do\n    \ndone");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  @Test
  public void testUntilCompletion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "until<caret>");
    myFixture.completeBasic();
    myFixture.checkResult("until [  ]; do\n    <caret>\ndone");
  }

  @Test
  public void testCompletionInsideUntil() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "until [ condition ]; do\n    <caret>\ndone");
    assertTrue(myFixture.completeBasic().length > 0);
  }

  @Test
  public void testNoCompletionInUntilCondition() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "until [ <caret> ]; do\n    \ndone");
    assertTrue(myFixture.completeBasic().length > 0);
    myFixture.configureByText("a.sh", "until [  ]un<caret>; do\n    \ndone");
    assertThat(myFixture.completeBasic()).isEmpty();
    myFixture.configureByText("a.sh", "until [  ]; un<caret> do\n    \ndone");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  @Test
  public void testSelectCompletion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "select<caret>");
    myFixture.completeBasic();
    myFixture.checkResult("select item in *; do\n    <caret>\ndone");
  }

  @Test
  public void testCompletionInsideSelect() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "select  in ; do\n    <caret>\ndone");
    assertTrue(myFixture.completeBasic().length > 0);
  }

  @Test
  public void testNoCompletionInSelectDeclaration() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "select <caret> in ; do\n    \ndone");
    assertThat(myFixture.completeBasic()).isEmpty();
    myFixture.configureByText("a.sh", "select 3 4 in se<caret> ; do\n    \ndone");
    assertThat(myFixture.completeBasic()).isEmpty();
    myFixture.configureByText("a.sh", "select 3 sel<caret> ; do\n    \ndone");
    assertThat(myFixture.completeBasic()).isEmpty();
    myFixture.configureByText("a.sh", "select 3  ; sel<caret>do\n    \ndone");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  @Test
  public void testCaseCompletion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "case<caret>");
    myFixture.completeBasic();
    myFixture.checkResult("case $x in\npattern)\n  <caret>\n  ;;\nesac");
  }

  @Test
  public void testCompletionInsideCase() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "case $x in\npattern)\n  <caret>\n  ;;\nesac");
    assertTrue(myFixture.completeBasic().length > 0);
  }

  @Test
  public void testNoCompletionInCaseDeclaration() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "case <caret> in\npattern)\n  \n  ;;\nesac");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  @Test
  public void testFunctionCompletion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "function<caret>");
    myFixture.completeBasic();
    myFixture.checkResult("function foo() {\n    <caret>\n}");
  }

  @Test
  public void testCompletionInsideFunction() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "function foo() {\n    <caret>\n}");
    assertTrue(myFixture.completeBasic().length > 0);
  }

  @Test
  public void testNoCompletionInFunctionDefinition() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "function <caret>() {\n    \n}");
    assertThat(myFixture.completeBasic()).isEmpty();
    myFixture.configureByText("a.sh", "function foo( f<caret> ) {\n    \n}");
    assertThat(myFixture.completeBasic()).isEmpty();
    myFixture.configureByText("a.sh", "function foo() f<caret>{\n    \n}");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  @Test
  public void testStringEqual() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "string equal";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ $string1 == $string2 ]");
  }

  @Test
  public void testStringNotEqual() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "string not equal";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ $string1 != $string2 ]");
  }

  @Test
  public void testStringIsEmpty() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "string is empty";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ -z $string1 ]");
  }

  @Test
  public void testStringNotEmpty() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "string not empty";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ -n $string1 ]");
  }

  @Test
  public void testNumberEqual() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "number equal";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ $a -eq $b ]");
  }

  @Test
  public void testNumberNotEqual() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "number not equal";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ $a -ne $b ]");
  }

  @Test
  public void testNumberLess() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "number less";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ $a -lt $b ]");
  }

  @Test
  public void testNumberLessOrEqual() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "number less or equal";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ $a -le $b ]");
  }

  @Test
  public void testNumberGreater() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "number greater";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ $a -gt $b ]");
  }

  @Test
  public void testNumberGreaterOrEqual() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "number greater or equal";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ $a -ge $b ]");
  }

  @Test
  public void testFileExists() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "file exists";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ -f $file ]");
  }

  @Test
  public void testFileNotEmpty() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "file not empty";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ -s $file ]");
  }

  @Test
  public void testCommandExists() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "command exists";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ `command -v command` ]");
  }

  @Test
  public void testPathExists() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "path exists";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ -e $path ]");
  }

  @Test
  public void testDirectoryExists() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "directory exists";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ -d $directory ]");
  }

  @Test
  public void testFileReadable() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "file readable";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ -r $file ]");
  }

  @Test
  public void testFileWritable() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "file writable";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ -w $file ]");
  }

  @Test
  public void testFileExecutable() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "file executable";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ -x $file ]");
  }

  @Test
  public void testFileEquals() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "file equals";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ $file1 -ef $file2 ]");
  }

  @Test
  public void testFileNewer() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "file newer";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ $file1 -nt $file2 ]");
  }

  @Test
  public void testFileOlder() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "file older";
    myFixture.configureByText("a.sh", "[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("[ $file1 -ot $file2 ]");
  }

  @Test
  public void testCommandCompletionInArithmeticExpansions() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "caller";
    myFixture.configureByText("a.sh", "(( <caret> ))");
    completeByRule(completionRule);
    myFixture.checkResult("(( caller ))");
  }

  @Test
  public void testNoKeywordCompletionInArithmeticExpansions() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "(( cas<caret> ))");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  @Test
  public void testCommandCompletionInOldArithmeticExpansions() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "caller";
    myFixture.configureByText("a.sh", "$[ <caret> ]");
    completeByRule(completionRule);
    myFixture.checkResult("$[ caller ]");
  }

  @Test
  public void testNoKeywordCompletionInOldArithmeticExpansions() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "$[ cas<caret> ]");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  @Test
  public void testCommandCompletionInParameterExpansion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "caller";
    myFixture.configureByText("a.sh", "${ <caret> }");
    completeByRule(completionRule);
    myFixture.checkResult("${ caller }");
  }

  @Test
  public void testNoKeywordCompletionInParameterExpansion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "${ cas<caret> }");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  @Test
  public void testNoKeywordCompletionInCommandSubstitution() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "` cas<caret> `");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  @Test
  public void testNoKeywordCompletionInSubshellCommand() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "$( cas<caret> )");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  @Test
  public void testNoKeywordCompletionInString() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "\"<caret> \"");
    myFixture.completeBasic();
    assertNull(EdtTestUtil.runInEdtAndGet(() -> myFixture.getLookup()));
  }

  @Test
  public void testNoKeywordCompletionInRawString() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "'<caret> '");
    myFixture.completeBasic();
    assertNull(EdtTestUtil.runInEdtAndGet(() -> myFixture.getLookup()));
  }

  @Test
  public void testNoCompletionInComment() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "#<caret>");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  @Test
  public void testNoCompletionAfterDot() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", ".<caret>");
    assertThat(myFixture.completeBasic()).isEmpty();
    myFixture.configureByText("a.sh", "#.<caret>");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  @Test
  public void testBashShebang() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "#!/usr/bin/env bash";
    myFixture.configureByText("a.sh", "#!/usr<caret>");
    completeByRule(completionRule);
    myFixture.checkResult("#!/usr/bin/env bash");
  }

  @Test
  public void testShShebang() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "#!/usr/bin/env sh";
    myFixture.configureByText("a.sh", "#!/usr<caret>");
    completeByRule(completionRule);
    myFixture.checkResult("#!/usr/bin/env sh");
  }

  @Test
  public void testZshShebang() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String completionRule = "#!/usr/bin/env zsh";
    myFixture.configureByText("a.sh", "#!/usr<caret>");
    completeByRule(completionRule);
    myFixture.checkResult("#!/usr/bin/env zsh");
  }

  @Test
  public void testNoShebang() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.sh", "\n #!<caret>");
    assertThat(myFixture.completeBasic()).isEmpty();
  }

  private void assertLookupNotContainsTemplateKeywords() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    List<String> templateKeywords = new SmartList<>("if", "select", "case", "for", "while", "until", "function", "elif");
    EdtTestUtil.runInEdtAndWait(() -> {
      LookupImpl lookup = (LookupImpl) myFixture.getLookup();
      assertNotNull(lookup);
      assertTrue(lookup.getItems().stream().noneMatch(item -> templateKeywords.contains(item.getLookupString())));
    });
  }

  private void completeByRule(@NotNull String rule) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.completeBasic();
    EdtTestUtil.runInEdtAndWait(() -> {
      LookupImpl lookup = (LookupImpl) myFixture.getLookup();
      assertNotNull(lookup);
      lookup.getItems().stream()
          .filter(item -> item.getLookupString().equals(rule))
          .findFirst().ifPresent(lookupElement -> {
        lookup.setCurrentItem(lookupElement);
        lookup.finishLookup(Lookup.NORMAL_SELECT_CHAR);
      });
    });
  }
}