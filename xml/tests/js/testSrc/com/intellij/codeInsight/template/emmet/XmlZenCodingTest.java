package com.intellij.codeInsight.template.emmet;

import com.intellij.codeInsight.XmlTestUtil;
import com.intellij.codeInsight.template.CustomLiveTemplate;
import com.intellij.codeInsight.template.CustomTemplateCallback;
import com.intellij.codeInsight.template.HtmlContextType;
import com.intellij.codeInsight.template.Template;
import com.intellij.codeInsight.template.TemplateActionContext;
import com.intellij.codeInsight.template.TemplateManager;
import com.intellij.codeInsight.template.XmlContextType;
import com.intellij.codeInsight.template.impl.TemplateContext;
import com.intellij.codeInsight.template.impl.TemplateContextTypes;
import com.intellij.codeInsight.template.impl.TemplateImpl;
import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.intellij.codeInsight.template.impl.TemplateSettings;
import com.intellij.codeInsight.template.impl.TemplateState;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.util.Pair;
import com.intellij.psi.PsiFile;
import com.intellij.psi.impl.source.tree.injected.MyTestInjector;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ThrowableRunnable;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * @deprecated please don't use this class for simple abbreviation expansion tests anymore. It is too complicated.
 * Use {@link EmmetAbbreviationTestFixture} for abbreviation testing.
 */
