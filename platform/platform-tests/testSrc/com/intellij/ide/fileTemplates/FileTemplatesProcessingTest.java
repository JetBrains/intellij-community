// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.fileTemplates;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.platform.templates.SaveProjectAsTemplateAction;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class FileTemplatesProcessingTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  @BeforeEach
  void setUp(@TestDisposable Disposable disposable) {
    PlatformTestUtil.setLongMeaninglessFileIncludeTemplateTemporarilyFor(projectFixture.get(), disposable);
  }

  @Test
  public void testExtractTemplate() {
    doTest(true, """
             /** Special Velocity symbols # and $ should be escaped */

             /**
              * Created by Dmitry.Avdeev on 1/22/13.
              */
             public class Bar {
             }""",
           """
             /** Special Velocity symbols \\# and #[[\\$]]# should be escaped */

             /**
              * Created by ${USER} on ${DATE}.
              */

             public class Bar {
             }""");
  }

  private void doTest(boolean shouldEscape, String input, String expected) {
    FileTemplate template = FileTemplateManager.getInstance(projectFixture.get()).getDefaultTemplate(FileTemplateManager.FILE_HEADER_TEMPLATE_NAME);
    Pattern pattern = FileTemplateUtil.getTemplatePattern(template, projectFixture.get(), new Int2ObjectOpenHashMap<>());
    Matcher matcher = pattern.matcher(input);
    assertTrue(matcher.matches());
    String result = SaveProjectAsTemplateAction.convertTemplates(input, pattern, template.getText(), shouldEscape);
    assertEquals(expected, result);
  }

  @Test
  public void testExtractTemplateUnescaped() {
    doTest(false, """
             /** Special Velocity symbols # and $ should not be escaped */

             /**
              * Created by Dmitry.Avdeev on 1/22/13.
              */
             public class Bar {
             }""",
           """
             /** Special Velocity symbols # and $ should not be escaped */

             <IntelliJ_File_Header>
             public class Bar {
             }""");
  }
}
