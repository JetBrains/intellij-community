// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.smartPointers;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.SmartPsiFileRange;
import com.intellij.psi.impl.source.PostprocessReformattingAspect;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.xml.XmlFile;
import com.intellij.psi.xml.XmlTag;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.SkipSlowTestLocally;
import com.intellij.testFramework.junit5.StressTestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import com.intellij.util.LocalTimeCounter;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@SkipSlowTestLocally
@PerformanceUnitTest
@StressTestApplication
@SuppressWarnings("deprecation")
public class SmartPsiElementPointersPerformanceTest {
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private SmartPointerManagerImpl getPointerManager() {
    return (SmartPointerManagerImpl)SmartPointerManager.getInstance(projectFixture.get());
  }

  private @NotNull PsiFile createFile(@NotNull String fileName, @NotNull String text) {
    FileType fileType = FileTypeManager.getInstance().getFileTypeByFileName(fileName);
    return PsiFileFactory.getInstance(projectFixture.get())
      .createFileFromText(fileName, fileType, text, LocalTimeCounter.currentTime(), true, false);
  }

  @NotNull
  private <T extends PsiElement> SmartPointerEx<T> createPointer(T element) {
    return (SmartPointerEx<T>)getPointerManager().createSmartPsiElementPointer(element);
  }

  @Test
  public void testLargeFileWithManyChangesPerformance() {
    runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(projectFixture.get(), () -> {
      String text = StringUtil.repeat("foo foo \n", 50000);
      PsiFile file = createFile("a.txt", text);
      final TextRange range = TextRange.from(10, 10);
      final SmartPsiFileRange pointer = getPointerManager().createSmartPsiFileRangePointer(file, range);

      final Document document = file.getViewProvider().getDocument();
      assertNotNull(document);

      WriteAction.run(() -> Benchmark.newBenchmark("smart pointer range update", () -> {
        for (int i = 0; i < 10000; i++) {
          document.insertString(i * 20 + 100, "x\n");
          assertFalse(PsiDocumentManager.getInstance(projectFixture.get()).isCommitted(document));
          assertEquals(range, pointer.getRange());
        }
      }).setup(() -> {
        document.setText(text);
        assertEquals(range, pointer.getRange());
      }).start(SmartPsiElementPointersPerformanceTest.class.getName() + ".testLargeFileWithManyChangesPerformance - smart pointer range update"));

      PsiDocumentManager.getInstance(projectFixture.get()).commitAllDocuments();
      assertEquals(range, pointer.getRange());
    }, null, null));
  }

  @Test
  public void testManyPsiChangesWithManySmartPointersPerformance() {
    runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(projectFixture.get(), () -> {
      String eachTag = "<a>\n" + StringUtil.repeat("   <a> </a>\n", 9) + "</a>\n";
      XmlFile file = (XmlFile)createFile("a.xml", "<root>\n" + StringUtil.repeat(eachTag, 500) + "</root>");
      List<XmlTag> tags = new ArrayList<>(PsiTreeUtil.findChildrenOfType(file.getDocument(), XmlTag.class));
      List<SmartPsiElementPointer<XmlTag>> pointers = ContainerUtil.map(tags, this::createPointer);
      ApplicationManager.getApplication().runWriteAction(() -> Benchmark.newBenchmark("smart pointer range update after PSI change", () -> {
        for (int i = 0; i < tags.size(); i++) {
          XmlTag tag = tags.get(i);
          SmartPsiElementPointer<XmlTag> pointer = pointers.get(i);
          assertEquals(tag.getName().length(), TextRange.create(pointer.getRange()).getLength());
          assertEquals(tag.getName().length(), TextRange.create(pointer.getPsiRange()).getLength());

          tag.setName("bar1" + (i % 10));
          assertEquals(tag.getName().length(), TextRange.create(pointer.getRange()).getLength());
          assertEquals(tag.getName().length(), TextRange.create(pointer.getPsiRange()).getLength());
        }
        PostprocessReformattingAspect.getInstance(projectFixture.get()).doPostponedFormatting();
      }).start(SmartPsiElementPointersPerformanceTest.class.getName() + ".testManyPsiChangesWithManySmartPointersPerformance - smart pointer range update after PSI change"));
    }, null, null));
  }

  @Test
  public void testManySmartPointersCreationDeletionPerformance() {
    runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(projectFixture.get(), () -> {
      String text = StringUtil.repeatSymbol(' ', 100000);
      PsiFile file = createFile("a.txt", text);

      Benchmark.newBenchmark("ManySmartPointersCreationDeletionPerformance", () -> {
        List<SmartPsiFileRange> pointers = new ArrayList<>();
        for (int i = 0; i < text.length() - 1; i++) {
          pointers.add(getPointerManager().createSmartPsiFileRangePointer(file, new TextRange(i, i + 1)));
        }
        Collections.shuffle(pointers);
        for (SmartPsiFileRange pointer : pointers) {
          getPointerManager().removePointer(pointer);
        }
      }).start(SmartPsiElementPointersPerformanceTest.class.getName() + ".testManySmartPointersCreationDeletionPerformance - ManySmartPointersCreationDeletionPerformance");
    }, null, null));
  }
}
