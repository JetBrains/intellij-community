// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInsight.completion.modcompletion;

import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.completion.LightModCompletionServiceImpl;
import com.intellij.codeInsight.generation.GetterTemplatesManager;
import com.intellij.codeInsight.generation.SetterTemplatesManager;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcompletion.CommonCompletionItem;
import com.intellij.java.completion.modcommand.JavaTypeCompletionItem;
import com.intellij.modcompletion.ModCompletionItem;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.MarkupText;
import com.intellij.platform.testFramework.junit5.codeInsight.indexing.IndexingModeTemplate;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.impl.light.LightClass;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.NeedsIndex;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.java.generate.template.TemplateResource;
import org.jetbrains.java.generate.template.TemplatesManager;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@IndexingModeTemplate
public final class LightModCompletionTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @Test
  public void testCompletion() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByText("Test.java", """
        public class Test {
          void test() {
            swi<caret>
          }
        }
        """);
      List<ModCompletionItem> result = new ArrayList<>();
      int offset = myFixture.getEditor().getCaretModel().getOffset();
      LightModCompletionServiceImpl.getItems(
        myFixture.getFile(), offset, 1, CompletionType.BASIC, result::add);
      assertThat(result).isNotEmpty();
      ModCompletionItem first = result.getFirst();
      assertEquals("switch", first.mainLookupString());
      ActionContext context = ActionContext.from(myFixture.getEditor(), myFixture.getFile())
        .withSelection(TextRange.create(offset - 3, offset));
      ModCommand command = first.perform(context, ModCompletionItem.DEFAULT_INSERTION_CONTEXT);
      CommandProcessor.getInstance().executeCommand(
        myFixture.getProject(), () -> {
          WriteAction.run(() -> myFixture.getFile().getFileDocument().deleteString(offset - 3, offset));
          ModCommandExecutor.getInstance().executeInteractively(context, command, myFixture.getEditor());
        }, 
        "Test", null);
      myFixture.checkResult("""
                              public class Test {
                                void test() {
                                  switch (<caret>)
                                }
                              }
                              """);
    });
  }

  @Test
  public void testCommonItemWithoutUpdateMatchesPsiUpdate() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByText("Test.java", """
        public class Test {
          void test() {
            int x = fo<caret>oBar;
          }
        }
        """);
      int offset = myFixture.getEditor().getCaretModel().getOffset();
      ActionContext context = ActionContext.from(myFixture.getEditor(), myFixture.getFile());
      List<ActionContext> contexts = List.of(
        context,
        context.withOffset(offset - 2).withSelection(TextRange.create(offset - 2, offset)));
      List<ModCompletionItem.InsertionContext> insertionContexts = List.of(
        ModCompletionItem.DEFAULT_INSERTION_CONTEXT,
        new ModCompletionItem.InsertionContext(ModCompletionItem.InsertionMode.INSERT, '('),
        new ModCompletionItem.InsertionContext(ModCompletionItem.InsertionMode.OVERWRITE, '	'),
        new ModCompletionItem.InsertionContext(ModCompletionItem.InsertionMode.OVERWRITE, ';'));
      CommonCompletionItem fastItem = new CommonCompletionItem("foo");
      // A no-op updater makes the item use ModCommand.psiUpdate
      CommonCompletionItem psiUpdateItem = fastItem.withAdditionalUpdater((start, updater) -> { });
      for (ActionContext actionContext : contexts) {
        for (ModCompletionItem.InsertionContext insertionContext : insertionContexts) {
          ModCommand expected = psiUpdateItem.perform(actionContext, insertionContext);
          ModCommand actual = fastItem.perform(actionContext, insertionContext);
          assertEquals(expected, actual, () -> actionContext + "; " + insertionContext);
        }
      }
    });
  }

  @Test
  @NeedsIndex.SmartMode(reason = "Superclass search in ModCommand")
  public void testVariableInsertedBeforeIdentifierUsesPsiUpdate() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> IdeaTestUtil.withLevel(myFixture.getModule(), LanguageLevel.JDK_1_7, () -> {
      // The insertion of 'x' before 'yz' gives a reference to the local variable 'xyz'.
      // The update makes 'xyz' final, so the simple insertion is not possible.
      completeVariable(myFixture, "x", """
        public class Test {
          int x;
          void test() {
            int xyz = 1;
            new Runnable() {
              public void run() {
                System.out.println(x<caret>yz);
              }
            };
          }
        }
        """, """
        public class Test {
          int x;
          void test() {
            final int xyz = 1;
            new Runnable() {
              public void run() {
                System.out.println(x<caret>yz);
              }
            };
          }
        }
        """);
    }));
  }

  @Test
  public void testLocalVariableInsertedBeforeParenthesis() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> completeVariable(myFixture, "xyz", """
      public class Test {
        void test() {
          int xyz = 1;
          System.out.println(x<caret>);
        }
      }
      """, """
      public class Test {
        void test() {
          int xyz = 1;
          System.out.println(xyz<caret>);
        }
      }
      """));
  }

  @Test
  public void testFieldInsertedAtLineEnd() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> completeVariable(myFixture, "value", """
      public class Test {
        int value;
        void test() {
          int y = va<caret>
        }
      }
      """, """
      public class Test {
        int value;
        void test() {
          int y = value<caret>
        }
      }
      """));
  }

  /**
   * Completes the variable at the caret in the insert mode, and checks the result.
   * The prefix before the caret is deleted before the command is executed.
   */
  private static void completeVariable(LightJavaCodeInsightTestFixture myFixture, String name, String before, String after) {
    myFixture.configureByText("Test.java", before);
    int offset = myFixture.getEditor().getCaretModel().getOffset();
    int start = LightModCompletionServiceImpl.computePrefixStart(myFixture.getFile(), offset);
    List<ModCompletionItem> result = new ArrayList<>();
    LightModCompletionServiceImpl.getItems(myFixture.getFile(), offset, 1, CompletionType.BASIC, result::add);
    ModCompletionItem item = ContainerUtil.find(result, i -> i.mainLookupString().equals(name));
    assertNotNull(item, () -> name + " is not found in " + ContainerUtil.map(result, ModCompletionItem::mainLookupString));
    ActionContext context = ActionContext.from(myFixture.getEditor(), myFixture.getFile())
      .withSelection(TextRange.create(start, offset));
    ModCommand command = item.perform(context, ModCompletionItem.DEFAULT_INSERTION_CONTEXT);
    CommandProcessor.getInstance().executeCommand(
      myFixture.getProject(), () -> {
        WriteAction.run(() -> myFixture.getFile().getFileDocument().deleteString(start, offset));
        ModCommandExecutor.getInstance().executeInteractively(context, command, myFixture.getEditor());
      },
      "Test", null);
    myFixture.checkResult(after);
  }

  @Test
  @NeedsIndex.Full(reason = "The import resolves p.Foo, a project class")
  public void testStaticImportOrder() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.addClass("""
        package p;
        public class Foo {
          public static void zeta() {}
          public static void beta() {}
          public static int ALPHA;
        }
        """);
      myFixture.configureByText("Test.java", """
        import static p.Foo.<caret>
        public class Test {}
        """);
      List<ModCompletionItem> result = new ArrayList<>();
      LightModCompletionServiceImpl.getItems(
        myFixture.getFile(), myFixture.getEditor().getCaretModel().getOffset(), 1, CompletionType.BASIC, result::add);
      assertEquals(List.of("*", "beta", "zeta", "ALPHA"), ContainerUtil.map(result, ModCompletionItem::mainLookupString));
    });
  }

  /**
   * The getter and setter items of the fields whose prototype matches the prefix. The provider completes only these prototypes.
   * For each other field, it checks in tests that the draft has the signature of the complete prototype.
   */
  @Test
  @NeedsIndex.ForStandardLibrary(reason = "The prototypes resolve the JDK types of the fields")
  public void testGetterSetterItems() {
    EdtTestUtil.runInEdtAndWait(() -> {
      assertEquals(List.of("public String getName"), generatedMethods("getNa"));
      assertEquals(List.of("public boolean isReady"), generatedMethods("isR"));
      assertEquals(List.of("public void setCount", "public void setName", "public void setReady", "public void setTags",
                           "public void setValues"),
                   generatedMethods("set"));
      assertEquals(List.of("public List<String> getTags", "public void setTags"), generatedMethods("tags"));
      assertEquals(List.of(), generatedMethods("getId"));
      assertEquals(List.of("public String getValues"), generatedMethods("getVal"));
    });
  }

  /**
   * A setter template can put the array brackets after the parameter name. The complete prototype keeps these brackets
   * and gets the type of the field too, so its parameter type is {@code String[][]}.
   * A draft that the prefix drops must not hide the method of the superclass with the parameter type {@code String[]}.
   */
  @Test
  @NeedsIndex.ForStandardLibrary(reason = "The prototypes resolve the JDK types of the fields")
  public void testSetterTemplateWithBracketsAfterParameterName() {
    withTemplate(SetterTemplatesManager.getInstance(), "public void setValues(String values[]) { this.values = values; }", () -> {
      // The prefix `in` drops the setter draft. It matches the method of the superclass and the `String[]` of the getter.
      assertEquals(List.of("public int setValues", "public String[] getValues"), inheritedAndGeneratedMethods("in"));
      assertEquals(List.of("public void setValues"), inheritedAndGeneratedMethods("vo"));
    });
  }

  /** A getter template can put the array brackets after the parameter list. The lookup string of the draft has the complete return type. */
  @Test
  @NeedsIndex.ForStandardLibrary(reason = "The prototypes resolve the JDK types of the fields")
  public void testGetterTemplateWithBracketsAfterParameterList() {
    withTemplate(GetterTemplatesManager.getInstance(), "public String[] getValues()[] { return null; }", () -> {
      // The prefix drops the draft of the getter. The check of the provider in tests compares its lookup string with the prototype.
      assertEquals(List.of("public void setValues"), inheritedAndGeneratedMethods("vo"));
      assertEquals(List.of("public String[][] getValues"), inheritedAndGeneratedMethods("getVal"));
    });
  }

  private static void withTemplate(TemplatesManager manager, String text, Runnable test) {
    TemplateResource template = new TemplateResource("BracketsAfterName", text, false);
    manager.addTemplate(template);
    manager.setDefaultTemplate(template);
    try {
      EdtTestUtil.runInEdtAndWait(test::run);
    }
    finally {
      manager.getState().defaultTemplateName = null;
      manager.getState().templates.remove(template);
    }
  }

  /** The lookup strings of the items that generate or override a method named {@code *Values}, in the order of the list. */
  private List<String> inheritedAndGeneratedMethods(String prefix) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("Test.java", """
      class Base {
        public int setValues(String[] values) {
          return 0;
        }
      }

      public class Test extends Base {
        private String[] values;

        %s<caret>
      }
      """.formatted(prefix));
    List<ModCompletionItem> result = new ArrayList<>();
    LightModCompletionServiceImpl.getItems(
      myFixture.getFile(), myFixture.getEditor().getCaretModel().getOffset(), 1, CompletionType.BASIC, result::add);
    return result.stream()
      .filter(item -> item.contextObject() instanceof PsiMethod method && method.getName().endsWith("Values"))
      .map(ModCompletionItem::mainLookupString)
      .toList();
  }

  /**
   * Outside of tests, the provider drops a draft whose lookup strings do not match the prefix before it makes the item.
   * The dropped draft still takes its part of the limit of 100 items. The tests run this path in the stress mode,
   * where the provider does not finish each draft, and compare the items with the items of the unit test mode.
   */
  @Test
  @NeedsIndex.ForStandardLibrary(reason = "The prototypes resolve the JDK types of the fields")
  public void testDroppedDraftsKeepTheLimitOfItems() {
    // 50 fields give 100 items. The provider stops after the getter and the setter of the next field, `edge`.
    StringBuilder fields = new StringBuilder();
    for (int i = 0; i < 50; i++) {
      fields.append("  private int value").append(i).append(";\n");
    }
    String classText = """
      public class Test {
      %s  private int edge;
        private int beyond;

        %%s<caret>
      }
      """.formatted(fields);
    EdtTestUtil.runInEdtAndWait(() -> {
      for (String prefix : List.of("setEdge", "getEdge", "setBeyond", "getBeyond", "getValue4")) {
        List<String> expected = generatedMethods(classText, prefix);
        List<String> actual = new ArrayList<>();
        ApplicationManagerEx.runInStressTest(true, () -> actual.addAll(generatedMethods(classText, prefix)));
        assertEquals(expected, actual, prefix);
      }
      List<String> dropped = new ArrayList<>();
      ApplicationManagerEx.runInStressTest(true, () -> {
        assertEquals(List.of("public void setEdge"), generatedMethods(classText, "setEdge"));
        dropped.addAll(generatedMethods(classText, "setBeyond"));
      });
      assertEquals(List.of(), dropped, "The dropped drafts of the fields before `beyond` take the limit");
    });
  }

  /** The class has a getter of a field. The provider gives no getter item for this field, but it gives the setter item. */
  @Test
  @NeedsIndex.ForStandardLibrary(reason = "The prototypes resolve the JDK types of the fields")
  public void testExistingGetterHidesTheGetterItem() {
    String classText = """
      public class Test {
        private int id;
        private String name;

        public int getId() {
          return id;
        }

        %s<caret>
      }
      """;
    EdtTestUtil.runInEdtAndWait(() -> {
      assertExistingGetterHidesTheGetterItem(classText);
      ApplicationManagerEx.runInStressTest(true, () -> assertExistingGetterHidesTheGetterItem(classText));
    });
  }

  private void assertExistingGetterHidesTheGetterItem(String classText) {
    assertEquals(List.of(), generatedMethods(classText, "getI"));
    assertEquals(List.of("public void setId"), generatedMethods(classText, "setI"));
    assertEquals(List.of("public String getName"), generatedMethods(classText, "getN"));
  }

  /** The lookup strings of the getter and setter items at member level of a class with fields, for a prefix, in the order of the list. */
  private List<String> generatedMethods(String prefix) {
    return generatedMethods("""
      import java.util.List;

      public class Test {
        private int count;
        private String name;
        private boolean ready;
        private List<String> tags;
        private String values[];
        public static final long ID = 1;

        public long getId() {
          return ID;
        }

        %s<caret>
      }
      """, prefix);
  }

  /**
   * The lookup strings of the getter and setter items at the caret of the class, in the order of the list.
   *
   * @param classText the text of the class, with {@code %s} in place of the prefix
   */
  private List<String> generatedMethods(String classText, String prefix) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("Test.java", classText.formatted(prefix));
    List<ModCompletionItem> result = new ArrayList<>();
    LightModCompletionServiceImpl.getItems(
      myFixture.getFile(), myFixture.getEditor().getCaretModel().getOffset(), 1, CompletionType.BASIC, result::add);
    return result.stream()
      .filter(item -> item.contextObject() instanceof PsiMethod method && !method.isPhysical())
      .map(ModCompletionItem::mainLookupString)
      .toList();
  }

  /**
   * A class item looks for the deprecation of its class once. The sort of the items asks each item for its presentation
   * in each comparison, and the lookup reads annotations and the documentation comment.
   */
  @Test
  public void testClassItemLooksForDeprecationOnce() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiClass old = myFixture.addClass("""
        /** @deprecated */
        public class Old {}
        """);
      AtomicInteger lookups = new AtomicInteger();
      PsiClass counting = new LightClass(old) {
        @Override
        public boolean isDeprecated() {
          lookups.incrementAndGet();
          return super.isDeprecated();
        }
      };
      ModCompletionItem item = JavaTypeCompletionItem.create(counting);
      assertEquals(0, lookups.get(), "An item that shows no presentation does not look for the deprecation");
      for (int i = 0; i < 3; i++) {
        MarkupText.Fragment name = item.presentation().mainText().fragments().getFirst();
        assertEquals(new MarkupText.Fragment("Old", MarkupText.Kind.STRIKEOUT), name);
      }
      assertEquals(1, lookups.get());
    });
  }

  /**
   * A thread asks for the first presentation of a class item while the deprecation lookup of another thread is in progress.
   * The thread does not wait for the other lookup, because such a wait keeps the read access and cannot see a cancellation.
   */
  @Test
  public void testClassItemPresentationDoesNotWaitForLookupOfOtherThread() throws Exception {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiClass old = EdtTestUtil.runInEdtAndGet(() -> myFixture.addClass("""
      /** @deprecated */
      public class OldForTwoThreads {}
      """));
    AtomicInteger lookups = new AtomicInteger();
    CountDownLatch firstLookupStarted = new CountDownLatch(1);
    CountDownLatch firstLookupMayEnd = new CountDownLatch(1);
    ModCompletionItem item = ReadAction.computeBlocking(() -> JavaTypeCompletionItem.create(new LightClass(old) {
      @Override
      public boolean isDeprecated() {
        if (lookups.incrementAndGet() == 1) {
          firstLookupStarted.countDown();
          try {
            assertTrue(firstLookupMayEnd.await(1, TimeUnit.MINUTES));
          }
          catch (InterruptedException e) {
            throw new AssertionError(e);
          }
        }
        return super.isDeprecated();
      }
    }));
    Callable<MarkupText.Fragment> presentation =
      () -> ReadAction.computeBlocking(() -> item.presentation().mainText().fragments().getFirst());
    MarkupText.Fragment expected = new MarkupText.Fragment("OldForTwoThreads", MarkupText.Kind.STRIKEOUT);

    FutureTask<MarkupText.Fragment> first = new FutureTask<>(presentation);
    FutureTask<MarkupText.Fragment> second = new FutureTask<>(presentation);
    new Thread(first, "first presentation").start();
    try {
      assertTrue(firstLookupStarted.await(1, TimeUnit.MINUTES));
      new Thread(second, "second presentation").start();
      // The first lookup is still in progress here. Only the release below ends it.
      assertEquals(expected, second.get(20, TimeUnit.SECONDS));
      assertFalse(first.isDone());
    }
    finally {
      firstLookupMayEnd.countDown();
    }
    assertEquals(expected, first.get(1, TimeUnit.MINUTES));
    assertEquals(expected, ReadAction.computeBlocking(presentation::call));
    assertEquals(2, lookups.get());
  }
}
