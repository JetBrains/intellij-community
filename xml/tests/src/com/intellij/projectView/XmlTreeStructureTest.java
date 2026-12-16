// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.projectView;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.ide.structureView.StructureViewBuilder;
import com.intellij.ide.structureView.StructureViewModel;
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder;
import com.intellij.ide.util.treeView.AbstractTreeNode;
import com.intellij.ide.util.treeView.AbstractTreeStructure;
import com.intellij.ide.util.treeView.smartTree.SmartTreeStructure;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiManager;
import com.intellij.psi.xml.XmlFile;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ProjectViewTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class XmlTreeStructureTest {
  private static final String TEST_DIRECTORY_NAME = "xmlStructureView";

  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<Module> moduleFixture = moduleFixture(projectFixture, TEST_DIRECTORY_NAME, null);
  private final TestFixture<Path> contentPathFixture = tempPathFixture();

  private VirtualFile myContentRoot;

  @BeforeEach
  void setUp() throws IOException {
    Project project = projectFixture.get();
    Module module = moduleFixture.get();
    Path testDataDir = Path.of(PlatformTestUtil.getCommunityPath(), "xml/tests/testData/projectView", TEST_DIRECTORY_NAME);
    Path contentPath = contentPathFixture.get().resolve(TEST_DIRECTORY_NAME);
    NioFiles.copyRecursively(testDataDir, contentPath);
    myContentRoot = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(contentPath);
    assertNotNull(myContentRoot, contentPath.toString());
    ModuleRootModificationUtil.updateModel(module, model -> model.addContentEntry(myContentRoot));
    IndexingTestUtil.waitUntilIndexesAreReady(project);
  }

  @Test
  public void testXmlStructureView() {
    doTest("file1.xml", """
      XmlFile:file1.xml
       XmlTag:root
        XmlTag:a
         XmlTag:a
          XmlTag:b
          XmlTag:text
      """
    );

  }

  @Test
  public void testDtdStructureView() {
    doTest("file1.dtd", """
      XmlFile:file1.dtd
       book
       draft
       final
       helpset (file:required, path:required)
       myplugin (url:implied, version:implied)
       price
      """);
    doTest("file2.dtd", """
      XmlFile:file2.dtd
       HTMLlat1
       nbsp
      """);
  }

  @Test
  public void testDtdStructureViewInXml() {
    final String fileName = "file2.xml";
    final String s = """
      XmlFile:file2.xml
       body
       supplements
       title
       XmlTag:title
      """;
    doTest(fileName, s);
  }

  @Test
  public void testHtmlCustomRegions() {
    doTest(
      "HtmlCustomRegions.html",
      """
        HtmlFile:HtmlCustomRegions.html
         Region 'A'
          HtmlTag:div
          HtmlTag:div
         Region 'B'
          HtmlTag:ul
           Region 'C'
            HtmlTag:li
            HtmlTag:li
           HtmlTag:li
         HtmlTag:div
        """);
  }

  private void doTest(final String fileName, final String s) {
    Project project = projectFixture.get();
    ReadAction.runBlocking(() -> {
      PsiDirectory contentDirectory = PsiManager.getInstance(project).findDirectory(myContentRoot);
      XmlFile xmlFile = (XmlFile)contentDirectory.findFile(fileName);
      VirtualFile virtualFile = xmlFile.getVirtualFile();
      final StructureViewBuilder structureViewBuilder =
        StructureViewBuilder.getProvider().getStructureViewBuilder(virtualFile.getFileType(), virtualFile, project);
      StructureViewModel viewModel = ((TreeBasedStructureViewBuilder)structureViewBuilder).createStructureViewModel(null);

      try {
        AbstractTreeStructure structure = new SmartTreeStructure(project, viewModel);
        checkNavigatability(structure.getRootElement());
        ProjectViewTestUtil.assertStructureEqual(structure, s, null);
      }
      finally {
        Disposer.dispose(viewModel);
      }
    });
  }

  private static void checkNavigatability(final Object _element) {
    AbstractTreeNode element = (AbstractTreeNode)_element;
    assertTrue(element.canNavigate());
    for(Object c:element.getChildren()) checkNavigatability(c);
  }
}
