// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.generate;

import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.impl.light.LightField;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.java.generate.GenerationUtil;
import org.jetbrains.java.generate.element.ElementFactory;
import org.jetbrains.java.generate.element.FieldElement;
import org.jetbrains.java.generate.exception.GenerateCodeException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaTestDescriptor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * A field element computes the properties that need the resolve of the type on the first read.
 * The values are the values of the type, and a value that a caller sets before the first read stays.
 */
@TestApplication
public class FieldElementPropertiesTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(lightJavaTestDescriptor());
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture =
    lightJavaCodeInsightFixture(projectFixture, "/java/java-tests/testData");

  private int myClassCount;

  @Test
  public void testPropertiesOfTheType() {
    EdtTestUtil.runInEdtAndWait(() -> {
      FieldElement text = element("text");
      assertTrue(text.isString());
      assertTrue(text.isObject());
      assertFalse(text.isCollection());
      assertFalse(text.isNumeric());
      assertFalse(text.isEnum());

      FieldElement list = element("list");
      assertTrue(list.isCollection());
      assertTrue(list.isList());
      assertFalse(list.isSet());
      assertFalse(list.isMap());
      assertFalse(list.isString());

      FieldElement map = element("map");
      assertTrue(map.isMap());
      assertFalse(map.isCollection());

      FieldElement count = element("count");
      assertTrue(count.isNumeric());
      assertTrue(count.isPrimitive());
      assertFalse(count.isObject());

      FieldElement boxed = element("boxed");
      assertTrue(boxed.isNumeric());
      assertTrue(boxed.isObject());

      FieldElement kind = element("kind");
      assertTrue(kind.isEnum());
      assertTrue(kind.toString().contains("isEnum=true"));

      assertTrue(element("list").toString().contains("isCollection=true"));
    });
  }

  @Test
  public void testValueSetBeforeTheFirstRead() {
    EdtTestUtil.runInEdtAndWait(() -> {
      FieldElement text = element("text");
      text.setString(false);
      assertFalse(text.isString());
      assertTrue(text.isObject());

      FieldElement other = element("text");
      other.setObject(false);
      assertFalse(other.isObject());
      assertTrue(other.isString());

      FieldElement kind = element("kind");
      kind.setEnum(false);
      assertFalse(kind.isEnum());
    });
  }

  /**
   * An element of the public factory describes the field of the factory call.
   * A later change of the field does not change a part of its properties.
   */
  @Test
  public void testElementOfPublicFactoryKeepsTheTypeOfTheFactoryCall() {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiField field = field("count");
      FieldElement element = ElementFactory.newFieldElement(field, false);
      WriteCommandAction.runWriteCommandAction(codeInsightFixture.get().getProject(), () -> {
        PsiTypeElement kind = JavaPsiFacade.getElementFactory(codeInsightFixture.get().getProject()).createTypeElementFromText("Kind", field);
        Objects.requireNonNull(field.getTypeElement()).replace(kind);
      });
      assertEquals("Kind", field.getType().getPresentableText());

      assertTrue(element.isPrimitive());
      assertTrue(element.isNumeric());
      assertFalse(element.isObject());
      assertFalse(element.isEnum());
    });
  }

  /** The elements of a template step compute the properties that need the resolve of the type on the first read of the template. */
  @Test
  public void testTemplateStepGivesThePropertiesOfTheType() {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiField list = field("list");
      assertEquals("list true false", generate(list, "$field.name $field.collection $field.enum"));
      PsiField kind = field("kind");
      assertEquals("true false kind", generate(kind, "$field.enum $field.collection $members.get(0).name"));
    });
  }

  /**
   * A template can put an element into an object of the caller, and the caller can read it after a change of the field.
   * Such an element describes the field of the template step.
   */
  @Test
  public void testElementThatTemplateSavesInCallerObjectKeepsTheTypeOfTheTemplateStep() {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiField field = field("count");
      // The template adds the element to the list through Velocity, which the inspection does not see.
      //noinspection MismatchedQueryAndUpdateOfCollection
      List<Object> saved = new ArrayList<>();
      String text = GenerationUtil.velocityGenerateCode(field.getContainingClass(), List.of(field), List.of(), new HashMap<>(),
                                                        Map.of("saved", saved), "#set($ignored = $saved.add($field))$field.name",
                                                        0, false, false);
      assertEquals("count", text);
      assertEquals(1, saved.size());
      FieldElement element = (FieldElement)saved.get(0);
      WriteCommandAction.runWriteCommandAction(codeInsightFixture.get().getProject(), () -> {
        PsiTypeElement kind = JavaPsiFacade.getElementFactory(codeInsightFixture.get().getProject()).createTypeElementFromText("Kind", field);
        Objects.requireNonNull(field.getTypeElement()).replace(kind);
      });
      assertEquals("Kind", field.getType().getPresentableText());

      assertTrue(element.isPrimitive());
      assertTrue(element.isNumeric());
      assertFalse(element.isObject());
      assertFalse(element.isEnum());
    });
  }

  /**
   * A public template step resolves the type of a field at once, also without an object of the caller.
   * A template can put the element into an object of the project, and that object can read it after a change of the field.
   * Only the step of a getter or a setter template waits for the first read of a property that needs the type.
   */
  @Test
  public void testOnlyAccessorTemplateStepResolvesTheTypeOnDemand() {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiField kind = field("kind");
      PsiClass aClass = Objects.requireNonNull(kind.getContainingClass());
      AtomicInteger typeReads = new AtomicInteger();
      PsiField counting = new LightField(PsiManager.getInstance(codeInsightFixture.get().getProject()), kind, aClass) {
        @Override
        public @NotNull PsiType getType() {
          typeReads.incrementAndGet();
          return super.getType();
        }
      };

      assertEquals("kind", GenerationUtil.velocityGenerateAccessorCode(aClass, counting, "$field.name"));
      int readsOnDemand = typeReads.getAndSet(0);
      assertEquals("true", GenerationUtil.velocityGenerateAccessorCode(aClass, counting, "$field.enum"));
      typeReads.set(0);

      // The template reads no property that needs the type. The elements of a public step read the type for these properties.
      assertEquals("kind", GenerationUtil.velocityGenerateCode(aClass, List.of(counting), new HashMap<>(), "$field.name", 0, false));
      int readsAtOnce = typeReads.getAndSet(0);
      assertTrue(readsAtOnce > readsOnDemand, readsAtOnce + " > " + readsOnDemand);
      assertEquals("kind", GenerationUtil.velocityGenerateCode(aClass, List.of(counting), List.of(), new HashMap<>(), new HashMap<>(),
                                                               "$field.name", 0, false, false));
      assertEquals(readsAtOnce, typeReads.get());
    });
  }

  private static String generate(PsiField field, String template) {
    return GenerationUtil.velocityGenerateCode(field.getContainingClass(), List.of(field), List.of(), new HashMap<>(), new HashMap<>(),
                                               template, 0, false, false);
  }

  /**
   * Velocity reads a property through reflection and wraps an exception of the getter.
   * A cancellation in a property read must leave the template step as a cancellation, not as a template error.
   */
  @Test
  public void testCancellationInPropertyReadOfTemplate() {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiField field = field("list");
      ProgressIndicator indicator = new EmptyProgressIndicator();
      // The bean cancels the indicator and checks it, as the resolve of a type does.
      Map<String, Object> context = Map.of("canceling", new CancelingBean(indicator));
      try {
        ProgressManager.getInstance().runProcess(
          () -> GenerationUtil.velocityGenerateCode(field.getContainingClass(), List.of(field), List.of(), new HashMap<>(), context,
                                                    "$canceling.value", 0, false, false),
          indicator);
        fail("The template step must throw the cancellation");
      }
      catch (ProcessCanceledException expected) {
        assertTrue(indicator.isCanceled());
      }
    });
  }

  /** A cancellation stays a cancellation also under more wrappers than a fixed limit of the cause walk can have. */
  @Test
  public void testCancellationUnderManyWrappersInPropertyReadOfTemplate() {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiField field = field("list");
      Map<String, Object> context = Map.of("deep", new DeeplyWrappedCancellationBean());
      try {
        GenerationUtil.velocityGenerateCode(field.getContainingClass(), List.of(field), List.of(), new HashMap<>(), context,
                                            "$deep.value", 0, false, false);
        fail("The template step must throw the cancellation");
      }
      catch (ProcessCanceledException expected) {
        assertNotNull(expected.getCause());
      }
    });
  }

  /** An error of a template that is not a cancellation stays a template error. */
  @Test
  public void testErrorInPropertyReadOfTemplate() {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiField field = field("list");
      Map<String, Object> context = Map.of("broken", new BrokenBean());
      try {
        GenerationUtil.velocityGenerateCode(field.getContainingClass(), List.of(field), List.of(), new HashMap<>(), context,
                                            "$broken.value", 0, false, false);
        fail("The template step must throw the template error");
      }
      catch (GenerateCodeException expected) {
        assertNotNull(expected.getCause());
      }
    });
  }

  public static final class CancelingBean {
    private final ProgressIndicator myIndicator;

    CancelingBean(ProgressIndicator indicator) {
      myIndicator = indicator;
    }

    public String getValue() {
      myIndicator.cancel();
      ProgressManager.checkCanceled();
      return "";
    }
  }

  public static final class BrokenBean {
    public String getValue() {
      throw new IllegalStateException("broken");
    }
  }

  public static final class DeeplyWrappedCancellationBean {
    public String getValue() {
      RuntimeException e = new ProcessCanceledException(new RuntimeException("deep"));
      for (int i = 0; i < 30; i++) {
        e = new IllegalStateException(e);
      }
      throw e;
    }
  }

  private FieldElement element(String fieldName) {
    return ElementFactory.newFieldElement(field(fieldName), false);
  }

  private PsiField field(String fieldName) {
    PsiClass aClass = codeInsightFixture.get().addClass("""
      import java.util.List;
      import java.util.Map;

      class Sample%d {
        String text;
        List<String> list;
        Map<String, String> map;
        int count;
        Integer boxed;
        Kind kind;

        enum Kind { ONE }
      }
      """.formatted(myClassCount++));
    return Objects.requireNonNull(aClass.findFieldByName(fieldName, false));
  }
}
