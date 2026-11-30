/*
 * Copyright 2000-2012 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.uiDesigner.make;

import com.intellij.compiler.CompilerTestFixture;
import com.intellij.compiler.artifacts.ArtifactsTestFixture;
import com.intellij.compiler.server.CompileServerPlugin;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.testFramework.ExtensionTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.uiDesigner.GuiDesignerConfiguration;
import com.intellij.uiDesigner.core.AbstractLayout;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.util.List;

import static com.intellij.compiler.CompilerTestFixture.assertOutput;
import static com.intellij.compiler.CompilerTestFixture.fs;
import static com.intellij.compiler.CompilerTestFixture.getOutputDir;
import static com.intellij.compiler.CompilerTestFixtureKt.compilerTestFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class UiDesignerExternalBuildTest {
  private final TestFixture<CompilerTestFixture> compilerFixture = compilerTestFixture();
  private CompilerTestFixture myFixture;
  private ArtifactsTestFixture myArtifacts;

  @BeforeEach
  void setUpFixture() {
    myFixture = compilerFixture.get();
    myArtifacts = myFixture.getArtifacts();
  }

  //IDEA-94779
  @Test
  public void testCopyFormsRuntimeToArtifact() throws IOException {
    VirtualFile file = myFixture.createFile("src/A.java", "class A{}");
    VirtualFile srcRoot = file.getParent();
    Module module = myFixture.addModule("a", srcRoot);
    Artifact a = myArtifacts.addArtifact(myArtifacts.root().module(module));
    myFixture.make(a);
    assertOutput(a, fs().file("A.class"));

    copyClassWithForm(srcRoot);
    myFixture.make(a);
    File outputDir = VfsUtilCore.virtualToIoFile(getOutputDir(a));
    assertTrue(new File(outputDir, "A.class").exists());
    assertTrue(new File(outputDir, "B.class").exists());

    assertTrue(new File(outputDir, AbstractLayout.class.getName().replace('.', '/') + ".class").exists());
  }

  @Test
  public void testRecompileFormOnFormFileRecompilation() throws IOException {
    VirtualFile javaFileWithoutForm = myFixture.createFile("src/A.java", "class A{}");
    VirtualFile srcRoot = javaFileWithoutForm.getParent();
    copyClassWithForm(srcRoot);
    VirtualFile javaFile = srcRoot.findChild("B.java");
    assertNotNull(javaFile);
    VirtualFile formFile = srcRoot.findChild("B.form");
    assertNotNull(formFile);

    GuiDesignerConfiguration.getInstance(myFixture.getProject()).COPY_FORMS_RUNTIME_TO_OUTPUT = false;
    Module module = myFixture.addModule("a", srcRoot);
    myFixture.make(module);

    myFixture.compile(true, javaFileWithoutForm).assertGenerated("A.class");
    myFixture.compile(true, javaFile).assertGenerated("B.class");
    myFixture.compile(true, formFile).assertGenerated("B.class");
  }

  private static void copyClassWithForm(VirtualFile srcRoot) throws IOException {
    File dir = PathManagerEx.findFileUnderCommunityHome("plugins/ui-designer/testData/build/copyFormsRuntimeToArtifact");
    FileUtil.copyDir(dir, VfsUtilCore.virtualToIoFile(srcRoot));
    srcRoot.refresh(false, false);
  }
  
  @Test
  public void testDisableAndEnableSwingUiDesignerPlugin() throws IOException {
    VirtualFile javaFileWithoutForm = myFixture.createFile("src/A.java", "class A{}");
    VirtualFile srcRoot = javaFileWithoutForm.getParent();
    copyClassWithForm(srcRoot);
    Module module = myFixture.addModule("a", srcRoot);
    myFixture.make(module);
    assertFalse(isInstrumented(module, "A.class"));
    assertTrue(isInstrumented(module, "B.class"));

    List<CompileServerPlugin> withoutUiDesigner = ContainerUtil.filter(CompileServerPlugin.EP_NAME.getExtensionList(), e -> !e.getClasspath().contains("intellij.java.guiForms.jps.jar"));
    Disposable disableUiDesigner = Disposer.newDisposable();
    try {
      ExtensionTestUtil.maskExtensions(CompileServerPlugin.EP_NAME, withoutUiDesigner, disableUiDesigner);

      myFixture.make(module);
      assertFalse(isInstrumented(module, "B.class"));
    }
    finally {
      Disposer.dispose(disableUiDesigner);
    }

    /* currently it's necessary to change something to skip fast up-to-date check; in production, enabling/disabling UI Designer plugin 
       requires restart, so this won't be a problem; however, it would be better to automatically skip fast up-to-date check if the set
       of enabled instrumenters changes
    */
    myFixture.changeFile(javaFileWithoutForm, "class A{ void foo(){} }");
    
    myFixture.make(module);
    assertTrue(isInstrumented(module, "B.class"));
  }

  private static boolean isInstrumented(Module module, String outputFileRelativePath) throws IOException {
    File file = new File(getOutputDir(module), outputFileRelativePath);
    String text = FileUtil.loadFile(file);
    return text.contains("$$$setupUI$$$");
  }
}
