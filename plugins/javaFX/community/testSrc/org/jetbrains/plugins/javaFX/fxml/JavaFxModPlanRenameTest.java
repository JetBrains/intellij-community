// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.javaFX.fxml;

import com.intellij.openapi.application.ReadAction;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiField;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.xml.XmlAttributeValue;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.rename.RenamePsiElementProcessor;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.ModPlanRenameTestSupport;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.plugins.javaFX.refactoring.JavaFxRenameAttributeProcessor;
import org.jetbrains.plugins.javaFX.refactoring.JavaFxRenameFxIdFieldProcessor;
import org.junit.jupiter.api.Test;

import static org.jetbrains.plugins.javaFX.fxml.JavaFxFixtureKt.javaFxFixture;
import static org.jetbrains.plugins.javaFX.fxml.JavaFxFixtureKt.javaFxProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class JavaFxModPlanRenameTest {
  private static final TestFixture<LightJavaProject> projectFixture = javaFxProjectFixture();
  private final TestFixture<JavaFxFixture> javaFx = javaFxFixture(projectFixture);

  @Test
  public void testFxIdRenamesTheControllerField() {
    LightJavaCodeInsightTestFixture myFixture = javaFx.get().getFixture();
    PsiClass controller = myFixture.addClass("""
                                               public class ExampleController {
                                                 public javafx.scene.control.PasswordField passwordField;
                                               }""");
    myFixture.configureByText("sample.fxml", """
      <?import javafx.scene.control.*?>
      <?import javafx.scene.layout.*?>
      <AnchorPane xmlns:fx="http://javafx.com/fxml" fx:controller="ExampleController">
        <PasswordField fx:id="pass<caret>wordField"/>
      </AnchorPane>""");
    XmlAttributeValue fxId = ReadAction.computeBlocking(
      () -> PsiTreeUtil.getParentOfType(myFixture.getFile().findElementAt(myFixture.getCaretOffset()), XmlAttributeValue.class));
    assertNotNull(fxId);
    ReadAction.runBlocking(() -> assertInstanceOf(JavaFxRenameAttributeProcessor.class, RenamePsiElementProcessor.forElement(fxId)));

    EdtTestUtil.runInEdtAndWait(() -> {
      ModPlanRenameTestSupport.renameOnModPlan(myFixture.getProject(), fxId, "secret", ModPlanOptionValues.EMPTY);

      assertNotNull(controller.findFieldByName("secret", false));
      assertTrue(myFixture.getFile().getText().contains("fx:id=\"secret\""));
    });
  }

  @Test
  public void testFxIdFieldRenamesTheNestedControllerField() {
    LightJavaCodeInsightTestFixture myFixture = javaFx.get().getFixture();
    myFixture.addClass("class InternalController {}");
    PsiClass controller = myFixture.addClass("""
                                               class NestedController {
                                                 @javafx.fxml.FXML private javafx.scene.layout.VBox internal;
                                                 @javafx.fxml.FXML InternalController internalController;
                                               }""");
    myFixture.configureByText("nested.fxml", """
      <?import javafx.scene.layout.VBox?>
      <VBox xmlns:fx="http://javafx.com/fxml" fx:controller="NestedController">
        <fx:include fx:id="internal" source="internal.fxml"/>
      </VBox>""");
    PsiField internal = ReadAction.computeBlocking(() -> controller.findFieldByName("internal", false));
    assertNotNull(internal);
    ReadAction.runBlocking(() -> assertInstanceOf(JavaFxRenameFxIdFieldProcessor.class, RenamePsiElementProcessor.forElement(internal)));

    EdtTestUtil.runInEdtAndWait(() -> {
      ModPlanRenameTestSupport.renameOnModPlan(myFixture.getProject(), internal, "newName", ModPlanOptionValues.EMPTY);

      assertNotNull(controller.findFieldByName("newName", false));
      assertNotNull(controller.findFieldByName("newNameController", false));
      assertTrue(myFixture.getFile().getText().contains("fx:id=\"newName\""));
    });
  }
}
