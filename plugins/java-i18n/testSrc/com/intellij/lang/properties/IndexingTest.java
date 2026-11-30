// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.properties;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileEditor.impl.LoadTextUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.testFramework.DynamicPluginTestUtilsKt;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.indexing.FileBasedIndex;
import com.intellij.util.indexing.FileBasedIndexExtension;
import com.intellij.util.indexing.FileContent;
import com.intellij.util.indexing.ID;
import com.intellij.util.indexing.SingleEntryIndexer;
import com.intellij.util.io.DataExternalizer;
import com.intellij.util.io.EnumeratorIntegerDescriptor;
import com.intellij.util.io.EnumeratorStringDescriptor;
import com.intellij.util.io.KeyDescriptor;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSharedModuleProjectFixture;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSourceRootCodeInsightFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.disposableFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class IndexingTest {
  //noinspection NonAsciiCharacters
  private static final String PROPERTIES_TEXT = """
    one=eins
    two=zwei
    three=drei
    four=vier
    five=fünf
    six=sechs
    seven=sieben
    eight=acht
    nine=neun
    ten=zehn
    """;

  private static final TestFixture<Project> projectFixture = javaSharedModuleProjectFixture();

  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaSourceRootCodeInsightFixture(projectFixture, PathManager.getHomePath());
  private final TestFixture<Disposable> disposableFixture = disposableFixture();

  @Test
  public void testInfiniteIndexingWithUnstableEncoding() throws IOException {
    Disposable testRootDisposable = disposableFixture.get();
    List<Class<? extends SimplePropertyFileIndexer>> indexers =
      List.of(SimpleFirstPropertyFileIndexer.class, SimpleSecondPropertyFileIndexer.class, SimpleThirdPropertyFileIndexer.class);
    for (Class<? extends SimplePropertyFileIndexer> indexer : indexers) {
      Disposable disposable = runInEdtAndGet(() -> DynamicPluginTestUtilsKt.loadExtensionWithText(
        "<fileBasedIndex implementation=\"" + indexer.getName() + "\"/>", "com.intellij"));
      Disposer.register(testRootDisposable, disposable);
    }

    int filesCount = 20; // see: ChangedFilesCollector.MIN_CHANGES_TO_PROCESS_ASYNC
    VirtualFile file = runInEdtAndGet(() -> WriteAction.compute(() -> {
      VirtualFile observedFile = createPropertiesFile("test.properties");
      observedFile.setCharset(StandardCharsets.ISO_8859_1);
      for (int i = 1; i < filesCount; i++) {
        createPropertiesFile("test_" + i + ".properties");
      }
      return observedFile;
    }));

    runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get());

    String charsetName = StandardCharsets.ISO_8859_1.name();
    ReadAction.run(() -> {
      assertIndexedValue(file, SimpleFirstPropertyFileIndexer.class, charsetName);
      assertIndexedValue(file, SimpleSecondPropertyFileIndexer.class, PROPERTIES_TEXT);
      assertIndexedValue(file, SimpleThirdPropertyFileIndexer.class, charsetName);
    });
  }

  private VirtualFile createPropertiesFile(String fileName) throws IOException {
    VirtualFile file = codeInsightFixture.get().createFile(fileName, "");
    file.setBinaryContent(PROPERTIES_TEXT.getBytes(StandardCharsets.ISO_8859_1));
    return file;
  }

  private static void assertIndexedValue(VirtualFile file, Class<? extends SimplePropertyFileIndexer> indexer, String expected) {
    ID<Integer, String> id = FileBasedIndexExtension.EXTENSION_POINT_NAME.findExtensionOrFail(indexer).getName();
    assertEquals(List.of(expected), List.copyOf(FileBasedIndex.getInstance().getFileData(id, file, projectFixture.get()).values()), id.getName());
  }

  private static abstract class SimplePropertyFileIndexer extends FileBasedIndexExtension<Integer, String> {
    private static final Object LOCK = new Object();

    @Override
    public @NotNull SingleEntryIndexer<String> getIndexer() {
      return new SingleEntryIndexer<>(true) {
        @Override
        protected String computeValue(@NotNull FileContent inputData) {
          synchronized (LOCK) {
            return compute(inputData);
          }
        }
      };
    }

    abstract String compute(@NotNull FileContent inputData);

    @Override
    public @NotNull DataExternalizer<String> getValueExternalizer() {
      return EnumeratorStringDescriptor.INSTANCE;
    }

    @Override
    public int getVersion() {
      return 1;
    }

    @Override
    public FileBasedIndex.@NotNull InputFilter getInputFilter() {
      return file -> file.getName().endsWith(".properties");
    }

    @Override
    public @NotNull KeyDescriptor<Integer> getKeyDescriptor() {
      return EnumeratorIntegerDescriptor.INSTANCE;
    }

    @Override
    public boolean dependsOnFileContent() {
      return true;
    }
  }

  public static class SimpleFirstPropertyFileIndexer extends SimplePropertyFileIndexer {
    private final ID<Integer, String> id = ID.create("test.encoding.text.indexer.first");

    @Override
    String compute(@NotNull FileContent inputData) {
      VirtualFile file = inputData.getFile();
      LoadTextUtil.loadText(file, 8);
      return file.getCharset().name();
    }

    @Override
    public @NotNull ID<Integer, String> getName() {
      return id;
    }
  }

  public static class SimpleSecondPropertyFileIndexer extends SimplePropertyFileIndexer {
    private final ID<Integer, String> id = ID.create("test.encoding.text.indexer.second");

    @Override
    String compute(@NotNull FileContent inputData) {
      return LoadTextUtil.loadText(inputData.getFile()).toString();
    }

    @Override
    public @NotNull ID<Integer, String> getName() {
      return id;
    }
  }

  public static class SimpleThirdPropertyFileIndexer extends SimplePropertyFileIndexer {
    private final ID<Integer, String> id = ID.create("test.encoding.text.indexer.third");

    @Override
    String compute(@NotNull FileContent inputData) {
      return inputData.getFile().getCharset().name();
    }

    @Override
    public @NotNull ID<Integer, String> getName() {
      return id;
    }
  }
}
