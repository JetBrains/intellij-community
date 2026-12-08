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
package com.intellij.lang.properties;

import com.intellij.application.options.CodeStyle;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.lang.properties.psi.codeStyle.PropertiesCodeStyleSettings;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.psi.codeStyle.CommonCodeStyleSettings;
import com.intellij.psi.formatter.FormatterTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author Dmitry Batkovich
 */
@TestApplication
public class PropertiesFormatterTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightModuleFixture(projectFixture);

  private Project project;
  private CommonCodeStyleSettings mySettings;
  private PropertiesCodeStyleSettings myCustomSettings;
  private CommonCodeStyleSettings.IndentOptions myIndentOptions;
  private CommonCodeStyleSettings.IndentOptions mySavedIndentOptions;

  @BeforeEach
  void setUp() {
    project = codeInsightFixture.get().getProject();
    FormatterTestUtil.assertNoProjectCodeStyle(project);
    final CodeStyleSettings settings = CodeStyle.getSettings(project);
    mySettings = settings.getCommonSettings(PropertiesLanguage.INSTANCE);
    myCustomSettings = settings.getCustomSettings(PropertiesCodeStyleSettings.class);
    mySettings.ALIGN_GROUP_FIELD_DECLARATIONS = false;
    myCustomSettings.SPACES_AROUND_KEY_VALUE_DELIMITER = false;
    myCustomSettings.KEEP_BLANK_LINES = false;
    myIndentOptions = settings.getIndentOptions(PropertiesFileType.INSTANCE);
    mySavedIndentOptions = (CommonCodeStyleSettings.IndentOptions)myIndentOptions.clone();
  }

  @AfterEach
  void tearDown() {
    myIndentOptions.copyFrom(mySavedIndentOptions);
  }

  @Test
  public void testSimple1() {
    doTextTest("""


                 qwe=asd
                 #comment
                   key1  =   value1""",

               """
                 qwe=asd
                 #comment
                 key1=value1""");
  }

  @Test
  public void testSimple2() {
    mySettings.ALIGN_GROUP_FIELD_DECLARATIONS = true;
    doTextTest("""
                     qwe_very_big_property   =  asd
                 #comment
                   key1  =   value1""",

               """
                 qwe_very_big_property=asd
                 #comment
                 key1                 =value1""");
  }

  @Test
  public void testSimple3() {
    mySettings.ALIGN_GROUP_FIELD_DECLARATIONS = true;
    myCustomSettings.SPACES_AROUND_KEY_VALUE_DELIMITER = true;
    doTextTest("""
                     qwe_very_big_property   =  asd
                 #comment
                   key1  =   value1""",

               """
                 qwe_very_big_property = asd
                 #comment
                 key1                  = value1""");
  }

  @Test
  public void testWhitespaceDelimiter() {
    doTextTest("k    v", "k v");
  }

  @Test
  public void testKeepBlankLines() {
    myCustomSettings.KEEP_BLANK_LINES = true;
    String propertiesWithBlankLines =
      """
        #comment

        key1=value1


        key2=value2
        """;

    doTextTest(propertiesWithBlankLines, propertiesWithBlankLines);
  }

  @Test
  public void testDoNotKeepBlankLines() {
    myCustomSettings.KEEP_BLANK_LINES = false;
    doTextTest("""
                 #comment

                 key1=value1


                 key2=value2
                 """,

               """
                 #comment
                 key1=value1
                 key2=value2
                 """);
  }

  @Test
  public void testTabIndentOfContinuationLines() {
    myIndentOptions.USE_TAB_CHARACTER = false;
    myIndentOptions.TAB_SIZE = 4;
    doTextTest("key=first\\\n\tsecond\\\n  \tthird\\\n\t  fourth",
               "key=first\\\n    second\\\n    third\\\n      fourth");
  }

  @Test
  public void testSpaceIndentOfContinuationLinesWithTabs() {
    myIndentOptions.USE_TAB_CHARACTER = true;
    myIndentOptions.TAB_SIZE = 4;
    doTextTest("key=first\\\n    second\\\n      third",
               "key=first\\\n\tsecond\\\n\t  third");
  }

  @Test
  public void testWhitespaceInValueIsKept() {
    myIndentOptions.USE_TAB_CHARACTER = false;
    doTextTest("key=a\tb\\\n    c\td\nkey2=x\\\\\n\ty=z",
               "key=a\tb\\\n    c\td\nkey2=x\\\\\ny=z");
  }

  @Test
  public void testIndentOfContinuationLinesOnReformatOfProperty() {
    myIndentOptions.USE_TAB_CHARACTER = false;
    myIndentOptions.TAB_SIZE = 4;
    PropertiesFile file = (PropertiesFile)FormatterTestUtil.createFile(project, "before.properties", "key=a\\\n\tb\nkey2=c\\\n\td");
    WriteCommandAction.runWriteCommandAction(project, () -> {
      CodeStyleManager.getInstance(project).reformat(file.getProperties().get(0).getPsiElement());
    });
    assertEquals("key=a\\\n    b\nkey2=c\\\n\td", ReadAction.computeBlocking(() -> file.getContainingFile().getText()));
  }

  private void doTextTest(String text) {
    doTextTest(text, text);
  }

  private void doTextTest(String text, String textAfter) {
    FormatterTestUtil.doTextTest(project, PropertiesFileType.DEFAULT_EXTENSION, text, textAfter);
  }
}
