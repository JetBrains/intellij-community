package org.jetbrains.plugins.textmate.editor;

import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.template.impl.LiveTemplateCompletionContributor;
import com.intellij.codeInsight.template.impl.actions.ListTemplatesAction;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import kotlin.Unit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.plugins.textmate.TextMateBundlesFixtureKt.textMateBundlesFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class TextMateSnippetsCompletionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<Unit> bundlesFixture = textMateBundlesFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    LiveTemplateCompletionContributor.setShowTemplatesInTests(true, myFixture.getTestRootDisposable());
  }

  @Test
  public void testCompletionWithPrefix() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("test.md_hack", "s<caret>");
    myFixture.completeBasic();
    assertThat(myFixture.getLookupElementStrings()).containsOnly("select");
    EdtTestUtil.runInEdtAndWait(() -> myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR));
    myFixture
      .checkResult("""
                     <select name="${1:some_name}" id="${2:$1}"${3:${4: multiple}${5: onchange="${6:}"}${7: size="${8:1}"}}>
                     \t<option${9: value="${10:option1}"}>${11:$10}</option>
                     \t<option${12: value="${13:option2}"}>${14:$13}</option>${15:}
                     \t$0
                     </select>""");
  }

  @Test
  public void testCompletionWithEmptyPrefix() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("test.md_hack", "<caret>");
    myFixture.completeBasic();
    assertThat(myFixture.getLookupElementStrings())
      .containsOnly("!", "!", "!", "!", "!", "!", "!", "!", "div", "doctype", "doctype", "doctype",
                    "doctype", "doctype", "doctype", "doctype", "fieldset", "input", "movie", "opt", "select");
  }

  @Test
  public void testListTemplatesWithPrefix() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("test.md_hack", "fi<caret>");
    EdtTestUtil.runInEdtAndWait(() -> new ListTemplatesAction().actionPerformedImpl(myFixture.getProject(), myFixture.getEditor()));
    List<String> lookupElementStrings = myFixture.getLookupElementStrings();
    assertThat(lookupElementStrings).contains("fieldset");
    assertThat(lookupElementStrings).doesNotContain("!", "div", "doctype", "input", "movie", "opt", "select");
    LookupElement[] lookupElements = myFixture.getLookupElements();
    assertNotNull(lookupElements);
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.getLookup().setCurrentItem(ContainerUtil.find(lookupElements,
                                                              element -> "fieldset".equalsIgnoreCase(element.getLookupString())));
      myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR);
    });
    myFixture.checkResult("""
                            <fieldset id="${1/[[:alpha:]]+|( )/(?1:_:\\L$0)/g}" ${2:class="${3:}"}>
                            \t<legend>${1:$TM_SELECTED_TEXT}</legend>
                            \t
                            \t$0
                            </fieldset>""");
  }

  @Test
  public void testListTemplateWithEmptyPrefix() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("test.md_hack", "<caret>");
    EdtTestUtil.runInEdtAndWait(() -> new ListTemplatesAction().actionPerformedImpl(myFixture.getProject(), myFixture.getEditor()));
    assertThat(myFixture.getLookupElementStrings())
      .contains("!", "!", "!", "!", "!", "!", "!", "!", "div", "doctype", "doctype",
                "doctype", "doctype", "doctype", "doctype", "doctype", "fieldset", "input", "movie", "opt", "select");
  }
}
