// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.compiler;

import com.intellij.compiler.CompilerConfiguration;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.compiler.CompilerMessage;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.groovy.compiler.rt.GroovyRtConstants;
import org.jetbrains.jps.incremental.groovy.JpsGroovycRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public abstract class GroovycTestBase extends GroovyCompilerTest {
  @Test
  public void testNavigateFromStubToSource() {
    getFixture().addFileToProject("a.groovy", "class Groovy3 { InvalidType type }").getVirtualFile();
    getFixture().addClass("class Java4 extends Groovy3 {}");

    final Optional<CompilerMessage> msg = make().stream().filter(it -> it.getMessage().contains("InvalidType")).findFirst();
    assertTrue(msg.isPresent());
    assertNotNull(msg.get().getVirtualFile());

    EdtTestUtil.runInEdtAndWait(() -> {
        ApplicationManager.getApplication().runWriteAction(() -> {
          try { msg.get().getVirtualFile().delete(this); }
          catch (IOException e) { throw new RuntimeException(e); }
        });
    });

    List<CompilerMessage> messages = make();
    assertNotNull(messages);
    final Optional<CompilerMessage> msg2 = messages.stream().filter(it -> it.getMessage().contains("InvalidType")).findFirst();
    assertTrue(msg2.isPresent());
    assertNotNull(msg2.get().getVirtualFile());

    assertTrue(ReadAction.compute(() -> {
        return getFixture()
          .findClass("Groovy3")
          .equals(GroovyStubNotificationProvider.findClassByStub(getProject(), msg2.get().getVirtualFile()));
    }));
  }

  @Test
  public void testConfigScript(@TempDir Path tempDir) throws IOException {
    File script = FileUtil.createTempFile(tempDir.toFile(), "configScriptTest", ".groovy", true);
    FileUtil.writeToFile(script, "import groovy.transform.*; withConfig(configuration) { ast(CompileStatic) }");

    GroovyCompilerConfiguration.getInstance(getProject()).setConfigScript(script.getPath());

    getFixture().addFileToProject("a.groovy", "class A { int s = 'foo' }");
    GroovyCompilerFixture.shouldFail(make());
  }

  @Test
  public void testUserLevelDiagnosticForMissingDependencyOfGroovyAll() {
    getFixture().addFileToProject("Bar.groovy", """
      import groovy.util.logging.Commons
      @Commons
      class Bar {}
    """);
    CompilerMessage msg = assertThat(make()).singleElement().actual();
    String message = msg.getMessage();
    assertTrue(message.contains("Please"), message);
    assertTrue(message.contains("org.apache.commons.logging.Log"), message);
  }

@Test
public void testCircularDependencyWithInProcessClassLoadingResolving() throws IOException {
    PsiFile groovyFile = getFixture().addFileToProject("mix/GroovyClass.groovy", """
      package mix
      @groovy.transform.CompileStatic
      class GroovyClass {
          JavaClass javaClass
          String bar() {
              return javaClass.foo()
          }
      }
    """);
    getFixture().addFileToProject("mix/JavaClass.java", """
        package mix;
        public class JavaClass {
            GroovyClass groovyClass;
            public String foo() {
                return "foo";
            }
        }
    """);

    final var configuration = CompilerConfiguration.getInstance(getProject());
    configuration.setBuildProcessVMOptions(
      configuration.getBuildProcessVMOptions() + " -D" + JpsGroovycRunner.GROOVYC_IN_PROCESS + "=true -D" + GroovyRtConstants.GROOVYC_ASM_RESOLVING_ONLY + "=false"
    );
  assertThat(make()).as("Expected zero compilation errors").isEmpty();

    touch(groovyFile.getVirtualFile());

    List<CompilerMessage> messages = make();
    
    /* since only groovy file is changed, its class file is deleted, but javac isn't called (JavaBuilder.compile returns early), so 
       GroovyClass.class file from the generated stub isn't produced, and the classloader failed to load JavaClass during compilation of
       GroovyClass. After chunk rebuild is requested, javac is called so it compiles the stub and groovyc finishes successfully.  
     */
  assertEquals(chunkRebuildMessage("Groovy compiler"), ContainerUtil.map(messages, CompilerMessage::getMessage));
  }

  @Override
  protected List<String> chunkRebuildMessage(String builder) {
    return new ArrayList<>(Arrays.asList("Builder \"" + builder + "\" requested rebuild of module chunk \"mainModule\""));
  }

}
