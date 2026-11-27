// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.impl.cache.TodoCacheManager;
import com.intellij.psi.impl.cache.impl.todo.TodoIndex;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.python.sdk.backend.PythonInterpreterExtKt;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.indexing.FileBasedIndex;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.stubs.PyModuleNameIndex;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.IDE
@Layers.Functional
public class PyIndexingTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  public static final String TEST_DIRECTORY = "indexing/";

  @BeforeEach
  void setUp() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(false);
    myFixture.copyDirectoryToProject(TEST_DIRECTORY + testName, "");
    myFixture.configureFromTempProjectFile("a.py");
  }

  @Test
  public void testModuleNameIndex() {
    final Collection<String> modules = ReadAction.computeBlocking(() -> PyModuleNameIndex.getAllKeys(py.get().getFixture().getProject()));
    assertThat(modules).contains("ModuleNameIndex_foo");
    assertThat(modules).contains("ModuleNameIndex_bar");
    assertThat(modules).doesNotContain("__init__");
    assertThat(modules).doesNotContain("ModuleNameIndex_baz");
  }

  private static List<VirtualFile> getTodoFiles(@NotNull Project project) {
    List<VirtualFile> files = new ArrayList<>();
    ReadAction.runBlocking(() -> {
      TodoCacheManager.getInstance(project).processFilesWithTodoItems(psi -> {
        files.add(psi.getVirtualFile());
        return true;
      });
    });
    return files;
  }

  @Test
  public void testTodoIndexInLibs() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String libraryWithTodoName = "numbers.py";

    py.get().runWithAdditionalFileInLibDir(
      libraryWithTodoName,
      "# TODO: this should be updated",
      (_) -> {
        final List<VirtualFile> indexFiles = getTodoFiles(myFixture.getProject());

        // project file in the TodoIndex
        assertTrue(indexFiles.stream().anyMatch((x) -> "a.py".equals(x.getName())));

        // no library files in the TodoIndex
        assertFalse(indexFiles.stream().anyMatch((x) -> libraryWithTodoName.equals(x.getName())));

        final Module module = myFixture.getModule();
        final PythonInterpreter interpreter = py.get().getPythonInterpreter();
        assertNotNull(interpreter);

        final VirtualFile libDir = PythonInterpreterExtKt.stdlibLibDirectory(interpreter);

        ModuleRootModificationUtil.addContentRoot(module, libDir);
        try {
          // mock sdk doesn't fire events
          FileBasedIndex.getInstance().requestRebuild(TodoIndex.NAME);
          EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllEventsInIdeEventQueue());
          ReadAction.runBlocking(() -> FileBasedIndex.getInstance().ensureUpToDate(TodoIndex.NAME, myFixture.getProject(), null));
          final List<VirtualFile> updatedIndexFiles = getTodoFiles(myFixture.getProject());
          // but if it is added as a content root - it should be in the TodoIndex
          assertTrue(updatedIndexFiles.stream().anyMatch((x) -> libraryWithTodoName.equals(x.getName())));
        }
        finally {
          ModuleRootModificationUtil.updateModel(module, model -> {
            for (ContentEntry entry : model.getContentEntries()) {
              if (libDir.equals(entry.getFile())) {
                model.removeContentEntry(entry);
              }
            }
          });
        }
      }
    );
  }
}
