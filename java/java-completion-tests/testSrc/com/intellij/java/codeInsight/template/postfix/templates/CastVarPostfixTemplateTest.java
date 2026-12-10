// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInsight.template.postfix.templates;

import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.completion.LightModCompletionServiceImpl;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModStartTemplate;
import com.intellij.modcommand.ModUpdateFileText;
import com.intellij.modcompletion.ModCompletionItem;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.platform.testFramework.junit5.codeInsight.indexing.IndexingModeTemplate;
import com.intellij.psi.codeStyle.JavaCodeStyleSettings;
import com.intellij.refactoring.JavaRefactoringSettings;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.NeedsIndex;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.intellij.java.codeInsight.template.postfix.templates.PostfixTemplateFixtureKt.postfixTemplateFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@IndexingModeTemplate
public class CastVarPostfixTemplateTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<PostfixTemplateFixture> postfix = postfixTemplateFixture(projectFixture, "castvar");

  @Test
  public void testSingleExpression() {
    doTest();
  }

  @Test
  public void testAssigned() {
    doTest();
  }

  @Test
  public void testTypeAnnotations() {
    doTest();
  }

  @Test
  public void testFinalSingleExpression() {
    JavaCodeStyleSettings customSettings = JavaCodeStyleSettings.getInstance(postfix.get().getFixture().getProject());
    customSettings.GENERATE_FINAL_LOCALS = true;

    doTest();
  }

  @Test
  public void testVarSingleExpression() {
    JavaRefactoringSettings instance = JavaRefactoringSettings.getInstance();
    instance.INTRODUCE_LOCAL_CREATE_VAR_TYPE = true;
    try {
      doTest();
    }
    finally {
      instance.INTRODUCE_LOCAL_CREATE_VAR_TYPE = false;
    }
  }

  private void doTest() {
    EdtTestUtil.runInEdtAndWait(() -> postfix.get().doTest(useModCommandTemplates()));
  }

  protected boolean useModCommandTemplates() {
    return false;
  }

  @NeedsIndex.SmartMode(reason = "The JUnit 3 dumb completion suite did not run the ModCommand variants")
  public static class ModCastVarPostfixTemplateTest extends CastVarPostfixTemplateTest {
    @Override
    protected boolean useModCommandTemplates() {
      return true;
    }

    /**
     * An {@code int} has no type to cast to, so every field of the template is empty. The formatter indents the line
     * without indent, and each field must still cover only its own empty text, not {@code " = ()"}.
     */
    @Test
    public void testEmptyFieldsOnLineWithoutIndent() {
      EdtTestUtil.runInEdtAndWait(() -> {
        LightJavaCodeInsightTestFixture fixture = super.postfix.get().getFixture();
        Registry.get("postfix.template.mod.completion.enabled").setValue(true, fixture.getTestRootDisposable());
        fixture.configureByText("Foo.java", """
            public class Foo {
              void m(String s) {
            s.length().castvar<caret>
              }
            }
            """);
        int offset = fixture.getCaretOffset();
        int prefixStart = LightModCompletionServiceImpl.computePrefixStart(fixture.getFile(), offset);
        List<ModCompletionItem> items = new ArrayList<>();
        LightModCompletionServiceImpl.getItems(fixture.getFile(), offset, 1, CompletionType.BASIC, items::add);
        ModCompletionItem castVarItem = ContainerUtil.find(items, item -> item.mainLookupString().equals("castvar"));
        assertNotNull(castVarItem, () -> "castvar is not found in " + ContainerUtil.map(items, ModCompletionItem::mainLookupString));
        ActionContext context = ActionContext.from(fixture.getEditor(), fixture.getFile())
          .withSelection(TextRange.create(prefixStart, offset));

        List<ModCommand> commands = castVarItem.perform(context, ModCompletionItem.DEFAULT_INSERTION_CONTEXT).unpack();
        ModUpdateFileText update = (ModUpdateFileText)ContainerUtil.find(commands, command -> command instanceof ModUpdateFileText);
        ModStartTemplate template = (ModStartTemplate)ContainerUtil.find(commands, command -> command instanceof ModStartTemplate);
        assertNotNull(update);
        assertNotNull(template);
        List<String> fieldTexts = ContainerUtil.map(template.fields(), field -> {
          String fieldName = field instanceof ModStartTemplate.ExpressionField expressionField
                             ? expressionField.varName()
                             : field.getClass().getSimpleName();
          return fieldName + "='" + field.range().substring(update.newText()) + "'";
        });
        assertEquals(List.of("typeVar=''", "typeVar=''", "varName=''", "EndField=''"), fieldTexts);
      });
    }
  }
}
