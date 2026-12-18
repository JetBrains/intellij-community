// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInsight.generation;

import com.intellij.analysis.AnalysisBundle;
import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.codeInsight.generation.EqualsHashCodeTemplatesManager;
import com.intellij.codeInsight.generation.EqualsHashCodeTemplatesManagerBase;
import com.intellij.codeInsight.generation.GenerateEqualsHashCodeModCommandAction;
import com.intellij.codeInspection.PatternVariableCanBeUsedInspection;
import com.intellij.codeInspection.options.OptMultiSelector;
import com.intellij.codeInspection.options.OptPane;
import com.intellij.codeInspection.options.OptionContainer;
import com.intellij.java.JavaBundle;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModChooseAction;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.ModDisplayMessage;
import com.intellij.modcommand.ModEditOptions;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiJavaFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.siyeh.ig.performance.CallToSimpleGetterInClassInspection;
import com.siyeh.ig.style.UnqualifiedMethodAccessInspection;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public final class GenerateEqualsHashCodeModCommandActionTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(JavaLightProjectDescriptors.JAVA_21);
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @Test
  public void equalsAndHashCodeFieldsOnOneForm() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByText("Test.java", """
      class Test {
        int first;
        int second;
        <caret>
      }
      """);
    ActionContext context = createContext(fixture);
    ModEditOptions<?> templateForm = ReadAction.computeBlocking(() -> findEditOptions(perform(context)));
    assertEquals("editing.altInsert.equals", ReadAction.computeBlocking(() -> templateForm.containerSupplier().get().getOptionsPane().helpId()));
    ModEditOptions<?> fieldsForm = answer(templateForm, Map.of());
    assertEquals(List.of(JavaBundle.message("generate.equals.hashcode.equals.fields.chooser.title"),
                         JavaBundle.message("generate.equals.hashcode.hashcode.fields.chooser.title")),
                 ReadAction.computeBlocking(() -> ContainerUtil.map(findSelectors(fieldsForm), selector -> selector.label().label())));
    Object first = firstElement(fieldsForm);
    ModCommand command = ReadAction.computeBlocking(() -> fieldsForm.applyOptions(Map.of("equalsFields", List.of(first),
                                                                                         "hashCodeFields", List.of(first))));
    execute(fixture, context, command);
    String text = fixture.getEditor().getDocument().getText();
    assertTrue(text.contains("public boolean equals(Object"), text);
    assertTrue(text.contains("public int hashCode()"), text);
    assertEquals(1, StringUtil.getOccurrenceCount(text, "second"), text);
  }

  @Test
  public void recordComponents() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    EqualsHashCodeTemplatesManager templatesManager = EqualsHashCodeTemplatesManager.getInstance();
    CodeInsightSettings settings = CodeInsightSettings.getInstance();
    boolean useInstanceof = settings.USE_INSTANCEOF_ON_EQUALS_PARAMETER;
    boolean useGetters = settings.USE_ACCESSORS_IN_EQUALS_HASHCODE;
    try {
      fixture.configureByText("Test.java", """
        record Point3(int x, int y, int z) {
            <caret>
        }
        """);
      ActionContext context = createContext(fixture);
      ModEditOptions<?> templateForm = ReadAction.computeBlocking(() -> findEditOptions(perform(context)));
      ModEditOptions<?> fieldsForm = answer(templateForm, Map.of(
        "template", EqualsHashCodeTemplatesManager.JAVA_UTIL_OBJECTS_EQUALS_AND_HASH_CODE,
        "typeComparison", findTypeComparison(templateForm, "GET_CLASS"),
        "useGetters", false));
      execute(fixture, context, ReadAction.computeBlocking(() -> fieldsForm.applyOptions(Map.of())));
      assertEquals("""
                     import java.util.Objects;
                     
                     record Point3(int x, int y, int z) {
                         @Override
                         public boolean equals(Object o) {
                             if (o == null || getClass() != o.getClass()) return false;
                             Point3 point3 = (Point3) o;
                             return x == point3.x && y == point3.y && z == point3.z;
                         }
                     
                         @Override
                         public int hashCode() {
                             return Objects.hash(x, y, z);
                         }
                     }
                     """, fixture.getEditor().getDocument().getText());
    }
    finally {
      templatesManager.getState().defaultTemplateName = null;
      settings.USE_INSTANCEOF_ON_EQUALS_PARAMETER = useInstanceof;
      settings.USE_ACCESSORS_IN_EQUALS_HASHCODE = useGetters;
    }
  }

  @Test
  public void hashCodeFieldNotInEqualsIsAnError() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByText("Test.java", """
      class Test {
        int first;
        int second;
        <caret>
      }
      """);
    ModEditOptions<?> fieldsForm = answer(ReadAction.computeBlocking(() -> findEditOptions(perform(createContext(fixture)))), Map.of());
    ReadAction.computeBlocking(() -> {
      OptionContainer container = fieldsForm.containerSupplier().get();
      List<OptMultiSelector> selectors =
        ContainerUtil.map(container.getOptionsPane().components(), c -> assertInstanceOf(OptMultiSelector.class, c));
      List<? extends OptMultiSelector.OptElement> fields = selectors.getFirst().elements();
      container.getOptionController().setOption("equalsFields", List.of(fields.getFirst()));
      container.getOptionController().setOption("hashCodeFields", List.of(fields.getFirst()));
      assertNull(container.findFormError());
      container.getOptionController().setOption("hashCodeFields", List.copyOf(fields));
      assertEquals(new OptionContainer.FormError(
                     "hashCodeFields", JavaBundle.message("generate.equals.hashcode.hashcode.fields.not.in.equals", fields.getLast().getText())),
                   container.findFormError());
      return null;
    });
  }

  @Test
  public void onlyHashCodeWhenEqualsExists() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByText("Test.java", """
      class Test {
        int first;
        public boolean equals(Object o) { return false; }
        <caret>
      }
      """);
    ActionContext context = createContext(fixture);
    assertEquals(JavaBundle.message("generate.hashcode.wizard.title"), ReadAction.computeBlocking(
      () -> Objects.requireNonNull(new GenerateEqualsHashCodeModCommandAction().getPresentation(context)).name()));
    ModEditOptions<?> templateForm = ReadAction.computeBlocking(() -> findEditOptions(perform(context)));
    assertEquals(JavaBundle.message("generate.hashcode.wizard.title"), templateForm.title());
    ModEditOptions<?> fieldsForm = answer(templateForm, Map.of());
    List<OptMultiSelector> selectors = ReadAction.computeBlocking(() -> findSelectors(fieldsForm));
    assertEquals(1, selectors.size());
    assertEquals(JavaBundle.message("generate.equals.hashcode.hashcode.fields.chooser.title"), selectors.getFirst().label().label());
    // Only hashCode() is generated, so no equals() list limits the hashCode() list.
    assertNull(ReadAction.computeBlocking(() -> fieldsForm.containerSupplier().get().findFormError()));
  }

  @Test
  public void bothMethodsExistAsksToReplace() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByText("Test.java", """
      class Test {
        int first;
        public boolean equals(Object o) { return false; }
        public int hashCode() { return 0; }
        <caret>
      }
      """);
    ModCommand command = ReadAction.computeBlocking(() -> perform(createContext(fixture)));
    assertEquals(2, assertInstanceOf(ModChooseAction.class, command).actions().size());
  }

  @Test
  public void replaceExistingMethods() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByText("Test.java", """
      class Test {
        int first;
        public boolean equals(Object o) { return true; }
        public int hashCode() { return 42; }
        <caret>
      }
      """);
    ActionContext context = createContext(fixture);
    ModEditOptions<?> templateForm = ReadAction.computeBlocking(() -> {
      ModChooseAction chooser = assertInstanceOf(ModChooseAction.class, perform(context));
      return findEditOptions(chooser.actions().getFirst().perform(context));
    });
    ModEditOptions<?> fieldsForm = answer(templateForm, Map.of());
    execute(fixture, context, ReadAction.computeBlocking(() -> fieldsForm.applyOptions(Map.of())));
    String text = fixture.getEditor().getDocument().getText();
    assertFalse(text.contains("return true;"), text);
    assertFalse(text.contains("return 42;"), text);
    assertEquals(1, StringUtil.getOccurrenceCount(text, "public boolean equals(Object"), text);
    assertEquals(1, StringUtil.getOccurrenceCount(text, "public int hashCode()"), text);
  }

  @Test
  public void noFieldsShowsError() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByText("Test.java", """
      class Test {
        static int first;
        <caret>
      }
      """);
    ModCommand command = ReadAction.computeBlocking(() -> perform(createContext(fixture)));
    assertEquals(JavaBundle.message("generate.equals.no.fields.for.generation"),
                 assertInstanceOf(ModDisplayMessage.class, command).messageText());
  }

  @Test
  public void deletedFieldStopsTheWizard() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByText("Test.java", """
      class Test {
        int first;
        int second;
        <caret>
      }
      """);
    ModEditOptions<?> fieldsForm = answer(ReadAction.computeBlocking(() -> findEditOptions(perform(createContext(fixture)))), Map.of());
    EdtTestUtil.runInEdtAndWait(() -> WriteCommandAction.runWriteCommandAction(fixture.getProject(), () -> {
      PsiClass aClass = ((PsiJavaFile)fixture.getFile()).getClasses()[0];
      Objects.requireNonNull(aClass.findFieldByName("second", false)).delete();
    }));
    ModCommand command = ReadAction.computeBlocking(() -> fieldsForm.applyOptions(Map.of()));
    assertEquals(AnalysisBundle.message("tooltip.element.not.valid.anymore.try.again"),
                 assertInstanceOf(ModDisplayMessage.class, command).messageText());
  }

  @Test
  public void nonNullFormOnlyForTemplateWithNullChecks() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByText("Test.java", """
      class Test {
        String first;
        <caret>
      }
      """);
    ModEditOptions<?> templateForm = ReadAction.computeBlocking(() -> findEditOptions(perform(createContext(fixture))));
    ModEditOptions<?> fieldsForm = answer(templateForm, Map.of("template", EqualsHashCodeTemplatesManagerBase.INTELLI_J_DEFAULT));
    ModEditOptions<?> nonNullForm = answer(fieldsForm, Map.of());
    assertEquals(JavaBundle.message("generate.equals.hashcode.non.null.fields.chooser.title"),
                 ReadAction.computeBlocking(() -> findSelectors(nonNullForm).getFirst().label().label()));

    ModEditOptions<?> objectsFieldsForm = answer(templateForm, Map.of(
      "template", EqualsHashCodeTemplatesManager.JAVA_UTIL_OBJECTS_EQUALS_AND_HASH_CODE));
    assertNull(ReadAction.computeBlocking(() -> findEditOptionsOrNull(objectsFieldsForm.applyOptions(Map.of()))));
  }

  @Test
  public void storeTemplateAndOptions() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    EqualsHashCodeTemplatesManager templatesManager = EqualsHashCodeTemplatesManager.getInstance();
    CodeInsightSettings settings = CodeInsightSettings.getInstance();
    boolean useInstanceof = settings.USE_INSTANCEOF_ON_EQUALS_PARAMETER;
    boolean useGetters = settings.USE_ACCESSORS_IN_EQUALS_HASHCODE;
    try {
      fixture.configureByText("Test.java", """
        class Test {
          int first;
          <caret>
        }
        """);
      ActionContext context = createContext(fixture);
      ModEditOptions<?> templateForm = ReadAction.computeBlocking(() -> findEditOptions(perform(context)));
      ModEditOptions<?> fieldsForm = answer(templateForm, Map.of(
        "template", EqualsHashCodeTemplatesManagerBase.INTELLI_J_DEFAULT,
        "typeComparison", findTypeComparison(templateForm, useInstanceof ? "GET_CLASS" : "INSTANCEOF"),
        "useGetters", !useGetters));
      execute(fixture, context, ReadAction.computeBlocking(() -> fieldsForm.applyOptions(Map.of())));
      assertEquals(EqualsHashCodeTemplatesManagerBase.INTELLI_J_DEFAULT, templatesManager.getDefaultTemplateBaseName());
      assertEquals(!useInstanceof, settings.USE_INSTANCEOF_ON_EQUALS_PARAMETER);
      assertEquals(!useGetters, settings.USE_ACCESSORS_IN_EQUALS_HASHCODE);
    }
    finally {
      templatesManager.getState().defaultTemplateName = null;
      settings.USE_INSTANCEOF_ON_EQUALS_PARAMETER = useInstanceof;
      settings.USE_ACCESSORS_IN_EQUALS_HASHCODE = useGetters;
    }
  }

  @Test
  public void cleanupIntroducesPatternVariable() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    EqualsHashCodeTemplatesManager templatesManager = EqualsHashCodeTemplatesManager.getInstance();
    CodeInsightSettings settings = CodeInsightSettings.getInstance();
    boolean useInstanceof = settings.USE_INSTANCEOF_ON_EQUALS_PARAMETER;
    try {
      fixture.enableInspections(new PatternVariableCanBeUsedInspection());
      fixture.configureByText("Test.java", """
        class Test {
          int first;
          <caret>
        }
        """);
      ActionContext context = createContext(fixture);
      ModEditOptions<?> templateForm = ReadAction.computeBlocking(() -> findEditOptions(perform(context)));
      ModEditOptions<?> fieldsForm = answer(templateForm, Map.of(
        "template", EqualsHashCodeTemplatesManagerBase.INTELLI_J_DEFAULT,
        "typeComparison", findTypeComparison(templateForm, "INSTANCEOF")));
      execute(fixture, context, ReadAction.computeBlocking(() -> fieldsForm.applyOptions(Map.of())));
      String text = fixture.getEditor().getDocument().getText();
      assertTrue(text.contains("o instanceof Test test"), text);
      assertFalse(text.contains("(Test) o"), text);
    }
    finally {
      templatesManager.getState().defaultTemplateName = null;
      settings.USE_INSTANCEOF_ON_EQUALS_PARAMETER = useInstanceof;
    }
  }

  @Test
  public void cleanupQualifiesGetterBeforeInline() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    EqualsHashCodeTemplatesManager templatesManager = EqualsHashCodeTemplatesManager.getInstance();
    CodeInsightSettings settings = CodeInsightSettings.getInstance();
    boolean useInstanceof = settings.USE_INSTANCEOF_ON_EQUALS_PARAMETER;
    boolean useGetters = settings.USE_ACCESSORS_IN_EQUALS_HASHCODE;
    try {
      fixture.enableInspections(new CallToSimpleGetterInClassInspection(), new UnqualifiedMethodAccessInspection());
      fixture.configureByText("Test.java", """
        class Test {
            byte a7;
            Object a13;

            public byte getA7() {
                return a7;
            }

            <caret>
        }
        """);
      ActionContext context = createContext(fixture);
      ModEditOptions<?> templateForm = ReadAction.computeBlocking(() -> findEditOptions(perform(context)));
      ModEditOptions<?> fieldsForm = answer(templateForm, Map.of(
        "template", EqualsHashCodeTemplatesManager.JAVA_UTIL_OBJECTS_EQUALS_AND_HASH_CODE,
        "typeComparison", findTypeComparison(templateForm, "GET_CLASS"),
        "useGetters", true));
      execute(fixture, context, ReadAction.computeBlocking(() -> fieldsForm.applyOptions(Map.of())));
      assertEquals("""
                     import java.util.Objects;

                     class Test {
                         byte a7;
                         Object a13;

                         public byte getA7() {
                             return a7;
                         }

                         @Override
                         public boolean equals(Object o) {
                             if (o == null || this.getClass() != o.getClass()) return false;
                             Test test = (Test) o;
                             return this.a7 == test.a7 && Objects.equals(a13, test.a13);
                         }

                         @Override
                         public int hashCode() {
                             return Objects.hash(this.a7, a13);
                         }
                     }
                     """, fixture.getEditor().getDocument().getText());
    }
    finally {
      templatesManager.getState().defaultTemplateName = null;
      settings.USE_INSTANCEOF_ON_EQUALS_PARAMETER = useInstanceof;
      settings.USE_ACCESSORS_IN_EQUALS_HASHCODE = useGetters;
    }
  }

  private static @NotNull ActionContext createContext(@NotNull LightJavaCodeInsightTestFixture fixture) {
    return ReadAction.computeBlocking(() -> ActionContext.from(fixture.getEditor(), fixture.getFile()));
  }

  private static @NotNull ModCommand perform(@NotNull ActionContext context) {
    return new GenerateEqualsHashCodeModCommandAction().perform(context);
  }

  /**
   * @return the next form after the answer with {@code values}; the other options keep their initial values
   */
  private static @NotNull ModEditOptions<?> answer(@NotNull ModEditOptions<?> form, @NotNull Map<String, Object> values) {
    return ReadAction.computeBlocking(() -> findEditOptions(form.applyOptions(values)));
  }

  private static @NotNull ModEditOptions<?> findEditOptions(@NotNull ModCommand command) {
    return assertInstanceOf(ModEditOptions.class, findEditOptionsOrNull(command));
  }

  private static ModEditOptions<?> findEditOptionsOrNull(@NotNull ModCommand command) {
    return (ModEditOptions<?>)ContainerUtil.findLast(command.unpack(), c -> c instanceof ModEditOptions);
  }

  private static @NotNull List<OptMultiSelector> findSelectors(@NotNull ModEditOptions<?> form) {
    OptPane pane = form.containerSupplier().get().getOptionsPane();
    return ContainerUtil.map(pane.components(), component -> assertInstanceOf(OptMultiSelector.class, component));
  }

  private static @NotNull Object firstElement(@NotNull ModEditOptions<?> form) {
    return ReadAction.computeBlocking(
      () -> findSelectors(form).getFirst().elements().getFirst());
  }

  /**
   * @return the constant of the private enum of the action, which the radio buttons of the type comparison set
   */
  @SuppressWarnings({"unchecked", "rawtypes"})
  private static @NotNull Object findTypeComparison(@NotNull ModEditOptions<?> form, @NotNull String name) {
    Object current = form.containerSupplier().get().getOptionController().getOption("typeComparison");
    return Enum.valueOf(((Enum)Objects.requireNonNull(current)).getDeclaringClass(), name);
  }

  private static void execute(@NotNull LightJavaCodeInsightTestFixture fixture, @NotNull ActionContext context, @NotNull ModCommand command) {
    assertFalse(command.isEmpty());
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(
      fixture.getProject(), () -> ModCommandExecutor.getInstance().executeInteractively(context, command, fixture.getEditor()), null, null));
  }
}