@Deprecated
@TestApplication
public class XmlZenCodingTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);
  private LightJavaCodeInsightTestFixture myFixture;

  @NonNls static final String BASE_PATH = "/codeInsight/template/emmet/zenCoding/";
  private static final String[] DO_NOT_EXECUTE_IN_COMMAND =
    new String[]{"test2", "testHtml2", "testHtml7", "testHtml8", "testCustomAttrs5", "testNumberInIteration", "testHtml9", "testFormatting",
      "testHtml12"};

  private static boolean startZenCoding(Editor editor, PsiFile file, String abbreviation) {
    try {
      ZenCodingTemplate template = CustomLiveTemplate.EP_NAME.findExtension(ZenCodingTemplate.class);
      if (abbreviation != null && !template.supportsWrapping()) {
        return false;
      }
      if (isApplicable(template, file, editor, abbreviation != null)) {
        final CustomTemplateCallback callback = new CustomTemplateCallback(editor, file);
        if (abbreviation != null) {
          ZenCodingTemplate.doWrap(abbreviation, callback);
        }
        else {
          String key = template.computeTemplateKey(callback);
          if (key != null) {
            template.expand(key, callback);
            return true;
          }
        }
      }
      return false;
    }
    finally {
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }
  }

  private static boolean isApplicable(ZenCodingTemplate template, PsiFile file, Editor editor, boolean wrapping) {
    if (wrapping) {
      CustomTemplateCallback callback = new CustomTemplateCallback(editor, file);
      return template.isApplicable(callback, callback.getOffset(), true);
    }
    return TemplateManagerImpl.isApplicable(template, TemplateActionContext.expanding(file, editor));
  }

  @BeforeEach
  void setUp() {
    myFixture = codeInsightFixture.get();
    myFixture.setTestDataPath(XmlTestUtil.getXmlTestDataPath());
    TemplateManagerImpl.setTemplateTesting(myFixture.getTestRootDisposable());
  }

  private <E extends Throwable> void runTest(@NotNull ThrowableRunnable<E> test) throws E {
    if (ArrayUtil.contains("test" + myFixture.getTestName(false), DO_NOT_EXECUTE_IN_COMMAND)) {
      EdtTestUtil.runInEdtAndWait(test);
    }
    else {
      myFixture.runInCommand(test);
    }
  }

  @Test
  public void test1() {
    runTest(() -> {
      configure("xml");
      doTest();
      checkResult("xml");
      checkPlaceholders(4);
    });
  }

  private void checkPlaceholders(int expCount) {
    TemplateState state = TemplateManagerImpl.getTemplateState(myFixture.getEditor());
    int actualCount = 0;
    while (state != null) {
      state.nextTab();
      state = TemplateManagerImpl.getTemplateState(myFixture.getEditor());
      actualCount++;
    }
    assertEquals(expCount, actualCount);
  }

  private void doTest() {
    ApplicationManager.getApplication().runWriteAction(() -> {
      getTemplateManager().startTemplate(myFixture.getEditor(), TemplateSettings.TAB_CHAR);
    });

    NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
  }

  @Test
  public void test2() {
    runTest(() -> {
      configure("xml");
      TemplateManager manager = getTemplateManager();
      String group = "user";
      Template template = manager.createTemplate("_t", group, "<$TAG$ $ATTRS$>$END$</$TAG$>");
      template.addVariable("TAG", "", "", true);
      template.addVariable("ATTRS", "", "", false);

      addTemplateAndDoTest(group, template, "xml", () -> {
        myFixture.type('a');
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        myFixture.type('b');
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        myFixture.type('c');
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        assertNull(TemplateManagerImpl.getTemplateState(myFixture.getEditor()));
      });
    });
  }

  @Test
  public void test3() {
    runTest(() -> {
      configure("xml");
      doTest();
      checkResult("xml");
      checkPlaceholders(0);
    });
  }

  @Test
  public void test4() {
    runTest(() -> {
      configure("xml");
      doTest();
      TemplateState state = TemplateManagerImpl.getTemplateState(myFixture.getEditor());
      assertNotNull(state);
      state.gotoEnd();
      checkResult("xml");
    });
  }

  @Test
  public void test5() {
    runTest(() -> {
      configure("xml");
      doTest();
      checkResult("xml");
      checkPlaceholders(5);
    });
  }

  @Test
  public void test6() {
    runTest(() -> {
      configure("xml");
      final TemplateManager manager = getTemplateManager();
      String group = "user";
      final Template template = manager.createTemplate("aba", group, "<aba attr=\"$END$\"></aba>");
      addTemplateAndDoTest(group, template, "xml", null);
      checkPlaceholders(1);
    });
  }

  @Test
  public void test7() {
    runTest(() -> {
      configure("xml");
      final TemplateManager manager = getTemplateManager();
      String group = "user";
      final Template template = manager.createTemplate("aba", group, "<aba></aba>\n<caba>$END$</caba>");
      addTemplateAndDoTest(group, template, "xml", null);
      checkPlaceholders(0);
    });
  }

  @Test
  public void test8() {
    runTest(() -> {
      configure("xml");
      final TemplateManager manager = getTemplateManager();
      String group = "user";
      final Template template = manager.createTemplate("templ", group, "<templ></templ>");
      addTemplateAndDoTest(group, template, "xml", null);
      checkPlaceholders(0);
    });
  }

  @Test
  public void test9() {
    runTest(() -> {
      configure("xml");
      final TemplateManager manager = getTemplateManager();
      String group = "user";
      final Template template = manager.createTemplate("templ", group, "<templ></templ>");
      addTemplateAndDoTest(group, template, "xml", null);
      checkPlaceholders(1);
    });
  }

  @Test
  public void testInvalidTagName() {
    runTest(() -> {
      configure("xml");
      doTest();
      checkResult("xml");
    });
  }

  @Test
  public void testNonTagTemplate() {
    runTest(() -> {
      configure("xml");
      final TemplateManager manager = getTemplateManager();
      String group = "user";
      final Template template = manager.createTemplate("templ", group, "_templ_");
      addTemplateAndDoTest(group, template, "xml", null);
      checkPlaceholders(0);
    });
  }

  @Test
  public void testAfterAlphaSymbol1() {
    runTest(() -> {
      configure("xhtml");
      doTest();
      checkResult("xhtml");
    });
  }

  @Test
  public void testAfterAlphaSymbol2() {
    runTest(() -> {
      configure("xhtml");
      doTest();
      checkResult("xhtml");
    });
  }

  @Test
  public void testFormatting() {
    runTest(() -> {
      configure("xml");
      WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
        TemplateManager manager = getTemplateManager();
        String group = "user";
        TemplateImpl template = (TemplateImpl)manager.createTemplate("entry", group, "<entry type=\"$TYPE$\">$END$</entry>");
        template.addVariable("TYPE", "", "", true);
        CodeInsightTestUtil.addTemplate(template, myFixture.getTestRootDisposable());
        TemplateContext context = template.getTemplateContext();
        context.setEnabled(TemplateContextTypes.getByClass(XmlContextType.class), true);
      });
      doTest();
      checkResult("xml");
      //noinspection ConstantConditions
      TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
      assertNull(TemplateManagerImpl.getTemplateState(myFixture.getEditor()));
    });
  }

  @Test
  public void testHtmlFormatting1() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
      checkPlaceholders(1);
    });
  }

  private void configure(String extension) {
    myFixture.configureByFile(BASE_PATH + myFixture.getTestName(true) + "." + extension);
  }

  @Test
  public void testHtmlFormatting2() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
      checkPlaceholders(1);
    });
  }

  @Test
  public void testHtml1() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
      checkPlaceholders(0);
    });
  }

  /*public void testHtml3() throws Throwable {
    configureByFile(BASE_PATH + getTestName(false) + ".html");
    final TemplateManager manager = getTemplateManager();
    String group = "user";
    final Template template = manager.createTemplate("_input", group, "<input type=\"$END$\">");
    addTemplatesAndDoTest(group, template);
  }*/

  @Test
  public void testHtml4() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
      checkPlaceholders(1);
    });
  }

  /*public void testHtml5() throws Throwable {
    configureByFile(BASE_PATH + getTestName(false) + ".html");
    final TemplateManager manager = getTemplateManager();
    String group = "user";
    final Template template = manager.createTemplate("_input", group, "<input type=\"$END$\">");
    addTemplatesAndDoTest(group, template);
  }*/

  @Test
  public void testHtml6() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
      checkPlaceholders(2);
    });
  }

  /*public void testHtml7() throws Throwable {
    new WriteCommandAction(getProject()) {
      protected void run(com.intellij.openapi.application.Result result) throws Throwable {
        configureByFile(BASE_PATH + getTestName(false) + ".html");
        TemplateManager manager = getTemplateManager();
        String group = "user";
        Template template = manager.createTemplate("_t", group, "<$TAG$ type=\"$END$\">");
        template.addVariable("TAG", "", "", true);
        addTemplatesAndDoTest(group, template, new Runnable() {
          public void run() {
            type("div1");
            TemplateManagerImpl.getTemplateState(myEditor).nextTab();
            type("div2");
            TemplateManagerImpl.getTemplateState(myEditor).nextTab();
            type("div3");
            TemplateManagerImpl.getTemplateState(myEditor).nextTab();
            assertNull(TemplateManagerImpl.getTemplateState(myEditor));
          }
        });
      }
    }.execute();
  }*/

  @Test
  public void testHtml8() {
    runTest(() -> {
      configure("html");
      addTemplatesAndDoTest(() -> {
        myFixture.type("1");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        myFixture.type("2");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        myFixture.type("3");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        myFixture.type("4");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        assertNull(TemplateManagerImpl.getTemplateState(myFixture.getEditor()));
      }, null, "html");

    });
  }

  @Test
  public void testHtml9() {
    runTest(() -> {
      configure("html");
      addTemplatesAndDoTest(() -> {
        myFixture.type("1");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        myFixture.type("2");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        assertNull(TemplateManagerImpl.getTemplateState(myFixture.getEditor()));
      }, null, "html");
    });
  }

  @Test
  public void testInComment() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
    });
  }

  @Test
  public void testInAttrValue() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
    });
  }

  @Test
  public void testAutoclosing1() {
    runTest(() -> {
      configure("xhtml");
      doTest();
      checkResult("xhtml");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testAutoclosing2() {
    runTest(() -> {
      configure("xhtml");
      doTest();
      checkResult("xhtml");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testAutoclosing3() {
    runTest(() -> {
      configure("xhtml");
      doTest();
      checkResult("xhtml");
    });
  }

  @Test
  public void testAutoclosing4() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
    });
  }

  @Test
  public void testCaretPosition() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testEmptyHtmlTag() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
    });
  }

  /*public void testHtml10() throws Throwable {
    configureByFile(BASE_PATH + getTestName(false) + ".html");
    final TemplateManager manager = getTemplateManager();
    String group = "user";
    final Template template = manager.createTemplate("div>div", group, "<div class=\"parent\"><div class=\"child\">$END$</div></div>");
    addTemplatesAndDoTest(group, template);
  }*/

  @Test
  public void testHtml11() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
      checkPlaceholders(1);
    });
  }

  @Test
  public void testHtml12() {
    runTest(() -> {
      configure("html");
      addTemplatesAndDoTest(() -> {
        myFixture.type("someName");
        //noinspection ConstantConditions
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        assertNull(TemplateManagerImpl.getTemplateState(myFixture.getEditor()));
      }, null, "html");
    });
  }

  @Test
  public void testHtml13() {
    runTest(() -> {
      configure("html");
      final TemplateManager manager = getTemplateManager();
      String group = "user";
      Template template = manager.createTemplate("_div", group, "<div name=\"$VALUE$\" id=\"$VALUE$\">$END$</div>");
      template.addVariable("VALUE", "", "", true);
      addTemplatesAndDoTest(group, template);
      checkPlaceholders(2);
    });
  }

  @Test
  public void testHtml14() {
    runTest(() -> {
      configure("html");
      addTemplatesAndDoTest(() -> {
        myFixture.type("1");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        myFixture.type("2");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        myFixture.type("3");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        assertNull(TemplateManagerImpl.getTemplateState(myFixture.getEditor()));
      }, null, "html");
    });
  }

  @Test
  public void testDefaultHtmlTag1() {
    runTest(() -> {
      configure("html");
      final TemplateManager manager = getTemplateManager();
      String group = "user";
      addTemplatesAndDoTest(group, manager.createTemplate("div", group, "<div>$END$</div>"));
    });
  }

  @Test
  public void testDefaultHtmlTag2() {
    runTest(() -> {
      configure("xhtml");
      doTest();
      checkResult("xhtml");
      checkPlaceholders(3);
    });
  }

  @Test
  public void testDefaultHtmlTag3() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
    });
  }

  @Test
  public void testDefaultHtmlTag4() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "wrapping.html");
      startZenCoding(myFixture.getEditor(), myFixture.getFile(), "div*2>.c");
      checkResult("html");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testDefaultHtmlTag5() {
    runTest(() -> {
      configure("xml");
      doTest();
      checkResult("xml");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testInjectedContext3() {
    runTest(() -> {
      MyTestInjector testInjector = new MyTestInjector(myFixture.getPsiManager());
      testInjector.injectAll(myFixture.getTestRootDisposable());
      myFixture.configureByFile(BASE_PATH + myFixture.getTestName(false) + ".java");
      doTest();
      myFixture.checkResultByFile(BASE_PATH + myFixture.getTestName(false) + "_after.java");
    });
  }

  @Test
  public void testFullExpanding() {
    runTest(() -> {
      configure("html");
      doTest();
      myFixture.checkResultByFile(BASE_PATH + myFixture.getTestName(true) + "_after1.html");
      WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
        //noinspection ConstantConditions
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        //noinspection ConstantConditions
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).gotoEnd();
        assertNull(TemplateManagerImpl.getTemplateState(myFixture.getEditor()));
        myFixture.checkResultByFile(BASE_PATH + myFixture.getTestName(true) + "_after2.html");
      });
    });
  }

  @Test
  public void testCustomAttrs1() {
    runTest(() -> {
      configure("xml");
      doTest();
      checkResult("xml");
      checkPlaceholders(3);
    });
  }

  @Test
  public void testCustomAttrs2() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
    });
  }

  @Test
  public void testCustomAttrs3() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
    });
  }

  @Test
  public void testCustomAttrs4() {
    runTest(() -> {
      configure("html");
      doTest();
      checkPlaceholders(1);
      checkResult("html");
    });
  }

  @Test
  public void testCustomAttrs5() {
    runTest(() -> {
      configure("html");
      String group = "user";

      TemplateManager manager = getTemplateManager();
      Template template = manager.createTemplate("_t", group, "<$TAG$ $ATTRS$>$END$</$TAG$>");
      template.addVariable("TAG", "", "", true);
      template.addVariable("ATTRS", "", "", false);

      addTemplateAndDoTest(group, template, "html", () -> {
        myFixture.type("div1");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        myFixture.type("div2");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        assertNull(TemplateManagerImpl.getTemplateState(myFixture.getEditor()));
      });
    });
  }

  @Test
  public void testCustomAttrs6() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
    });
  }

  @Test
  public void testCustomAttrs7() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
    });
  }

  @Test
  public void testCustomAttrs8() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
    });
  }

  @Test
  public void testCustomAttrs9() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
    });
  }

  @Test
  public void testCustomAttrsEmpty1() {
    runTest(() -> {
      configure("html");
      doTest();
      checkPlaceholders(1);
      checkResult("html");
    });
  }

  @Test
  public void testCustomAttrsEmpty2() {
    runTest(() -> {
      configure("html");
      doTest();
      checkPlaceholders(1);
      checkResult("html");
    });
  }

  @Test
  public void testCustomAttrsEmpty3() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
    });
  }

  @Test
  public void testFilters1() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testFilters2() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
    });
  }

  @Test
  public void testFilters3() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
      checkPlaceholders(1);
    });
  }

  @Test
  public void testFilters4() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
      checkPlaceholders(1);
    });
  }

  @Test
  public void testFilters5() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
      checkPlaceholders(1);
    });
  }

  @Test
  public void testTrimFilter() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + myFixture.getTestName(true) + ".html");
      startZenCoding(myFixture.getEditor(), myFixture.getFile(), "div*|t");
      myFixture.checkResultByFile(BASE_PATH + myFixture.getTestName(true) + "_after.html");
    });
  }

  @Test
  public void testXslFilter2() {
    runTest(() -> {
      configure("xsl");
      doTest();
      checkResult("xsl");
    });
  }

  @Test
  public void testXslFilter3() {
    runTest(() -> {
      configure("xsl");
      doTest();
      checkResult("xsl");
    });
  }

  @Test
  public void testNumberInIteration1() {
    runTest(() -> {
      configure("xml");
      String group = "user";
      TemplateManager manager = getTemplateManager();
      Template tmpl = manager.createTemplate("_t", group, "<$TAG$ $ATTRS$>$END$</$TAG$>");
      tmpl.addVariable("TAG", "", "", true);
      tmpl.addVariable("ATTRS", "", "", false);

      addTemplateAndDoTest(group, tmpl, "xml", () -> {
        myFixture.type("man");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        myFixture.type("a");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        myFixture.type("woman");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        myFixture.type("b");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        myFixture.type("man");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        assertNull(TemplateManagerImpl.getTemplateState(myFixture.getEditor()));
      });
    });
  }

  @Test
  public void testNumberInIteration2() {
    runTest(() -> {
      configure("xml");
      doTest();
      checkResult("xml");
      checkPlaceholders(2);
    });
  }

  @Test
  public void testMulWithoutNumber1() {
    runTest(() -> {
      configure("xml");
      doTest();
      checkResult("xml");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testMulWithoutNumber2() {
    runTest(() -> {
      configure("xml");
      doTest();
      checkResult("xml");
    });
  }

  @Test
  public void testInsideHtmlTag() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
      checkPlaceholders(1);
    });
  }

  @Test
  public void testEmptyFile() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
    });
  }

  @Test
  public void testEndOfFile() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
    });
  }

  @Test
  public void testMultipleAttrs() {
    runTest(() -> {
      configure("xml");
      doTest();
      checkResult("xml");
    });
  }

  @Test
  public void testMultipleAttrs1() {
    runTest(() -> {
      configure("xml");
      doTest();
      checkResult("xml");
    });
  }

  private void checkResult(String extension) {
    myFixture.checkResultByFile(BASE_PATH + myFixture.getTestName(true) + "_after." + extension);
  }

  @Test
  public void testBigHtmlFile() {
    runTest(() -> {
      configure("html");
      doTest();
      TemplateState state = TemplateManagerImpl.getTemplateState(myFixture.getEditor());
      assertNotNull(state);
      state.gotoEnd();
      checkResult("html");
    });
  }

  @Test
  public void testBraces() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
      checkPlaceholders(7);
    });
  }

  /*public void testInsideStyleAttribute() throws Throwable {
    configureByFile(BASE_PATH + getTestName(false) + ".html");
    final TemplateManager manager = getTemplateManager();
    String group = "user";
    final Template template = manager.createTemplate("b:a", group, "bottom:auto;$END$");
    addTemplatesAndDoTest(group, template);
  }*/

  @Test
  public void testIncorrectFilter() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
    });
  }

  @Test
  public void testAmbiguousTemplate1() {
    runTest(() -> {
      configure("html");
      final TemplateManager manager = getTemplateManager();
      final Template template1 = manager.createTemplate("b", "group1", "<b></b>");
      final Template template2 = manager.createTemplate("b", "group2", "<b></b>");
      addTemplatesAndDoTest(null, null, "html", Pair.create("group1", template1),
                            Pair.create("group2", template2));
    });
  }

  @Test
  public void testAmbiguousTemplate2() {
    runTest(() -> {
      configure("html");
      final TemplateManager manager = getTemplateManager();
      final Template template1 = manager.createTemplate("b", "group1", "<b></b>");
      final Template template2 = manager.createTemplate("b", "group2", "<b></b>");
      addTemplatesAndDoTest(null, null, "html", Pair.create("group1", template1),
                            Pair.create("group2", template2));
    });
  }

  @Test
  public void testWrapping1() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "wrapping.html");
      addTemplatesAndDoTest(() -> {
        myFixture.type("1");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        assertNull(TemplateManagerImpl.getTemplateState(myFixture.getEditor()));
      }, "div>a", "html");
    });
  }

  @Test
  public void testWrapping2() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "wrapping.html");
      addTemplatesAndDoTest(() -> {
        myFixture.type("1");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        myFixture.type("2");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        myFixture.type("3");
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        assertNull(TemplateManagerImpl.getTemplateState(myFixture.getEditor()));
      }, "div*3>a", "html");
    });
  }

  @Test
  public void testWrapping3() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "wrapping3.html");
      startZenCoding(myFixture.getEditor(), myFixture.getFile(), "div#id-$*2>div.class-$*2>div+div");
      checkResult("html");
      checkPlaceholders(3);
    });
  }

  @Test
  public void testWrapping4() {
    runTest(() -> {
      configure("html");
      addTemplatesAndDoTest(() -> {
        myFixture.type("1");
        //noinspection ConstantConditions
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).nextTab();
        assertNull(TemplateManagerImpl.getTemplateState(myFixture.getEditor()));
      }, "a", "html");
    });
  }

  @Test
  public void testWrapping5() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "wrapping5.html");
      startZenCoding(myFixture.getEditor(), myFixture.getFile(), "div>div");
      checkResult("html");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testWrapping6() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "wrapping6.html");
      startZenCoding(myFixture.getEditor(), myFixture.getFile(), "div>div");
      checkResult("html");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testWrapping7() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "wrapping7.html");
      startZenCoding(myFixture.getEditor(), myFixture.getFile(), ".container");
      checkResult("html");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testWrapping8() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "wrapping8.html");
      startZenCoding(myFixture.getEditor(), myFixture.getFile(), ".item");
      checkResult("html");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testWrapEachLine1() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "wrapEachLine.html");
      addTemplatesAndDoTest(null, "div>li*>a", "html");
      myFixture.checkResultByFile(BASE_PATH + "wrapEachLine1_after.html");
    });
  }

  @Test
  public void testWrapEachLine2() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "wrapEachLine.html");
      startZenCoding(myFixture.getEditor(), myFixture.getFile(), "div>li*>div.class$+div");
      myFixture.checkResultByFile(BASE_PATH + "wrapEachLine2_after.html");
      checkPlaceholders(1);
    });
  }

  @Test
  public void testWrapEachLine3() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "wrapEachLine.html");
      startZenCoding(myFixture.getEditor(), myFixture.getFile(), "(div+div+ul>li)*");
      myFixture.checkResultByFile(BASE_PATH + "wrapEachLine3_after.html");
      checkPlaceholders(3);
    });
  }

  @Test
  public void testWrapEachLineTrim() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "wrapEachLineTrim.html");
      startZenCoding(myFixture.getEditor(), myFixture.getFile(), "div*");
      myFixture.checkResultByFile(BASE_PATH + "wrapEachLineTrim_after.html");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testWrapEachLineTrim1() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "wrapEachLineTrim1.html");
      startZenCoding(myFixture.getEditor(), myFixture.getFile(), "ul>li*>a");
      myFixture.checkResultByFile(BASE_PATH + "wrapEachLineTrim1_after.html");
      checkPlaceholders(4);
    });
  }

  @Test
  public void testInAttribute() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + myFixture.getTestName(false) + ".html");
      doTest();
      myFixture.checkResultByFile(BASE_PATH + myFixture.getTestName(false) + "_after.html");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testInAttribute1() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + myFixture.getTestName(false) + ".html");
      doTest();
      myFixture.checkResultByFile(BASE_PATH + myFixture.getTestName(false) + "_after.html");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testTextNodes1() {
    runTest(() -> {
      configure("xml");
      doTest();
      checkResult("xml");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testTextNodes2() {
    runTest(() -> {
      configure("xml");
      doTest();
      checkResult("xml");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testTextNodes3() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
      checkPlaceholders(1);
    });
  }

  @Test
  public void testTextNodes4() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
      checkPlaceholders(1);
    });
  }

  @Test
  public void testSurroundedTextMarker1() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "surroundedTextMarker.html");
      startZenCoding(myFixture.getEditor(), myFixture.getFile(), "ul>li*>a{Click at $#}");
      checkResult("html");
      checkPlaceholders(3);
    });
  }

  @Test
  public void testSurroundedTextMarker2() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "surroundedTextMarker.html");
      startZenCoding(myFixture.getEditor(), myFixture.getFile(), "span[title=$#]{title is $#}*");
      checkResult("html");
      checkPlaceholders(0);
    });
  }

  @Test
  public void testSurroundedTextMarker3() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "surroundedTextMarker.html");
      startZenCoding(myFixture.getEditor(), myFixture.getFile(), "ul>li*>span{$#}+{ }+a[title=$#]{$#}");
      checkResult("html");
      checkPlaceholders(3);
    });
  }
  @Test
  public void testSurroundedTextMarker4() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "surroundedTextMarker.html");
      startZenCoding(myFixture.getEditor(), myFixture.getFile(), "a[href=$#]*");
      checkResult("html");
      checkPlaceholders(2);
    });
  }

  @Test
  public void testSurroundedTextMarker5() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "surroundedTextMarker.html");
      startZenCoding(myFixture.getEditor(), myFixture.getFile(), "div[class=\"class $#\"]*>a");
      checkResult("html");
      checkPlaceholders(5);
    });
  }

  @Test
  public void testIncorrectAbbreviations() {
    runTest(() -> {
      myFixture.configureByFile(BASE_PATH + "surroundedTextMarker.html");
      final CustomTemplateCallback callback = new CustomTemplateCallback(myFixture.getEditor(), myFixture.getFile());

      assertFalse(ZenCodingTemplate.checkTemplateKey("div[name=\"a", callback));
      assertFalse(ZenCodingTemplate.checkTemplateKey("div[name='a", callback));
      assertFalse(ZenCodingTemplate.checkTemplateKey("div{txt", callback));
    });
  }

  @Test
  public void testWi9889() {
    runTest(() -> {
      configure("html");
      doTest();
      checkResult("html");
      checkPlaceholders(3);
    });
  }
  
  @Test
  public void testDoNotProcessInvalidAttributes() {
    runTest(() -> {
      Template template = TemplateManager.getInstance(myFixture.getProject()).createTemplate("test", "user", """
        <inp2:m_if check="$check$"$params$>
            $if_code$
        </inp2:m_if>
        $END$""");
      configure("html");
      addTemplatesAndDoTest("user", template);
    });
  }

  private void addTemplatesAndDoTest(String group, Template template) {
    addTemplateAndDoTest(group, template, "html", null);
  }

  private void addTemplateAndDoTest(String group, Template template, String extension, Runnable actionAfterStart) {
    addTemplatesAndDoTest(actionAfterStart, null, extension, Pair.create(group, template));
  }

  @SafeVarargs
  private void addTemplatesAndDoTest(Runnable actionAfterStart,
                                     String wrappingAbbreviation,
                                     String extension,
                                     Pair<String, Template>... groupAndTemplates) {
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      for (Pair<String, Template> groupAndTemplate : groupAndTemplates) {
        Template template = groupAndTemplate.second;
        TemplateImpl templateImpl = (TemplateImpl)template;
        TemplateContext context = templateImpl.getTemplateContext();

        context.setEnabled(TemplateContextTypes.getByClass(HtmlContextType.class), true);
        context.setEnabled(TemplateContextTypes.getByClass(XmlContextType.class), true);
        templateImpl.setToReformat(true);
        CodeInsightTestUtil.addTemplate(template, myFixture.getTestRootDisposable());
      }
    });
    final Editor editor = myFixture.getEditor();
    if (wrappingAbbreviation != null) {
      startZenCoding(editor, myFixture.getFile(), wrappingAbbreviation);
    }
    else {
      doTest();
    }

    if (actionAfterStart != null) {
      WriteCommandAction.runWriteCommandAction(myFixture.getProject(), actionAfterStart);
    }

    NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

    checkResult(extension);
  }

  private TemplateManager getTemplateManager() {
    return TemplateManager.getInstance(myFixture.getProject());
  }
}
