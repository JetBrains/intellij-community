package com.intellij.java.injection;

import com.intellij.codeInsight.completion.CodeCompletionHandlerBase;
import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.injected.editor.EditorWindow;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageEditorUtil;
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageUtil;
import com.intellij.psi.impl.source.tree.injected.MyTestInjector;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ref.GCWatcher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaTestDescriptor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class JavaInjectedLanguageCompletionTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(lightJavaTestDescriptor());
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  private LookupElement[] myItems;

  @BeforeEach
  void setUp() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    MyTestInjector testInjector = new MyTestInjector(PsiManager.getInstance(myFixture.getProject()));
    testInjector.injectAll(myFixture.getTestRootDisposable());
  }

  @Test
  public void testDuplicateWordInJavaLiteral() {
    codeInsightFixture.get().configureByText("x.java", """
      class s {
        String java = "class Foo { Intf i = (a<caret>) -> { return a + ab;}  }";
      }
      """);
    complete();
    assertStringItems("a", "ab");
  }

  @Test
  public void test_noExceptions_on_reusing_completionCopy_with_invalidated_original_injection() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    Project project = myFixture.getProject();
    InjectedLanguageManager ilm = InjectedLanguageManager.getInstance(project);

    myFixture.configureByText("a.java", "class C {{ java.util.regex.Pattern.compile(\"\\\\<caret>\"); }}");
    PsiFile injectedFile = ((EditorWindow)myFixture.getEditor()).getInjectedFile();
    Ref<Editor> editorWindowRef = Ref.create(myFixture.getEditor());

    complete();
    assertContainsItems("A");
    runInEdtAndWait(() -> {
      LookupManager.getActiveLookup(myFixture.getEditor()).hideLookup(true);

      myFixture.bringRealEditorBack();
    });

    myItems = null;
    runInEdtAndWait(() -> {
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
      GCWatcher.fromClearedRef(editorWindowRef)
        .ensureCollectedWithinTimeout(10_000, PlatformTestUtil::dispatchAllInvocationEventsInIdeEventQueue);
    });

    WriteCommandAction.runWriteCommandAction(project, () -> {
      Document document = myFixture.getEditor().getDocument();
      int offset = document.getText().indexOf("(");
      document.deleteString(offset, offset + 1);

      PsiDocumentManager.getInstance(project).commitAllDocuments();
      assertNull(ilm.findInjectedElementAt(myFixture.getFile(), myFixture.getEditor().getCaretModel().getOffset()));

      //todo assertFalse(injectedFile.isValid());

      document.insertString(offset, "(");
      PsiDocumentManager.getInstance(project).commitAllDocuments();
      assertNotNull(ilm.findInjectedElementAt(myFixture.getFile(), myFixture.getEditor().getCaretModel().getOffset()));
    });

    Editor injectedEditor = runInEdtAndGet(() -> editorForInjectedLanguage(myFixture));
    complete(injectedEditor);
    assertContainsItems("A"); // and no exceptions!
    assertFalse(ReadAction.computeBlocking(() -> injectedFile.isValid()));
  }

  /**
   * Returns the injected editor at the caret, else the host editor, as {@code setupEditorForInjectedLanguage} of
   * {@code LightPlatformCodeInsightTestCase} picks it.
   */
  private static Editor editorForInjectedLanguage(LightJavaCodeInsightTestFixture myFixture) {
    Editor hostEditor = InjectedLanguageEditorUtil.getTopLevelEditor(myFixture.getEditor());
    PsiFile hostFile = InjectedLanguageManager.getInstance(myFixture.getProject()).getTopLevelFile(myFixture.getFile());
    Editor editor = InjectedLanguageUtil.getEditorForInjectedLanguageNoCommit(hostEditor, hostFile);
    return editor instanceof EditorWindow ? editor : hostEditor;
  }

  /**
   * Invokes the basic completion once and keeps the lookup items, as {@code complete()} of {@code LightCompletionTestCase} does.
   */
  private void complete() {
    myItems = runInEdtAndGet(() -> invokeCompletion(codeInsightFixture.get().getEditor()));
  }

  private void complete(Editor editor) {
    myItems = runInEdtAndGet(() -> invokeCompletion(editor));
  }

  private LookupElement[] invokeCompletion(Editor editor) {
    new CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(codeInsightFixture.get().getProject(), editor, 1);
    LookupImpl lookup = (LookupImpl)LookupManager.getActiveLookup(editor);
    return lookup == null ? null : lookup.getItems().toArray(LookupElement.EMPTY_ARRAY);
  }

  private void assertStringItems(String... items) {
    List<String> actual = new ArrayList<>();
    if (myItems != null) {
      for (LookupElement lookupElement : myItems) {
        actual.add(lookupElement.getLookupString());
      }
    }
    assertEquals(List.of(items), actual);
  }

  private void assertContainsItems(String... expected) {
    Set<String> actual = new HashSet<>();
    if (myItems != null) {
      for (LookupElement lookupElement : myItems) {
        actual.add(lookupElement.getLookupString());
      }
    }
    for (String s : expected) {
      assertTrue(actual.contains(s), "Expected '" + s + "' not found in " + actual);
    }
  }
}
