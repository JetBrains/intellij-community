// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInsight.generation;

import com.intellij.codeInsight.generation.GenerateGetterSetterModCommandAction;
import com.intellij.codeInsight.generation.GetterTemplatesManager;
import com.intellij.codeInspection.localCanBeFinal.LocalCanBeFinal;
import com.intellij.codeInspection.options.OptDropdown;
import com.intellij.codeInspection.options.OptHorizontalStack;
import com.intellij.codeInspection.options.OptPane;
import com.intellij.codeInspection.options.OptionContainer;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.ModEditOptions;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.util.Pair;
import com.intellij.refactoring.JavaRefactoringSettings;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.siyeh.ig.style.UnqualifiedFieldAccessInspection;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Objects;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public final class GenerateGetterSetterModCommandActionTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  private static final String RECORDS_STYLE = "Records style";

  @Test
  public void formHasHelpIdAndTemplateButton() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByText("Test.java", """
      class Test {
        int x;<caret>
      }
      """);
    OptPane pane = ReadAction.computeBlocking(() -> findEditOptions(fixture).containerSupplier().get().getOptionsPane());
    assertEquals("Generate_Getter_Dialog", pane.helpId());
    OptHorizontalStack templateRow = assertInstanceOf(OptHorizontalStack.class, pane.components().get(1));
    assertEquals("getterTemplate", assertInstanceOf(OptDropdown.class, templateRow.children().getFirst()).bindId());
    assertEquals(2, templateRow.children().size());
  }

  @Test
  public void storeTemplateAndCopyAllAnnotations() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    GetterTemplatesManager templatesManager = GetterTemplatesManager.getInstance();
    JavaRefactoringSettings settings = JavaRefactoringSettings.getInstance();
    try {
      fixture.configureByText("Test.java", """
        class Test {
          int x;<caret>
        }
        """);
      Pair<ActionContext, ModCommand> pair = ReadAction.computeBlocking(() -> {
        ActionContext context = ActionContext.from(fixture.getEditor(), fixture.getFile());
        ModEditOptions<?> editOptions = findEditOptions(fixture);
        return Pair.create(context, editOptions.applyOptions(Map.of("getterTemplate", RECORDS_STYLE, "copyAllAnnotations", true)));
      });
      EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(
        fixture.getProject(),
        () -> ModCommandExecutor.getInstance().executeInteractively(pair.first, pair.second, fixture.getEditor()),
        null, null));
      assertEquals(RECORDS_STYLE, templatesManager.getDefaultTemplate().getName());
      assertTrue(settings.GENERATE_ALL_ANNOTATIONS);
    }
    finally {
      templatesManager.getState().defaultTemplateName = null;
      settings.GENERATE_ALL_ANNOTATIONS = false;
    }
  }

  @Test
  public void templateFollowsDefaultChangedBySettings() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    GetterTemplatesManager templatesManager = GetterTemplatesManager.getInstance();
    try {
      fixture.configureByText("Test.java", """
        class Test {
          int x;<caret>
        }
        """);
      OptionContainer container = ReadAction.computeBlocking(() -> findEditOptions(fixture).containerSupplier().get());
      container.getOptionsPane();
      // The dialog of the template button makes its selected template the default one.
      templatesManager.setDefaultTemplate(Objects.requireNonNull(templatesManager.findTemplateByName(RECORDS_STYLE)));
      container.getOptionsPane();
      assertEquals(RECORDS_STYLE, container.getOptionController().getOption("getterTemplate"));
    }
    finally {
      templatesManager.getState().defaultTemplateName = null;
    }
  }

  @Test
  public void cleanupGeneratedAccessors() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.enableInspections(new UnqualifiedFieldAccessInspection(), new LocalCanBeFinal());
    fixture.configureByText("Test.java", """
      class Test {
        int x;<caret>
      }
      """);
    Pair<ActionContext, ModCommand> pair = ReadAction.computeBlocking(() -> {
      ActionContext context = ActionContext.from(fixture.getEditor(), fixture.getFile());
      ModEditOptions<?> editOptions = findEditOptions(fixture, GenerateGetterSetterModCommandAction.gettersAndSetters());
      return Pair.create(context, editOptions.applyOptions(Map.of()));
    });
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(
      fixture.getProject(),
      () -> ModCommandExecutor.getInstance().executeInteractively(pair.first, pair.second, fixture.getEditor()),
      null, null));
    fixture.checkResult("""
      class Test {
        int x;

          public int getX() {
              return this.x;
          }

          public void setX(final int x) {
              this.x = x;
          }
      }
      """);
  }

  private static @NotNull ModEditOptions<?> findEditOptions(@NotNull LightJavaCodeInsightTestFixture fixture) {
    return findEditOptions(fixture, GenerateGetterSetterModCommandAction.getters());
  }

  private static @NotNull ModEditOptions<?> findEditOptions(@NotNull LightJavaCodeInsightTestFixture fixture,
                                                            @NotNull ModCommandAction action) {
    ActionContext context = ActionContext.from(fixture.getEditor(), fixture.getFile());
    ModCommand command = action.perform(context);
    return assertInstanceOf(ModEditOptions.class, ContainerUtil.findLast(command.unpack(), c -> c instanceof ModEditOptions));
  }
}
