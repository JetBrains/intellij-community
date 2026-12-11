package com.intellij.grazie.text;

import ai.grazie.text.exclusions.Exclusion;
import com.intellij.grazie.ide.language.java.JavaTextExtractor;
import com.intellij.grazie.ide.language.markdown.MarkdownTextExtractor;
import com.intellij.grazie.rule.SentenceTokenizer;
import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.lang.injection.MultiHostInjector;
import com.intellij.lang.injection.MultiHostRegistrar;
import com.intellij.lang.xml.XMLLanguage;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiLanguageInjectionHost;
import com.intellij.psi.PsiLiteralExpression;
import com.intellij.psi.PsiPlainText;
import com.intellij.psi.SyntaxTraverser;
import com.intellij.psi.impl.source.resolve.reference.impl.manipulators.StringLiteralManipulator;
import com.intellij.psi.javadoc.PsiDocComment;
import com.intellij.psi.javadoc.PsiDocTag;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.xml.XmlTag;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import com.intellij.util.containers.ContainerUtil;
import kotlin.text.StringsKt;
import one.util.streamex.IntStreamEx;
import org.intellij.plugins.markdown.lang.MarkdownFileType;
import org.intellij.plugins.markdown.lang.MarkdownLanguage;
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownParagraph;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static com.intellij.grazie.text.TextContentTestUtil.unknownOffsets;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class TextExtractionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testFindPsiAtLastOffset() {
    TextContent extracted = extractText("a.txt", "foo", 1);
    assertInstanceOf(PsiPlainText.class, ReadAction.computeBlocking(() -> extracted.findPsiElementAt(3)));
  }

  @Test
  public void testMarkdownInlineLink() {
    TextContent extracted = extractText("a.md", "* list [item](http://x) with a local link", 3);
    assertEquals("list item with a local link", unknownOffsets(extracted));
    Assertions.assertArrayEquals(new int[]{"list ".length(), "list item".length()}, extracted.markupOffsets());
    int prefix = "* ".length();
    assertEquals(prefix + "list [".length(), extracted.textOffsetToFile("list ".length()));
    assertEquals(prefix + "list [item".length(), extracted.textOffsetToFile("list item".length()));
  }

  @Test
  public void testMarkdownUrlLink() {
    TextContent extracted = extractText("a.md", "go to [http://localhost](http://localhost) and validate", 3);
    assertEquals("go to http://localhost and validate", unknownOffsets(extracted));
  }

  @SuppressWarnings("NonAsciiCharacters")
  @Test
  public void testMarkdownAutolink() {
    var prefix = "Voici enfin un bug grâce aux accents,\nenfin : ";
    var extracted = extractText("a.md", prefix + "<https://admin.deleev.com/inventory/inventory/zone_manager_home>.", 0);
    assertEquals(prefix + "|.", unknownOffsets(extracted));
  }

  @Test
  public void testMarkdownImage() {
    TextContent extracted = extractText("a.md", "[Before ![AltText](http://www.google.com.au/images/nav_logo7.png) after](http://google.com.au/)", 3);
    assertEquals("Before  after", unknownOffsets(extracted));
    Assertions.assertArrayEquals(new int[]{0, extracted.length()}, extracted.markupOffsets());
  }

  @Test
  public void testMarkdownShortRefLink() {
    TextContent extracted = extractText("a.md", "go to [link] and validate\n[link] : http://localhost", 3);
    assertEquals("go to link and validate\nlink : http://localhost", unknownOffsets(extracted));
    Assertions.assertArrayEquals(new int[]{6, 10, 24, 28}, extracted.markupOffsets());
  }

  @Test
  public void testMarkdownIndent() {
    TextContent extracted = extractText("a.md", "* first line \n  second line", 3);
    assertEquals("first line\nsecond line", unknownOffsets(extracted));
  }

  @Test
  public void testMarkdownStyles() {
    TextContent text = extractText("a.md", "**bold** *italic* ~~strikethrough~~", 3);
    assertEquals("bold italic strikethrough", unknownOffsets(text));
    Assertions.assertArrayEquals(new int[]{0, 4, 5, 11, 12, 25}, text.markupOffsets());
  }

  @Test
  public void testHtmlNbsp() {
    assertEquals("hello world", unknownOffsets(extractText("a.md", "hello&nbsp;world", 3)));
    assertEquals("hello world", unknownOffsets(extractText("a.html", "hello&nbsp;world", 3)));
  }
  @Test
  public void testMarkdownInlineCode() {
    TextContent extracted = extractText("a.md", "you can use a number of predefined fields (e.g. `EventFields.InputEvent`)", 0);
    assertEquals("you can use a number of predefined fields (e.g. |)", unknownOffsets(extracted));
  }

  @Test
  public void testSentenceTokenizationKeepsExclusionsPerSentence() {
    TextContent content = extractText("a.md", "First **one** here. Second *two* there.", 3);
    assertEquals("First one here. Second two there.", content.toString());
    Assertions.assertArrayEquals(new int[]{6, 9, 23, 26}, content.markupOffsets());

    List<SentenceTokenizer.Sentence> sentences = ProgressManager.getInstance().runProcess(
      () -> ReadAction.computeBlocking(() -> SentenceTokenizer.tokenize(content)),
      new EmptyProgressIndicator()
    );
    assertEquals(2, sentences.size());

    SentenceTokenizer.Sentence first = sentences.getFirst();
    assertEquals("First one here. ", first.text());
    assertEquals(List.of(new Exclusion(6, Exclusion.Kind.Markup), new Exclusion(9, Exclusion.Kind.Markup)), first.exclusions());

    SentenceTokenizer.Sentence second = sentences.get(1);
    assertEquals("Second two there.", second.text());
    assertEquals(List.of(new Exclusion(7, Exclusion.Kind.Markup), new Exclusion(10, Exclusion.Kind.Markup)), second.exclusions());
  }

  @Test
  public void testInjectedMarkdownListBullet() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String text = """
      Something
      ```markdown
      ## Goals
      - Primary outcomes the feature must deliver.
      ```
      """;
    PsiFile file = myFixture.configureByText("a.md", text);
    PsiElement injectedElement = ReadAction.computeBlocking(
      () -> InjectedLanguageManager.getInstance(myFixture.getProject()).findInjectedElementAt(file, text.indexOf("- Primary"))
    );
    assertNotNull(injectedElement);

    List<TextContent> contents = ReadAction.computeBlocking(() -> ContainerUtil.filter(
      TextExtractor.findAllTextContents(injectedElement.getContainingFile().getViewProvider(), TextContent.TextDomain.ALL),
      content -> content.toString().contains("Primary outcomes")
    ));
    assertTrue(ContainerUtil.exists(contents, content -> content.toString().equals("Primary outcomes the feature must deliver.")));
    assertFalse(ContainerUtil.exists(contents, content -> content.toString().contains("- Primary")));
  }

  @Test
  public void testMergeAdjacentJavaComments() {
    String text = extractText("a.java", "//Hello. I are a very humble\n//persons.\n\nclass C {}", 4).toString();
    assertTrue(text.matches("Hello\\. I are a very humble\\spersons\\."), text);

    assertEquals("First line.\nThird line.", extractText("a.java",
                                                         """
                                                           // First line.
                                                           //\s
                                                           //   Third line.
                                                           """
      , 4).toString());

    text = "//1\n//2\n//3\n//4";
    String javaText = text;
    PsiFile file = ReadAction.computeBlocking(
      () -> PsiFileFactory.getInstance(codeInsightFixture.get().getProject()).createFileFromText("a.java", JavaFileType.INSTANCE, javaText)
    );
    TextContent tc = ReadAction.computeBlocking(() -> TextExtractor.findTextAt(file, javaText.indexOf("1"), TextContent.TextDomain.ALL));
    assertEquals("1\n2\n3\n4", tc.toString());
    assertEquals(tc, ReadAction.computeBlocking(() -> TextExtractor.findTextAt(file, javaText.indexOf("3"), TextContent.TextDomain.ALL)));
  }

  @Test
  public void testIgnorePropertyCommentStarts() {
    assertEquals("Hello World #42!", extractText("a.properties", "#\t Hello World #42!", 4).toString());
  }

  @Test
  public void testProcessPropertyMessageFormat() {
    String text = "a=Hello World ''{0}''!";
    assertEquals("Hello World '|'!", unknownOffsets(extractText("a.properties", text, text.length())));
  }

  @Test
  public void testBrokenPropertyMessageFormat() {
    assertEquals("a|", unknownOffsets(extractText("a.properties", "a=a {0, choice, 1#1 code fragment|2#{0,number} code fragments", 4)));
  }

  @Test
  public void testExcludePropertyHtml() {
    List<TextContent> texts = extractTexts("a.properties", "a=<html>Hello <p/><i>World</i></html>", 8, PsiElement.class);
    assertEquals(List.of("Hello", "World"), ContainerUtil.map(texts, TextContentTestUtil::unknownOffsets));
  }

  @Test
  public void testMultiLineCommentInProperties() {
    assertEquals("line1\nline2", unknownOffsets(extractText("a.properties", "# line1\n! line2", 4)));
  }

  @Test
  public void test_multiline_value_in_properties_does_not_include_leading_space() {
    assertEquals("line1line2", unknownOffsets(extractText("a.properties", "a=line1\\\n \t line2", 4)));
  }

  @Test
  public void testJavadoc() {
    String docText = """
      /**
      * Hello {@link #foo},
      * here's an asterisk: *
      * and some {@code code}.
      * tags1 <unknownTag>this<unknownTag>is</unknownTag>unknown</unknownTag >
      * tags2 <unknown1>one<unknown2>unknown<unknown1>unknown</unknown2> two<p/> three<unknown1/> four</unknown1>
      * {@link #unknown} is unknown.
      * @param foo the text without the parameter name
      * @return the offset of {@link #bar} in something
      * @throws Exception when something happens
       */""";
    assertEquals(
      List.of("Hello |,\nhere's an asterisk: *\nand some |.\ntags1 |\ntags2 |one| two", "three| four|\n|is unknown."),
      ContainerUtil.map(extractTexts("a.java", docText, 6, PsiDocComment.class), TextContentTestUtil::unknownOffsets));

    TextContent text = extractText("a.java", docText, docText.indexOf("the offset"));
    assertEquals("the offset of  in something", text.toString());

    text = extractText("a.java", docText, docText.indexOf("without"));
    assertEquals("the text without the parameter name", text.toString());

    text = extractText("a.java", docText, docText.indexOf("when something"));
    assertEquals("when something happens", text.toString());
  }

  @Test
  public void testSnippet() {
    String docText = """
      /**
      * Before snippet
      * {@snippet id="snippetId" lang="java" :
      *   int foo = 1; // comment 1
      *   // comment 2
      *   class Foo {} // @highlight substring="Foo"
      * }
      * After snippet
       */""";
    TextContent text = extractText("a.java", docText, 6);
    assertEquals("Before snippet\n\nAfter snippet", text.toString());
  }

  @Test
  public void testJavaLiteral() {
    assertEquals("abc def", extractText("a.java", "class C { String s = \" abc def \"; }", 27).toString());
  }

  @Test
  public void testJavaTextBlock() {
    String text = """
      class C {   String s = ""\"
          abc \\
          \\
          def
            ghi
          ""\"; }""";
    int offset = text.indexOf("def");
    TextContent content = extractText("a.java", text, offset);
    assertEquals("abc def\n  ghi", content.toString());
    assertEquals(offset, content.textOffsetToFile("abc ".length()));
  }

  @Test
  public void testJavaTextBlockWithSpaces() {
    String text = """
      class C {   String s = ""\"
          abc    \\
           \\
              def
            ghi
          ""\"; }""";
    int offset = text.indexOf("def");
    TextContent content = extractText("a.java", text, offset);
    assertEquals("abc         def\n  ghi", content.toString());
    assertEquals(offset, content.textOffsetToFile("abc         ".length()));
  }

  @Test
  public void testNonEditableFragmentsAreExcluded(@TestDisposable Disposable disposable) {
    InjectedLanguageManager injectedLanguageManager = InjectedLanguageManager.getInstance(codeInsightFixture.get().getProject());
    injectedLanguageManager.registerMultiHostInjector(new MultiHostInjector() {
      @Override
      public void getLanguagesToInject(@NotNull MultiHostRegistrar registrar, @NotNull PsiElement context) {
        if (context.getText().contains("xxx")) {
          PsiLiteralExpression literal = (PsiLiteralExpression) context;
          String value = (String) literal.getValue();
          TextRange injectedRange = TextRange.from(
            StringLiteralManipulator.getValueRange(literal).getStartOffset() + value.indexOf("xxx"),
            3
          );
          registrar
            .startInjecting(XMLLanguage.INSTANCE)
            .addPlace("%prefix", "%suffix", (PsiLanguageInjectionHost)context, injectedRange)
            .doneInjecting();
        }
      }

      @Override
      public @NotNull List<? extends Class<? extends PsiElement>> elementsToInjectIn() {
        return List.of(PsiLiteralExpression.class);
      }
    }, disposable);

    String text = "class C { String s = \" abc def xxx \"; }";
    PsiFile file = ReadAction.computeBlocking(
      () -> PsiFileFactory.getInstance(codeInsightFixture.get().getProject()).createFileFromText("a.java", JavaFileType.INSTANCE, text, 0, true)
    );
    assertEquals("abc def xxx", ReadAction.computeBlocking(() -> TextExtractor.findTextAt(file, text.indexOf("def"), TextContent.TextDomain.ALL)).toString());
  }

  @Test
  public void testExcludingAllTextAroundSpaceEntityGivesEmptyText() {
    TextContent content = extractText("a.html", "hello&nbsp;world", 3);
    assertEquals("hello\u00A0world", content.toString());

    TextContent excluded = ReadAction.computeBlocking(() -> content.excludeRanges(List.of(
      TextContent.Exclusion.exclude(new TextRange(0, 5)),
      TextContent.Exclusion.exclude(new TextRange(6, 11)))));
    assertEquals("", excluded.toString());
  }

  @Test
  public void testSplitPlainTextByParagraphsForMoreGranularChecking() {
    PsiFile file = ReadAction.computeBlocking(() -> PsiFileFactory.getInstance(codeInsightFixture.get().getProject()).createFileFromText(
      "a.txt", PlainTextFileType.INSTANCE, " First paragraph  \n  \n \t Second paragraph\n\n\n"));
    assertEquals("First paragraph", ReadAction.computeBlocking(() -> TextExtractor.findTextAt(file, 2, TextContent.TextDomain.ALL)).toString());
    assertEquals("Second paragraph", ReadAction.computeBlocking(() -> TextExtractor.findTextAt(file, 40, TextContent.TextDomain.ALL)).toString());
  }

  @Test
  public void testXmlHtml(@TestDisposable Disposable disposable) {
    checkHtmlXml(true);

    Registry.get("grazie.html.concatenate.inline.tag.contents").setValue(false, disposable);
    EdtTestUtil.runInEdtAndWait(() -> codeInsightFixture.get().getPsiManager().dropPsiCaches());
    checkHtmlXml(false);
  }

  @PerformanceUnitTest
  @Test
  public void testLargeXmlPerformance() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String text = "<!DOCTYPE rules [\n" +
                  IntStreamEx.range(0, 1000).mapToObj(i -> "<!ENTITY pnct" + i + " \"x\">\n").joining() +
                  "]>\n" +
                  "<rules> content </rules><caret>";
    int offset1 = text.indexOf("content");
    int offset2 = text.indexOf("\n<!ENTITY");
    PsiFile file = myFixture.configureByText("a.xml", text);

    Benchmark
      .newBenchmark("text extraction", () -> ReadAction.run(() -> {
        assertEquals("content", TextExtractor.findTextAt(file, offset1, TextContent.TextDomain.ALL).toString());
        assertNull(TextExtractor.findTextAt(file, offset2, TextContent.TextDomain.ALL));
      }))
      .setup(() -> {
        EdtTestUtil.runInEdtAndWait(() -> {
          myFixture.type(' ');
          PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments(); // drop file caches
        });
      })
      .runAsStressTest()
      .start();
  }

  @PerformanceUnitTest
  @Test
  public void testLargeXmlWithUnclosedDoctypePerformance() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String text = "<!DOCTYPE rules [\n<!ENTITY some \"x\">\n<rules> " +
                  IntStreamEx.range(0, 10_000).mapToObj(i -> "<tag> content" + i + "</tag>\n").joining() +
                  " </rules>";
    PsiFile file = myFixture.configureByText("a.xml", text);

    Benchmark
      .newBenchmark("text extraction", () -> ReadAction.run(() -> {
        for (PsiElement element : SyntaxTraverser.psiTraverser(file)) {
          TextExtractor.findTextsAt(element, TextContent.TextDomain.ALL);
        }
      }))
      .setup(() -> {
        EdtTestUtil.runInEdtAndWait(() -> {
          myFixture.type(' ');
          PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments(); // drop file caches
        });
      })
      .runAsStressTest()
      .start();
  }

  private void checkHtmlXml(boolean inlineTagsSupported) {
    {
      TextContent text = extractText("a.html", "<b>abc</b>", 4);
      assertEquals(inlineTagsSupported ? "abc" : "|abc|", unknownOffsets(text));
      Assertions.assertArrayEquals(inlineTagsSupported ? new int[]{0, 3} : new int[0], text.markupOffsets());
    }
    assertEquals("|abc|", unknownOffsets(extractText("a.xml", "<b>abc</b>", 4)));

    {
      String text = "<b><![CDATA[\n   characters with markup\n]]>and without it</b>";
      assertEquals("characters with markup", unknownOffsets(extractText("a.xml", text, 22)));
      assertEquals("and without it|", unknownOffsets(extractText("a.xml", text, 45)));
    }

    assertEquals("abcd efg", unknownOffsets(extractText("a.xml", "<tag attr=\"abcd efg\"/>", 14)));
    assertEquals("comment", extractText("a.xml", "<!-- comment -->", 10).toString());

    assertEquals("top-level text", unknownOffsets(extractText("a.html", "top-level text", 2)));

    //nothing in HTML <code> tag
    assertNull(extractText("a.html", "<code>abc</code>def", 7));
    assertEquals("|def", unknownOffsets(extractText("a.html", "<code>abc</code>def", 18)));
    assertEquals(inlineTagsSupported ? "before | after" : "before|", unknownOffsets(extractText("a.html", "before <code>abc</code> after", 0)));
    assertEquals("|abc|", unknownOffsets(extractText("a.xml", "<code>abc</code>", 6)));

    assertEquals(inlineTagsSupported ? "before" : "before|", unknownOffsets(extractText("a.html", "before <pre>abc</pre> after", 0)));

    // exclude entities
    assertEquals(inlineTagsSupported ? "A | B\tC" : "|A | B|\t|C|",
                 unknownOffsets(extractText("a.html", "<b>A &amp; B &#9; C</b>", 4)));

    if (inlineTagsSupported) {
      String longHtml = "<body><a>Hello</a> <b>world</b><code>without code</code>!<div/>Another text.</body>";

      TextContent text = extractText("a.html", longHtml, 9);
      assertEquals("Hello world|!|", unknownOffsets(text));
      Assertions.assertArrayEquals(new int[]{0, 5, 6}, text.markupOffsets());

      assertEquals("|Another text.", unknownOffsets(extractText("a.html", longHtml, 70)));

      text = extractText("a.html", "<div>Hello <span>world</span>!</div>", 20);
      assertEquals("|Hello world!|", unknownOffsets(text));
      Assertions.assertArrayEquals(new int[]{6, 11}, text.markupOffsets());

      assertEquals("|Hello\nworld!|", unknownOffsets(extractText("a.html", "<div>\n  Hello\n  world!\n</div>", 20)));
      assertEquals("|def", unknownOffsets(extractText("a.html", "<div>abc</div>def", 16)));

      assertIterableEquals(List.of(new TextRange(5, 17)), extractText("a.html", "<div>Hello world!</div>", 10).getRangesInFile());
    }
  }

  @PerformanceUnitTest
  @Test
  public void testBuildingPerformance_concatenation() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String text = "<a/>b".repeat(10_000);
    String expected = "b".repeat(10_000);
    PsiFile file = myFixture.configureByText("a.xml", text);
    ReadAction.run(() -> {
      TextContentBuilder builder = TextContentBuilder.FromPsi.excluding(e -> e instanceof XmlTag);
      Benchmark.newBenchmark("TextContent building with concatenation", () -> {
        assertEquals(expected, builder.build(file, TextContent.TextDomain.PLAIN_TEXT).toString());
      }).runAsStressTest().start();
    });
  }

  @PerformanceUnitTest
  @Test
  public void testBuildingPerformance_removingIndents() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String text = "  b\n".repeat(10_000);
    String expected = "b\n".repeat(10_000).trim();
    PsiFile file = myFixture.configureByText("a.java", "/*\n" + text + "*/");
    ReadAction.run(() -> {
      PsiComment comment = assertInstanceOf(PsiComment.class, file.findElementAt(10));
      TextContentBuilder builder = TextContentBuilder.FromPsi.removingIndents(" ");
      Benchmark.newBenchmark("TextContent building with indent removing", () -> {
        assertEquals(expected, builder.build(comment, TextContent.TextDomain.COMMENTS).toString());
      }).runAsStressTest().start();
    });
  }

  @PerformanceUnitTest
  @Test
  public void testBuildingPerformance_removingHtml() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String text = "b<unknownTag>x</unknownTag>".repeat(10_000);
    String expected = "b".repeat(10_000);
    PsiFile file = myFixture.configureByText("a.java", "/**\n" + text + "*/");
    ReadAction.run(() -> {
      PsiDocComment comment = PsiTreeUtil.findElementOfClassAtOffset(file, 10, PsiDocComment.class, false);
      TextExtractor extractor = new JavaTextExtractor();
      Benchmark.newBenchmark("TextContent building with HTML removal", () -> {
        assertEquals(expected, assertThat(extractor.buildTextContentsTestAccessor(comment, TextContent.TextDomain.ALL)).singleElement().actual().toString());
      }).runAsStressTest().start();
    });
  }

  @PerformanceUnitTest
  @Test
  public void testBuildingPerformance_removingNbsp() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String text = "b&nbsp;".repeat(10_000);
    String expected = StringsKt.trim("b ".repeat(10_000)).toString();
    PsiFile file = myFixture.configureByText("a.md", text);
    ReadAction.run(() -> {
      var psi = PsiTreeUtil.findElementOfClassAtOffset(file, 10, MarkdownParagraph.class, false);
      TextExtractor extractor = new MarkdownTextExtractor();
      Benchmark.newBenchmark("TextContent building with nbsp removal", () -> {
        assertEquals(expected, ContainerUtil.getFirstItem(extractor.buildTextContentsTestAccessor(psi, TextContent.TextDomain.ALL)).toString());
      }).runAsStressTest().start();
    });
  }

  @PerformanceUnitTest
  @Test
  public void testBuildingPerformance_longTextFragment() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String line = "here's some relative long text that helps make this text fragment a bit longer than it could have been otherwise";
    String text = ("\n\n\n" + line).repeat(10_000);
    String expected = (line + "\n\n\n").repeat(10_000).trim();
    PsiFile file = myFixture.configureByText("a.java", "class C { String s = \"\"\"\n" + text + "\"\"\"; }");
    ReadAction.run(() -> {
      var literal = PsiTreeUtil.findElementOfClassAtOffset(file, 100, PsiLiteralExpression.class, false);
      var extractor = new JavaTextExtractor();
      Benchmark.newBenchmark("TextContent building from a long text fragment", () -> {
        assertEquals(expected, assertThat(extractor.buildTextContentsTestAccessor(literal, TextContent.TextDomain.ALL)).singleElement().actual().toString());
      }).runAsStressTest().start();
    });
  }

  @PerformanceUnitTest
  @Test
  public void testBuildingPerformance_complexPsi() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String link = "{@link foo.bar.goo1.goo2.goo3.goo4.goo5.goo6.goo7#zoo(x.x1.x2.x3,y.y1.y2.y3,z.z1.z2.z3)}";
    var text = "/** @return something if " + link.repeat(10_000) + " is not too expensive */";
    PsiFile file = myFixture.configureByText("a.java", text);
    ReadAction.run(() -> {
      TextExtractor extractor = new JavaTextExtractor();
      PsiElement tag = PsiTreeUtil.findElementOfClassAtOffset(file, text.indexOf("something"), PsiDocTag.class, false);
      Benchmark.newBenchmark("TextContent building from complex PSI", () -> {
        for (int i = 0; i < 10; i++) {
          TextContent content = assertThat(extractor.buildTextContentsTestAccessor(tag, TextContent.TextDomain.ALL)).singleElement().actual();
          assertEquals("something if  is not too expensive", content.toString());
        }
      }).runAsStressTest().start();
    });
  }


  @Test
  public void testCachingWorks(@TestDisposable Disposable disposable) {
    TextExtractor delegate = TextExtractor.EP.forLanguage(MarkdownLanguage.INSTANCE);
    var countingExtractor = new TextExtractor() {
      int count = 0;

      @Override
      protected @NotNull List<TextContent> buildTextContents(@NotNull PsiElement element,
                                                             @NotNull Set<TextContent.TextDomain> allowedDomains) {
        if (element instanceof MarkdownParagraph) {
          count++;
        }
        return delegate.buildTextContentsTestAccessor(element, allowedDomains);
      }
    };
    TextExtractor.EP.addExplicitExtension(MarkdownLanguage.INSTANCE, countingExtractor);
    Disposer.register(disposable, () -> TextExtractor.EP.removeExplicitExtension(MarkdownLanguage.INSTANCE, countingExtractor));

    PsiFile file = ReadAction.computeBlocking(() -> PsiFileFactory.getInstance(codeInsightFixture.get().getProject()).createFileFromText(
      "a.md", MarkdownFileType.INSTANCE,
      "[Before ![AltText](http://www.google.com.au/images/nav_logo7.png) after](http://google.com.au/)"));
    ReadAction.run(() -> {
      for (int i = 0; i <= file.getTextLength(); i++) {
        TextExtractor.findTextAt(file, i, TextContent.TextDomain.ALL);
      }
    });
    // should be invoked once, but allow some repetitions in case GC kicks in
    assertTrue(countingExtractor.count < 3, String.valueOf(countingExtractor.count));
  }

  private TextContent extractText(String fileName, String fileText, int offset) {
    return ReadAction.computeBlocking(() -> TextContentTestUtil.extractText(fileName, fileText, offset, codeInsightFixture.get().getProject()));
  }

  private List<TextContent> extractTexts(String fileName, String text, int offset, Class<? extends PsiElement> psi) {
    return ReadAction.computeBlocking(() -> {
      PsiFile file = TextContentTestUtil.createFile(fileName, text, codeInsightFixture.get().getProject());
      return TextExtractor.findTextsAt(PsiTreeUtil.findElementOfClassAtOffset(file, offset, psi, false), TextContent.TextDomain.ALL);
    });
  }
}
