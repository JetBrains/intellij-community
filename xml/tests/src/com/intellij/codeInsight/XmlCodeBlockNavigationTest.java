package com.intellij.codeInsight;

import com.intellij.codeInsight.editorActions.CodeBlockEndAction;
import com.intellij.codeInsight.editorActions.CodeBlockStartAction;
import com.intellij.ide.DataManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.actionSystem.EditorActionHandler;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

/**
 * @author Maxim.Mossienko
 */
@TestApplication
public class XmlCodeBlockNavigationTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().setTestDataPath(XmlTestUtil.getXmlTestDataPath());
  }

  private static final String BASE_PATH = "/codeInsight/codeBlockNavigation/";

  private void doTest(String name, String extension) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(BASE_PATH + name + "." + extension);
    performEndBlockAction();
    myFixture.checkResultByFile(BASE_PATH + name + "_after." + extension);

    myFixture.configureByFile(BASE_PATH + name + "_after." + extension);
    performStartBlockAction();
    myFixture.checkResultByFile(BASE_PATH + name + "." + extension);
  }
  private void performEndBlockAction() {
    Editor editor = codeInsightFixture.get().getEditor();
    EdtTestUtil.runInEdtAndWait(() -> {
      EditorActionHandler actionHandler = new CodeBlockEndAction().getHandler();

      actionHandler.execute(editor, null, DataManager.getInstance().getDataContext());
    });
  }

  private void performStartBlockAction() {
    Editor editor = codeInsightFixture.get().getEditor();
    EdtTestUtil.runInEdtAndWait(() -> {
      EditorActionHandler actionHandler = new CodeBlockStartAction().getHandler();

      actionHandler.execute(editor, null, DataManager.getInstance().getDataContext());
    });
  }

  @Test
  public void testEndTagInHtml() {
    doTest("1","html");
  }
  @Test
  public void testEndTagInXHtml() {
    doTest("1","xhtml");
  }
  @Test
  public void testEndTagInHtml2() {
    doTest("2","html");
  }
  @Test
  public void testEndTagInXml1() {
    doTest("1", "xml");
  }

  @Test
  public void testEndTagInXml2() {
    doTest("2", "xml");
  }


}
