// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.hierarchy;

import com.intellij.ide.hierarchy.HierarchyBrowserBaseEx;
import com.intellij.ide.hierarchy.JavaHierarchyUtil;
import com.intellij.ide.hierarchy.call.CallerMethodsTreeStructure;
import com.intellij.ide.util.treeView.NodeDescriptor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiField;
import com.intellij.psi.search.ProjectScope;
import com.intellij.testFramework.codeInsight.hierarchy.HierarchyViewTestFixture;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import de.plushnikov.intellij.plugin.LombokTestUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static de.plushnikov.intellij.plugin.LombokFixturesKt.lombokCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Tests for CallHierarchy with Lombok annotations.
 * Compares the call hierarchy of Lombok-generated methods with equivalent plain Java implementations.
 * The test normalizes class names in the hierarchy dumps so that only the caller methods matter.
 * Only caller methods are compared, excluding internal class hierarchy elements.
 */
@TestApplication
public class LombokCallHierarchyTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(LombokTestUtil.LOMBOK_JAVA21_DESCRIPTOR);
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lombokCodeInsightFixture(projectFixture, "/hierarchy");



  // ==================== @Getter Comparison Test ====================

  @Test
  public void testGetterHierarchyComparison() {
    doCompareFieldHierarchies(
      "GetterLombok", "GetterLombokCaller", "name",
      "GetterPlainJava", "GetterPlainJavaCaller"
    );
  }

  // ==================== @Setter Comparison Test ====================

  @Test
  public void testSetterHierarchyComparison() {
    doCompareFieldHierarchies(
      "SetterLombok", "SetterLombokCaller", "value",
      "SetterPlainJava", "SetterPlainJavaCaller"
    );
  }

  // ==================== @Data Comparison Test ====================

  @Test
  public void testDataHierarchyComparison() {
    doCompareFieldHierarchies(
      "DataLombok", "DataLombokCaller", "id",
      "DataPlainJava", "DataPlainJavaCaller"
    );
  }

  // ==================== @Value Comparison Test ====================

  @Test
  public void testValueHierarchyComparison() {
    doCompareFieldHierarchies(
      "ValueLombok", "ValueLombokCaller", "code",
      "ValuePlainJava", "ValuePlainJavaCaller"
    );
  }

  // ==================== @ToString Comparison Test ====================

  @Test
  public void testToStringHierarchyComparison() {
    doCompareFieldHierarchies(
      "ToStringLombok", "ToStringLombokCaller", "description",
      "ToStringPlainJava", "ToStringPlainJavaCaller"
    );
  }

  // ==================== @Builder Comparison Test ====================

  @Test
  public void testBuilderHierarchyComparison() {
    doCompareFieldHierarchies(
      "BuilderLombok", "BuilderLombokCaller", "title",
      "BuilderPlainJava", "BuilderPlainJavaCaller"
    );
  }

  // ==================== Helper Methods ====================

  /**
   * Compares the call hierarchy of a field in a Lombok class with a one in a plain Java class.
   * The hierarchies are normalized to remove class name differences, so only the method structure matters.
   */
  private void doCompareFieldHierarchies(
    String lombokClassName, String lombokCallerClassName, String fieldName,
    String plainJavaClassName, String plainJavaCallerClassName) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();

    // Load all files together
    myFixture.configureByFiles(
      "/" + lombokClassName.replace('$', '/') + ".java",
      "/" + lombokCallerClassName + ".java",
      "/" + plainJavaClassName.replace('$', '/').split("\\$")[0] + ".java",
      "/" + plainJavaCallerClassName + ".java"
    );

    // Get Lombok hierarchy (field-based)
    ReadAction.runBlocking(() -> {
      @NotNull CallerMethodsTreeStructure lombokHierarchy = getFieldCallerHierarchy(lombokClassName, fieldName);

      // Get Plain Java hierarchy (field-based)
      @NotNull CallerMethodsTreeStructure plainJavaHierarchy = getFieldCallerHierarchy(plainJavaClassName, fieldName);

      final Comparator<NodeDescriptor<?>> nodeDescriptorComparator = JavaHierarchyUtil.getComparator(myFixture.getProject());
      String plainDumped = HierarchyViewTestFixture.dump(plainJavaHierarchy, null, nodeDescriptorComparator, 0);

      String plainDumpedNormalized = plainDumped.replaceAll(plainJavaClassName, lombokClassName);
      plainDumpedNormalized = plainDumpedNormalized.replaceAll(plainJavaCallerClassName, lombokCallerClassName);

      final String equalsMethodCall = "equals(Object) (" + lombokClassName + ")";
      if(StringUtil.getOccurrenceCount(plainDumpedNormalized, equalsMethodCall) > 1) {
        plainDumpedNormalized = removeFirstLineWithSubstring(plainDumpedNormalized, equalsMethodCall);
      }

      HierarchyViewTestFixture.doHierarchyTest(lombokHierarchy, plainDumpedNormalized);
    });
  }

  public static String removeFirstLineWithSubstring(String text, String substring) {
    AtomicBoolean removed = new AtomicBoolean(false);

    return Arrays.stream(text.split("\\R"))
      .filter(line -> {
        if (!removed.get() && line.contains(substring)) {
          removed.set(true);
          return false; // erstes Vorkommen raus
        }
        return true;
      })
      .collect(Collectors.joining(System.lineSeparator()));
  }

  @NotNull
  private CallerMethodsTreeStructure getFieldCallerHierarchy(String className, String fieldName) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiClass psiClass = JavaPsiFacade.getInstance(myFixture.getProject())
      .findClass(className, ProjectScope.getProjectScope(myFixture.getProject()));
    assertNotNull(psiClass, "Class '" + className + "' not found");

    PsiField field = psiClass.findFieldByName(fieldName, false);
    assertNotNull(field, "Field '" + fieldName + "' not found in " + className);

    return new CallerMethodsTreeStructure(myFixture.getProject(), field, HierarchyBrowserBaseEx.SCOPE_PROJECT, true);
  }
}
