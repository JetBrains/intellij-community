// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.extension;

import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiRecordComponent;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.rename.ModPlanRenameOptions;
import com.intellij.refactoring.rename.naming.ConstructorParameterOnFieldRenameRenamerFactory;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.ModPlanRenameTestSupport;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import de.plushnikov.intellij.plugin.LombokTestUtil;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static de.plushnikov.intellij.plugin.LombokFixturesKt.lombokCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Tests for {@link LombokRenameFieldReferenceProcessor}
 */
@TestApplication
public class LombokRenameFieldReferenceProcessorTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(LombokTestUtil.LOMBOK_JAVA21_DESCRIPTOR);
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lombokCodeInsightFixture(projectFixture, "/extension");

  @Test
  public void testRenameFieldInDataClass() {
    doTest("RenameFieldInDataClass", "oldField", "newField");
  }

  @Test
  public void testRenameFieldInDataClassOnModPlan() {
    doTest("RenameFieldInDataClass", "oldField", "newField", true);
  }

  @Test
  public void testRenameFieldInBuilderClass() {
    doTest("RenameFieldInBuilderClass", "oldField", "newField");
  }

  @Test
  public void testRenameFieldInBuilderClassOnModPlan() {
    doTest("RenameFieldInBuilderClass", "oldField", "newField", true);
  }

  @Test
  public void testRenameFieldInDataBuilderClass() {
    doTest("RenameFieldInDataBuilderClass", "oldField", "newField");
  }

  @Test
  public void testRenameFieldInDataBuilderClassOnModPlan() {
    doTest("RenameFieldInDataBuilderClass", "oldField", "newField", true);
  }

  @Test
  public void testRenameFieldInRecord() {
    doTest("RenameFieldInRecord", "oldField", "newField");
  }

  @Test
  public void testRenameFieldInRecordOnModPlan() {
    doTest("RenameFieldInRecord", "oldField", "newField", true);
  }

  @Test
  public void testRenameFieldInRecordWithBuilder() {
    doTest("RenameFieldInRecordWithBuilder", "oldField", "newField");
  }

  @Test
  public void testRenameFieldInRecordWithBuilderOnModPlan() {
    doTest("RenameFieldInRecordWithBuilder", "oldField", "newField", true);
  }

  @Test
  public void testRenameFieldWithWithAnnotation() {
    doTest("RenameFieldWithWithAnnotation", "oldField", "newField");
  }

  @Test
  public void testRenameFieldWithWithAnnotationOnModPlan() {
    doTest("RenameFieldWithWithAnnotation", "oldField", "newField", true);
  }

  @Test
  public void testRenameFieldWithFieldNameConstants() {
    doTest("RenameFieldWithFieldNameConstants", "oldField", "newField");
  }

  @Test
  public void testRenameFieldWithFieldNameConstantsOnModPlan() {
    doTest("RenameFieldWithFieldNameConstants", "oldField", "newField", true);
  }

  @Test
  public void testRenameFieldWithWithAndFieldNameConstants() {
    doTest("RenameFieldWithWithAndFieldNameConstants", "oldField", "newField");
  }

  @Test
  public void testRenameFieldWithWithAndFieldNameConstantsOnModPlan() {
    doTest("RenameFieldWithWithAndFieldNameConstants", "oldField", "newField", true);
  }

  @Test
  public void testRenameFieldWithWitherAndFieldNameConstants() {
    doTest("RenameFieldWithWitherAndFieldNameConstants", "oldField", "newField");
  }

  @Test
  public void testRenameFieldWithWitherAndFieldNameConstantsOnModPlan() {
    doTest("RenameFieldWithWitherAndFieldNameConstants", "oldField", "newField", true);
  }

  private void doTest(final String className, final String oldFieldName, final String newFieldName) {
    doTest(className, oldFieldName, newFieldName, false);
  }

  /** The class name is the name of the test data too. */
  private void doTest(String className, String oldFieldName, String newFieldName, boolean onModPlan) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(className + ".java");
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiClass aClass = myFixture.findClass(className);
      assertNotNull(aClass, "Tested class not found");

      PsiField field = aClass.findFieldByName(oldFieldName, false);
      if (field == null) {
        // Try to find record component
        for (PsiRecordComponent recordComponent : aClass.getRecordComponents()) {
          if (oldFieldName.equals(recordComponent.getName())) {
            // Position caret at the record component
            myFixture.getEditor().getCaretModel().moveToOffset(recordComponent.getTextOffset());
            renameElementAtCaret(myFixture, newFieldName, onModPlan);
            break;
          }
        }
      }
      else {
        // Position caret at the field
        myFixture.getEditor().getCaretModel().moveToOffset(field.getTextOffset());
        renameElementAtCaret(myFixture, newFieldName, onModPlan);
      }

      myFixture.checkResultByFile(className + "_after.java", true);
    });
  }

  private static void renameElementAtCaret(LightJavaCodeInsightTestFixture myFixture, String newName, boolean onModPlan) {
    if (onModPlan) {
      // The legacy rename always runs a renamer with no option, such as the one of the constructor parameter of the field.
      ModPlanOptionValues options = ModPlanRenameTestSupport.withRenamersOf(ConstructorParameterOnFieldRenameRenamerFactory.class)
        .with(ModPlanRenameOptions.SEARCH_IN_COMMENTS, false)
        .with(ModPlanRenameOptions.SEARCH_TEXT_OCCURRENCES, false);
      ModPlanRenameTestSupport.renameOnModPlan(myFixture.getProject(), myFixture.getElementAtCaret(), newName, options);
    }
    else {
      myFixture.renameElementAtCaret(newName);
    }
  }
}
