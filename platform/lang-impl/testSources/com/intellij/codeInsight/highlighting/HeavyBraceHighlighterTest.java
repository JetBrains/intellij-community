// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.highlighting;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.extensions.ExtensionPoint;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.platform.bazel.runfiles.BazelLabel;
import com.intellij.psi.PsiFile;
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageEditorUtil;
import com.intellij.psi.util.PsiUtilBase;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.FileBasedArgumentProvider;
import com.intellij.testFramework.FileBasedTestCaseHelper;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.common.BazelTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.Alarm;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ArgumentsSource;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/platform/lang-impl/testData/editor/heavyHighlighter")
public class HeavyBraceHighlighterTest implements FileBasedTestCaseHelper {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightModuleFixture(projectFixture);

  /**
   * {@link FileBasedArgumentProvider} finds this method by its name, and calls it on a new instance of the class.
   */
  private static @NotNull String getTestDataPath() {
    if (BazelTestUtil.isUnderBazelTest()) {
      var label = BazelLabel.Companion.fromString("@community//platform/lang-impl:testData");
      return BazelTestUtil.getFileFromBazelRuntime(label).toAbsolutePath().resolve("editor/heavyHighlighter").toString().concat("/");
    }
    return PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + "/platform/lang-impl/testData/editor/heavyHighlighter/";
  }

  @BeforeEach
  void setUp(@TestDisposable Disposable disposable) {
    codeInsightFixture.get().setTestDataPath(getTestDataPath());

    ExtensionPoint<HeavyBraceHighlighter> point = HeavyBraceHighlighter.EP_NAME.getPoint();
    point.registerExtension(new HeavyHighlighterSample(), disposable);
  }

  @Override
  public @Nullable String getFileSuffix(@NotNull String fileName) {
    return StringUtil.endsWith(fileName, ".txt") ? null : fileName;
  }

  @Override
  public @Nullable String getBaseName(@NotNull String fileAfterSuffix) {
    return StringUtil.endsWith(fileAfterSuffix, ".txt") ? fileAfterSuffix.substring(0, fileAfterSuffix.length() - 4) : null;
  }

  @ParameterizedTest(name = "{0}", quoteTextArguments = false)
  @ArgumentsSource(FileBasedArgumentProvider.class)
  public void testAction(String fileSuffix) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(fileSuffix);
    String result = EdtTestUtil.runInEdtAndGet(() -> getEditorTextWithHighlightedBraces(myFixture.getEditor(), myFixture.getFile()));
    PlatformTestUtil.assertSameLinesWithFile(getTestDataPath() + fileSuffix + ".txt", result);
  }

  /**
   * @see BraceHighlightingHandlerTest
   */
  public static String getEditorTextWithHighlightedBraces(@NotNull Editor editor, @NotNull PsiFile psiFile) {
    Editor hostEditor = InjectedLanguageEditorUtil.getTopLevelEditor(editor);
    List<Pair<Integer, String>> markers = new ArrayList<>();
    Alarm alarm = psiFile.getProject().getService(BackgroundHighlighter.class).alarm;
    Pair<TextRange, TextRange> match = HeavyBraceHighlighter.match(psiFile, editor.getCaretModel().getOffset());
    if (match != null) {
      FileType fileType = PsiUtilBase.getPsiFileAtOffset(psiFile, match.first.getStartOffset()).getFileType();

      new BraceHighlightingHandler(psiFile.getProject(), editor, alarm, psiFile)
        .highlightBraces(match.first, match.second, true, false, fileType);
    }
    RangeHighlighter[] highlighters = editor.getMarkupModel().getAllHighlighters();
    for (RangeHighlighter highlighter : highlighters) {
      if (highlighter.getLayer() == BraceHighlightingHandler.LAYER) {
        markers.add(Pair.create(highlighter.getStartOffset(), "<brace>"));
        markers.add(Pair.create(highlighter.getEndOffset(), "</brace>"));
      }
    }

    hostEditor.getCaretModel().getAllCarets().forEach(it -> markers.add(Pair.create(it.getOffset(), "<caret>")));

    StringBuilder result = new StringBuilder(hostEditor.getDocument().getCharsSequence());
    markers.stream()
      .sorted(Comparator.comparingInt(it -> -it.first))
      .forEach(it -> result.insert(it.first, it.second));
    return result.toString();
  }
}
