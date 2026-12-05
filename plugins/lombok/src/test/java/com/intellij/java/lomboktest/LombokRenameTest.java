// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.java.lomboktest;

import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiMethod;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.rename.ModPlanRenameOptions;
import com.intellij.refactoring.modplan.rename.impl.ModPlanRenameFlow;
import com.intellij.refactoring.rename.inplace.MemberInplaceRenameHandler;
import com.intellij.refactoring.rename.naming.AutomaticGetterSetterRenamerFactory;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.ModPlanRenameTestSupport;
import com.intellij.testFramework.fixtures.CodeInsightTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import de.plushnikov.intellij.plugin.LombokTestUtil;
import org.intellij.lang.annotations.Language;
import org.junit.jupiter.api.Test;

import java.util.function.Consumer;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class LombokRenameTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(LombokTestUtil.LOMBOK_JAVA21_DESCRIPTOR);
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);
  private static final @Language("JAVA") String BUILDER_WITH_PREFIX = """
    import lombok.Builder;
    import lombok.Data;
    import lombok.Singular;

    import java.util.List;

     @Data
     @Builder(setterPrefix = "with")
     public class App {

         private String firmPartyGfcId<caret>;

         @Singular
         private List<String> someStrValues;

         public static App doSomething() {
             return App.builder()
                     .withFirmPartyGfcId("firm_party_gfcid")
                     .withSomeStrValue("someValue")
                     .withSomeStrValues(List.of("xyz"))
                     .clearSomeStrValues()
                     .build();
         }
     }""";

  private static final @Language("JAVA") String BUILDER_WITHOUT_PREFIX = """
    import lombok.Builder;
    import lombok.Data;
    import lombok.Singular;

    import java.util.List;

     @Data
     @Builder
     public class App {

         private String firmPartyGfcId<caret>;

         @Singular
         private List<String> someStrValues;

         public static App doSomething() {
             return App.builder()
                     .firmPartyGfcId("firm_party_gfcid")
                     .someStrValue("someValue")
                     .someStrValues(List.of("xyz"))
                     .clearSomeStrValues()
                     .build();
         }
     }""";

  @Test
  public void testLombokRenameFieldInBuilderWithPrefix() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();

    myFixture.configureByText(JavaFileType.INSTANCE, BUILDER_WITH_PREFIX);

    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.renameElementAtCaret("firmPartyGfcId_NewName");

      final PsiClass appBuilderClass = myFixture.findClass("App.AppBuilder");
      assertEquals(1, appBuilderClass.findMethodsByName("withFirmPartyGfcId_NewName", false).length);

      final PsiMethod doSomethingMethod = appBuilderClass.getContainingClass().findMethodsByName("doSomething", false)[0];
      assertTrue(doSomethingMethod.getBody().getText().contains("withFirmPartyGfcId_NewName(\"firm_party_gfcid\")"));
    });
  }

  @Test
  public void testLombokRenameFieldInBuilderWithPrefixOnModPlan() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();

    myFixture.configureByText(JavaFileType.INSTANCE, BUILDER_WITH_PREFIX);

    EdtTestUtil.runInEdtAndWait(() -> {
      ModPlanRenameTestSupport.renameOnModPlan(myFixture.getProject(), myFixture.getElementAtCaret(), "firmPartyGfcId_NewName",
                                               ModPlanOptionValues.EMPTY);

      final PsiClass appBuilderClass = myFixture.findClass("App.AppBuilder");
      assertEquals(1, appBuilderClass.findMethodsByName("withFirmPartyGfcId_NewName", false).length);

      final PsiMethod doSomethingMethod = appBuilderClass.getContainingClass().findMethodsByName("doSomething", false)[0];
      assertTrue(doSomethingMethod.getBody().getText().contains("withFirmPartyGfcId_NewName(\"firm_party_gfcid\")"));
    });
  }

  @Test
  public void testLombokRenameFieldRenamesGetterCallInOtherClass() {
    LightJavaCodeInsightTestFixture myFixture = configureGetterCaller();

    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.renameElementAtCaret("title");

      assertGetterCallRenamed(myFixture);
    });
  }

  @Test
  public void testLombokRenameFieldRenamesGetterCallInOtherClassOnModPlan() {
    LightJavaCodeInsightTestFixture myFixture = configureGetterCaller();

    EdtTestUtil.runInEdtAndWait(() -> {
      ModPlanRenameTestSupport.renameOnModPlan(myFixture.getProject(), myFixture.getElementAtCaret(), "title", ModPlanOptionValues.EMPTY);

      assertGetterCallRenamed(myFixture);
    });
  }

  @Test
  public void testLombokRenameGetterRenamesFieldOnModPlan() {
    LightJavaCodeInsightTestFixture myFixture = configureGetterCaller();

    EdtTestUtil.runInEdtAndWait(() -> {
      PsiMethod getter = myFixture.findClass("Person").findMethodsByName("getName", false)[0];
      ModPlanRenameTestSupport.renameOnModPlan(myFixture.getProject(), getter, "title", ModPlanOptionValues.EMPTY);

      assertGetterCallRenamed(myFixture);
    });
  }

  @Test
  public void testLombokInplaceRenameFieldRenamesGetterCallInOtherClass() {
    inplaceRenameField(false);
  }

  @Test
  public void testLombokInplaceRenameFieldRenamesGetterCallInOtherClassOnModPlan() {
    inplaceRenameField(true);
  }

  private void inplaceRenameField(boolean onModPlan) {
    LightJavaCodeInsightTestFixture myFixture = configureGetterCaller();
    Disposable disposable = Disposer.newDisposable();
    try {
      Registry.get("refactoring.rename.modPlan").setValue(onModPlan, disposable);
      if (onModPlan) {
        ModPlanRenameFlow.INSTANCE.failOnLegacyInTests(disposable);
      }
      EdtTestUtil.runInEdtAndWait(() -> {
        CodeInsightTestUtil.doInlineRename(new MemberInplaceRenameHandler(), "title", myFixture);

        assertGetterCallRenamed(myFixture);
      });
    }
    finally {
      Disposer.dispose(disposable);
    }
  }

  private LightJavaCodeInsightTestFixture configureGetterCaller() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("""
      public class Caller {
        String read(Person person) {
          return person.getName();
        }
      }""");
    myFixture.configureByText(JavaFileType.INSTANCE, """
      import lombok.Getter;
      import lombok.Setter;

      @Getter
      @Setter
      public class Person {
        private String na<caret>me;
      }""");
    return myFixture;
  }

  private static void assertGetterCallRenamed(LightJavaCodeInsightTestFixture myFixture) {
    assertEquals(1, myFixture.findClass("Person").findMethodsByName("getTitle", false).length);
    assertTrue(myFixture.findClass("Caller").getText().contains("person.getTitle()"));
  }

  @Test
  public void testLombokRenameFieldWithSetterAndHandWrittenGetter() {
    renameFieldWithSetterAndHandWrittenGetter(myFixture -> myFixture.renameElementAtCaret("some"));
  }

  @Test
  public void testLombokRenameFieldWithSetterAndHandWrittenGetterOnModPlan() {
    renameFieldWithSetterAndHandWrittenGetter(myFixture -> ModPlanRenameTestSupport.renameOnModPlan(
      myFixture.getProject(), myFixture.getElementAtCaret(), "some",
      ModPlanRenameTestSupport.withRenamersOf(AutomaticGetterSetterRenamerFactory.class)));
  }

  @Test
  public void testLombokRenameFieldWithLombokAccessorsOnly() {
    renameFieldWithLombokAccessorsOnly(myFixture -> myFixture.renameElementAtCaret("some"));
  }

  @Test
  public void testLombokRenameFieldWithLombokAccessorsOnlyOnModPlan() {
    renameFieldWithLombokAccessorsOnly(myFixture -> ModPlanRenameTestSupport.renameOnModPlan(
      myFixture.getProject(), myFixture.getElementAtCaret(), "some",
      ModPlanRenameTestSupport.withRenamersOf(AutomaticGetterSetterRenamerFactory.class)));
  }

  private void renameFieldWithLombokAccessorsOnly(Consumer<LightJavaCodeInsightTestFixture> rename) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("""
      public class Caller {
        String use(Item item) {
          item.setLabel("x");
          return item.getLabel();
        }
      }""");
    myFixture.configureByText(JavaFileType.INSTANCE, """
      import lombok.Getter;
      import lombok.Setter;

      @Getter
      @Setter
      public class Item {
        private String la<caret>bel;
      }""");

    EdtTestUtil.runInEdtAndWait(() -> {
      rename.accept(myFixture);

      assertEquals("""
                     public class Caller {
                       String use(Item item) {
                         item.setSome("x");
                         return item.getSome();
                       }
                     }""", myFixture.findClass("Caller").getContainingFile().getText());
      assertEquals("""
                     import lombok.Getter;
                     import lombok.Setter;

                     @Getter
                     @Setter
                     public class Item {
                       private String some;
                     }""", myFixture.getFile().getText());
    });
  }

  /** The Lombok setter has no text offset, so it has no key: the question of the related renames does not show it. */
  @Test
  public void testLombokSetterHasNoKeyOfRelatedRename() {
    LightJavaCodeInsightTestFixture myFixture = configureSetterAndHandWrittenGetter();
    String renamerId = ModPlanRenameTestSupport.renamerIdOf(AutomaticGetterSetterRenamerFactory.class);

    String relatedRename = ReadAction.computeBlocking(() -> {
      PsiMethod setter = myFixture.findClass("Item").findMethodsByName("setLabel", false)[0];
      return ModPlanRenameOptions.formatRelatedRename(renamerId, setter, "setSome");
    });

    assertNull(relatedRename);
  }

  private void renameFieldWithSetterAndHandWrittenGetter(Consumer<LightJavaCodeInsightTestFixture> rename) {
    LightJavaCodeInsightTestFixture myFixture = configureSetterAndHandWrittenGetter();

    EdtTestUtil.runInEdtAndWait(() -> {
      rename.accept(myFixture);

      assertEquals("""
                     public class Caller {
                       String use(Item item) {
                         item.setSome("x");
                         return item.getSome();
                       }
                     }""", myFixture.findClass("Caller").getContainingFile().getText());
      assertEquals("""
                     import lombok.Setter;

                     @Setter
                     public class Item {
                       private String some;

                       public String getSome() {
                         return some;
                       }
                     }""", myFixture.getFile().getText());
    });
  }

  private LightJavaCodeInsightTestFixture configureSetterAndHandWrittenGetter() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("""
      public class Caller {
        String use(Item item) {
          item.setLabel("x");
          return item.getLabel();
        }
      }""");
    myFixture.configureByText(JavaFileType.INSTANCE, """
      import lombok.Setter;

      @Setter
      public class Item {
        private String la<caret>bel;

        public String getLabel() {
          return label;
        }
      }""");
    return myFixture;
  }

  @Test
  public void testLombokRenameFieldWithWitherRenamesGetterCall() {
    renameFieldWithWither(myFixture -> myFixture.renameElementAtCaret("title"));
  }

  @Test
  public void testLombokRenameFieldWithWitherRenamesGetterCallOnModPlan() {
    renameFieldWithWither(myFixture -> ModPlanRenameTestSupport.renameOnModPlan(myFixture.getProject(), myFixture.getElementAtCaret(),
                                                                                "title", ModPlanOptionValues.EMPTY));
  }

  private void renameFieldWithWither(Consumer<LightJavaCodeInsightTestFixture> rename) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("""
      public class Caller {
        String read(Employee e) {
          Employee renamed = e.withName("Rob");
          return renamed.getName();
        }
      }""");
    myFixture.configureByText(JavaFileType.INSTANCE, """
      import lombok.AllArgsConstructor;
      import lombok.Getter;
      import lombok.With;

      @Getter
      @With
      @AllArgsConstructor
      public class Employee {
        private final String na<caret>me;
        private final int level;
      }""");

    EdtTestUtil.runInEdtAndWait(() -> {
      rename.accept(myFixture);

      assertEquals("""
                     public class Caller {
                       String read(Employee e) {
                         Employee renamed = e.withTitle("Rob");
                         return renamed.getTitle();
                       }
                     }""", myFixture.findClass("Caller").getContainingFile().getText());
      assertEquals("""
                     import lombok.AllArgsConstructor;
                     import lombok.Getter;
                     import lombok.With;

                     @Getter
                     @With
                     @AllArgsConstructor
                     public class Employee {
                       private final String title;
                       private final int level;
                     }""", myFixture.getFile().getText());
    });
  }

  @Test
  public void testLombokRenameFieldInBuilderWithoutPrefix() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();

    myFixture.configureByText(JavaFileType.INSTANCE, BUILDER_WITHOUT_PREFIX);

    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.renameElementAtCaret("firmPartyGfcId_NewName");

      final PsiClass appBuilderClass = myFixture.findClass("App.AppBuilder");
      assertEquals(1, appBuilderClass.findMethodsByName("firmPartyGfcId_NewName", false).length);

      final PsiMethod doSomethingMethod = appBuilderClass.getContainingClass().findMethodsByName("doSomething", false)[0];
      assertTrue(doSomethingMethod.getBody().getText().contains("firmPartyGfcId_NewName(\"firm_party_gfcid\")"));
    });
  }

  @Test
  public void testLombokRenameFieldInBuilderWithoutPrefixOnModPlan() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();

    myFixture.configureByText(JavaFileType.INSTANCE, BUILDER_WITHOUT_PREFIX);

    EdtTestUtil.runInEdtAndWait(() -> {
      ModPlanRenameTestSupport.renameOnModPlan(myFixture.getProject(), myFixture.getElementAtCaret(), "firmPartyGfcId_NewName",
                                               ModPlanOptionValues.EMPTY);

      final PsiClass appBuilderClass = myFixture.findClass("App.AppBuilder");
      assertEquals(1, appBuilderClass.findMethodsByName("firmPartyGfcId_NewName", false).length);

      final PsiMethod doSomethingMethod = appBuilderClass.getContainingClass().findMethodsByName("doSomething", false)[0];
      assertTrue(doSomethingMethod.getBody().getText().contains("firmPartyGfcId_NewName(\"firm_party_gfcid\")"));
    });
  }
}
