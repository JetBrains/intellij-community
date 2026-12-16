// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.java.psi.resolve;

import com.intellij.lang.ASTNode;
import com.intellij.lang.jvm.JvmParameter;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFileFilter;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiNewExpression;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiRecordComponent;
import com.intellij.psi.PsiReference;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.PsiTypes;
import com.intellij.psi.impl.PsiFileEx;
import com.intellij.psi.impl.PsiManagerEx;
import com.intellij.psi.impl.PsiModificationTrackerImpl;
import com.intellij.psi.impl.light.LightRecordCanonicalConstructor;
import com.intellij.psi.impl.light.LightRecordMethod;
import com.intellij.psi.util.JavaPsiRecordUtil;
import com.intellij.psi.util.MethodSignature;
import com.intellij.psi.util.MethodSignatureBackedByPsiMethod;
import com.intellij.psi.util.PsiModificationTracker;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.LightResolveFixture;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.intellij.testFramework.LightResolveFixtureKt.lightResolveFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ResolveRecordMethodsTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightResolveFixture> resolveFixture = lightResolveFixture(projectFixture);

  private PsiElement resolve() {
    PsiReference ref = resolveFixture.get().findReferenceAtCaret("method/records/" + resolveFixture.get().getTestName(false) + ".java");
    return ReadAction.computeBlocking(() -> ref.resolve());
  }

  @Test
  public void testRecordComponent() {
    LightJavaCodeInsightTestFixture myFixture = resolveFixture.get().getFixture();
    PsiElement target = resolve();
    ReadAction.runBlocking(() -> {
      assertTrue(target instanceof PsiMethod);
      PsiMethod targetMethod = (PsiMethod)target;
      PsiType returnType = targetMethod.getReturnType();
      assertEquals(PsiTypes.intType().createArrayType(), returnType);

      PsiJavaFile file = (PsiJavaFile)myFixture.getFile();

      PsiClass outerClass = file.getClasses()[0];
      PsiClass record = outerClass.getInnerClasses()[0];
      PsiRecordComponent[] components = record.getRecordComponents();
      assertThat(components).hasSize(1);
      assertEquals(target.getTextOffset(), components[0].getTextOffset());
      assertEquals(List.of("F", "M", "T"),
                   ContainerUtil.map(components[0].getAnnotations(), PsiAnnotation::getQualifiedName));
      assertEquals(List.of("M", "T"),
                   ContainerUtil.map(targetMethod.getAnnotations(), PsiAnnotation::getQualifiedName));
      assertEquals(List.of("M", "T"),
                   ContainerUtil.map(targetMethod.getModifierList().getAnnotations(), PsiAnnotation::getQualifiedName));
      assertEquals(List.of("T1"),
                   ContainerUtil.map(returnType.getAnnotations(), PsiAnnotation::getQualifiedName));
      assertFalse(targetMethod.hasAnnotation("F"));
      assertFalse(targetMethod.getModifierList().hasAnnotation("F"));
      assertTrue(targetMethod.hasAnnotation("T"));
      assertTrue(targetMethod.getModifierList().hasAnnotation("T"));
      assertNull(targetMethod.getAnnotation("F"));
      assertTrue(targetMethod.hasAnnotation("M"));
      assertNotNull(targetMethod.getAnnotation("M"));
      assertNotNull(targetMethod.getModifierList().findAnnotation("M"));
    });
  }

  @Test
  public void testRecordField() {
    LightJavaCodeInsightTestFixture myFixture = resolveFixture.get().getFixture();
    PsiElement target = resolve();
    ReadAction.runBlocking(() -> {
      assertTrue(target instanceof PsiField);
      PsiField targetField = (PsiField)target;
      PsiType type = targetField.getType();
      assertEquals(PsiTypes.intType(), type);

      PsiJavaFile file = (PsiJavaFile)myFixture.getFile();

      PsiClass record = file.getClasses()[0];
      assertNavigatesToFirstRecordComponent(record, target);
      assertEquals(List.of("F", "T"),
                   ContainerUtil.map(targetField.getAnnotations(), PsiAnnotation::getQualifiedName));
      assertEquals(List.of("T"),
                   ContainerUtil.map(type.getAnnotations(), PsiAnnotation::getQualifiedName));
      assertTrue(targetField.hasAnnotation("F"));
      assertNotNull(targetField.getAnnotation("F"));
      assertTrue(targetField.getModifierList().hasAnnotation("F"));
      assertTrue(targetField.hasAnnotation("T"));
      assertFalse(targetField.hasAnnotation("M"));
      assertNull(targetField.getAnnotation("M"));
    });
  }

  @Test
  public void testCompactConstructor() {
    LightJavaCodeInsightTestFixture myFixture = resolveFixture.get().getFixture();
    PsiElement target = resolve();
    ReadAction.runBlocking(() -> {
      assertTrue(target instanceof PsiParameter);
      PsiParameter parameter = (PsiParameter)target;
      assertEquals(PsiTypes.intType(), parameter.getType());

      PsiJavaFile file = (PsiJavaFile)myFixture.getFile();

      PsiClass record = file.getClasses()[0];
      assertNavigatesToFirstRecordComponent(record, target);
      PsiMethod[] constructors = record.getConstructors();
      assertEquals(1, constructors.length);
      JvmParameter[] parameters = constructors[0].getParameters();
      assertEquals(1, parameters.length);
      assertEquals(parameters[0], parameter);
      assertEquals(List.of("P", "T"),
                   ContainerUtil.map(parameter.getAnnotations(), PsiAnnotation::getQualifiedName));
      assertEquals(List.of("T"),
                   ContainerUtil.map(parameter.getType().getAnnotations(), PsiAnnotation::getQualifiedName));
    });
  }

  @Test
  public void testCanonicalConstructor() {
    LightJavaCodeInsightTestFixture myFixture = resolveFixture.get().getFixture();
    PsiElement target = resolve();
    ReadAction.runBlocking(() -> {
      assertTrue(target instanceof PsiClass);
      PsiMethod[] constructors = ((PsiClass)target).getConstructors();
      assertEquals(1, constructors.length);
      PsiMethod constructor = constructors[0];
      assertTrue(constructor instanceof LightRecordCanonicalConstructor);
      int offset = myFixture.getEditor().getCaretModel().getOffset();
      PsiNewExpression expr = PsiTreeUtil.findElementOfClassAtOffset(myFixture.getFile(), offset, PsiNewExpression.class, false);
      assertEquals(constructor, expr.resolveConstructor());
    });
  }

  @Test
  public void testAugmentsFromStubsDoNotLoadAst() {
    LightJavaCodeInsightTestFixture myFixture = resolveFixture.get().getFixture();
    PsiJavaFile file = (PsiJavaFile)myFixture.addFileToProject("StubRecord.java", """
      import java.lang.annotation.*;
      import java.util.List;
      
      record StubRecord(@Deprecated String a, @T String b, List<@T String> c, int @T [] d, String... e) {}
      
      @Target(ElementType.TYPE_USE)
      @interface T {}
      """);
    PsiManagerEx.getInstanceEx(myFixture.getProject())
      .setAssertOnFileLoadingFilter(file.getVirtualFile()::equals, myFixture.getTestRootDisposable());
    List<PsiType> parameterTypes = ReadAction.computeBlocking(() -> {
      assertFalse(((PsiFileEx)file).isContentsLoaded());
      PsiClass record = file.getClasses()[0];
      record.getMethods();
      record.getFields();
      PsiParameter[] parameters = record.getConstructors()[0].getParameterList().getParameters();
      List<PsiType> types = ContainerUtil.map(parameters, PsiParameter::getType);
      assertFalse(((PsiFileEx)file).isContentsLoaded());
      return types;
    });
    PsiManagerEx.getInstanceEx(myFixture.getProject())
      .setAssertOnFileLoadingFilter(VirtualFileFilter.NONE, myFixture.getTestRootDisposable());
    // The annotated canonical text reads the text of the annotations of the modifier list, and this can load the AST
    assertEquals(List.of("java.lang.String", "java.lang.@T String", "java.util.List<java.lang.@T String>", "int @T []", "java.lang.String..."),
                 ReadAction.computeBlocking(() -> ContainerUtil.map(parameterTypes, t -> t.getCanonicalText(true))));
    // The augments built from the stubs stay cached until the next PSI change
    List<String> fromStubs = ReadAction.computeBlocking(() -> describeMembers(file.getClasses()[0]));
    // A strong reference keeps the AST, so the next augments come from it
    ASTNode fileNode = ReadAction.computeBlocking(() -> file.getNode());
    assertTrue(((PsiFileEx)file).isContentsLoaded());
    WriteAction.runAndWait(() -> ((PsiModificationTrackerImpl)PsiModificationTracker.getInstance(myFixture.getProject())).incCounter());
    List<String> fromAst = ReadAction.computeBlocking(() -> describeMembers(file.getClasses()[0]));
    assertNotNull(fileNode);
    assertEquals(String.join("\n", fromAst), String.join("\n", fromStubs));
    assertEquals(6 + 5, fromStubs.size());
  }

  @Test
  public void testCanonicalConstructorParameterTypesWithDuplicateComponentNames() {
    LightJavaCodeInsightTestFixture myFixture = resolveFixture.get().getFixture();
    PsiJavaFile file = (PsiJavaFile)myFixture.addFileToProject("DuplicateRecord.java", "record DuplicateRecord(int a, String a) {}");
    ReadAction.runBlocking(() -> {
      PsiParameter[] parameters = file.getClasses()[0].getConstructors()[0].getParameterList().getParameters();
      assertEquals(List.of("int", "java.lang.String"), ContainerUtil.map(parameters, p -> p.getType().getCanonicalText()));
    });
  }

  @Test
  public void testExplicitConstructorsFromStubsDoNotLoadAst() {
    LightJavaCodeInsightTestFixture myFixture = resolveFixture.get().getFixture();
    PsiJavaFile file = (PsiJavaFile)myFixture.addFileToProject("ExplicitConstructors.java", """
      record Canonical(int a) { Canonical(int a) { this.a = a; } }
      record NonCanonical(int a) { NonCanonical() { this(1); } }
      record Compact(int a) { Compact { } }
      """);
    PsiManagerEx.getInstanceEx(myFixture.getProject())
      .setAssertOnFileLoadingFilter(file.getVirtualFile()::equals, myFixture.getTestRootDisposable());
    ReadAction.runBlocking(() -> {
      assertFalse(((PsiFileEx)file).isContentsLoaded());
      List<String> constructors = new ArrayList<>();
      for (PsiClass record : file.getClasses()) {
        for (PsiMethod constructor : record.getConstructors()) {
          constructors.add(record.getName() +
                           " synthetic=" + (constructor instanceof LightRecordCanonicalConstructor) +
                           " compact=" + JavaPsiRecordUtil.isCompactConstructor(constructor) +
                           " canonical=" + JavaPsiRecordUtil.isCanonicalConstructor(constructor));
        }
      }
      assertThat(constructors).containsExactlyInAnyOrder(
        "Canonical synthetic=false compact=false canonical=true",
        "NonCanonical synthetic=false compact=false canonical=false",
        "NonCanonical synthetic=true compact=false canonical=true",
        "Compact synthetic=false compact=true canonical=true");
      assertFalse(((PsiFileEx)file).isContentsLoaded());
    });
  }

  @Test
  public void testCanonicalConstructorSignatureWithCStyleArray() {
    LightJavaCodeInsightTestFixture myFixture = resolveFixture.get().getFixture();
    PsiJavaFile file = (PsiJavaFile)myFixture.addFileToProject("ArrayRecord.java", "record ArrayRecord(int a[], int[] b[]) {}");
    ReadAction.runBlocking(() -> {
      // A strong reference keeps the AST, so the constructor comes from it
      ASTNode fileNode = file.getNode();
      PsiMethod constructor = file.getClasses()[0].getConstructors()[0];
      List<String> expected = List.of("int[]", "int[][]");
      assertEquals(expected, ContainerUtil.map(constructor.getParameterList().getParameters(), p -> p.getType().getCanonicalText()));
      assertEquals(expected,
                   ContainerUtil.map(constructor.getSignature(PsiSubstitutor.EMPTY).getParameterTypes(), t -> t.getCanonicalText()));
      assertNotNull(fileNode);
    });
  }

  @Test
  public void testCanonicalConstructorSignatureKeepsTypeAnnotations() {
    LightJavaCodeInsightTestFixture myFixture = resolveFixture.get().getFixture();
    PsiJavaFile file = (PsiJavaFile)myFixture.addFileToProject("AnnotatedRecord.java", """
      import java.lang.annotation.*;
      
      record AnnotatedRecord(@T int a, @T String... b) {}
      
      @Target(ElementType.TYPE_USE)
      @interface T {}
      """);
    ReadAction.runBlocking(() -> {
      PsiMethod constructor = file.getClasses()[0].getConstructors()[0];
      MethodSignature signature = constructor.getSignature(PsiSubstitutor.EMPTY);
      assertEquals(List.of("@T int", "java.lang.@T String[]"),
                   ContainerUtil.map(signature.getParameterTypes(), t -> t.getCanonicalText(true)));
      assertSame(constructor, ((MethodSignatureBackedByPsiMethod)signature).getMethod());
    });
  }

  @Test
  public void testVarargsComponentWithCStyleArrayFromStubs() {
    LightJavaCodeInsightTestFixture myFixture = resolveFixture.get().getFixture();
    PsiJavaFile file = (PsiJavaFile)myFixture.addFileToProject("VarargsArrayRecord.java", "record VarargsArrayRecord(int... a[]) {}");
    List<String> fromStubs = ReadAction.computeBlocking(() -> {
      assertFalse(((PsiFileEx)file).isContentsLoaded());
      List<String> members = describeMembers(file.getClasses()[0]);
      assertFalse(((PsiFileEx)file).isContentsLoaded());
      return members;
    });
    assertThat(fromStubs).containsExactlyInAnyOrder(
      "method int[][] a() varargs=false",
      "method VarargsArrayRecord([] int[]... a) varargs=true",
      "field int[][] a");
    ReadAction.runBlocking(() -> {
      PsiMethod constructor = file.getClasses()[0].getConstructors()[0];
      assertEquals(List.of("int[][]"),
                   ContainerUtil.map(constructor.getSignature(PsiSubstitutor.EMPTY).getParameterTypes(), t -> t.getCanonicalText()));
    });
  }

  private static List<String> describeMembers(PsiClass aClass) {
    List<String> result = new ArrayList<>();
    for (PsiMethod method : aClass.getMethods()) {
      PsiTypeElement returnTypeElement = method.getReturnTypeElement();
      String parameters = StringUtil.join(method.getParameterList().getParameters(), p ->
        ContainerUtil.map(p.getAnnotations(), PsiAnnotation::getQualifiedName) + " " + p.getType().getCanonicalText(true) + " " + p.getName(),
        ", ");
      result.add("method " + (returnTypeElement == null ? "" : returnTypeElement.getType().getCanonicalText(true) + " ") +
                 method.getName() + "(" + parameters + ") varargs=" + method.isVarArgs());
    }
    for (PsiField field : aClass.getFields()) {
      // LightRecordField.getType() reads the record component, and the type element belongs to the generated field
      PsiTypeElement typeElement = field.getTypeElement();
      result.add("field " + (typeElement == null ? "" : typeElement.getType().getCanonicalText(true) + " ") + field.getName());
    }
    return result;
  }

  private static void assertNavigatesToFirstRecordComponent(PsiClass record, PsiElement target) {
    PsiRecordComponent[] components = record.getRecordComponents();
    assertThat(components).hasSize(1);
    assertEquals(target.getTextOffset(), components[0].getTextOffset());
  }

  @Test
  public void testExistingMethod() {
    PsiElement target = resolve();
    ReadAction.runBlocking(() -> {
      assertTrue(target instanceof PsiMethod);
      assertFalse(target instanceof LightRecordMethod);
      PsiClass aClass = ((PsiMethod)target).getContainingClass();
      PsiMethod[] methods = aClass.getMethods();
      assertEquals(3, methods.length);
    });
  }

  @Test
  public void testMethodsDumbMode() {
    LightJavaCodeInsightTestFixture myFixture = resolveFixture.get().getFixture();
    DumbModeTestUtils.runInDumbModeSynchronously(myFixture.getProject(), () -> {
      myFixture.configureByText("CustomAnnotation.java", """
        package org.example.a;
        
        public interface @CustomAnnotation {
        }
        
        """);
      PsiJavaFile file = (PsiJavaFile)myFixture.configureByText("DumbRecord.java",
            """
              package org.example.b;
              
              import org.example.a.CustomAnnotation;
              import java.util.List;
              
              public record DumbRecord(String a, String b, @CustomAnnotation List<@CustomAnnotation String> c) {}
              """);
      ReadAction.runBlocking(() -> {
        PsiClass psiClass = file.getClasses()[0];
        //3 fields + 1 canonical constructor
        PsiMethod[] methods = psiClass.getMethods();
        assertEquals(4, methods.length);
        for (PsiMethod method : methods) {
          if (!method.isConstructor()) {
            assertNotNull(method.getReturnType());
          }
          else {
            for (PsiParameter parameter : method.getParameterList().getParameters()) {
              assertNotNull(parameter.getType());
            }
          }
        }
      });
    });
  }

  @Test
  public void testMethodsDumbModeWithExplicitConstructor() {
    LightJavaCodeInsightTestFixture myFixture = resolveFixture.get().getFixture();
    DumbModeTestUtils.runInDumbModeSynchronously(myFixture.getProject(), () -> {
      String text = """
        import java.util.List;
        
        record R2(List<String> part1, String part2) implements Runnable {
          R1(List<String> part1, String part2) {
            this(part1.toString().trim(), part2);
          }
        }
        """;
      PsiJavaFile file = (PsiJavaFile)myFixture.configureByText("DumbRecord.java", text);
      ReadAction.runBlocking(() -> {
        PsiClass psiClass = file.getClasses()[0];
        PsiMethod[] methods = psiClass.getMethods();
        //1 constructor + 2 component methods
        assertEquals(3, methods.length);
      });
    });
  }
}
