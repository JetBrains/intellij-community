// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.i18n;

import com.intellij.lang.properties.UnsupportedCharacterInspection;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.LanguageLevelProjectExtension;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.encoding.EncodingManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.encoding.EncodingProjectManager;
import com.intellij.openapi.vfs.encoding.EncodingProjectManagerImpl;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.lang.annotations.Language;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSourceRootCodeInsightFixture;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSharedModuleProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class UnsupportedCharacterInspectionTest {
  private static final TestFixture<Project> projectFixture = javaSharedModuleProjectFixture();

  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaSourceRootCodeInsightFixture(projectFixture, PathManager.getHomePath());

  @BeforeEach
  void setUp() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new UnsupportedCharacterInspection());
    myFixture.addClass("""
      package java.util;
      public class ResourceBundle {
        public static ResourceBundle getBundle(String baseName) { return null; }
        public String getString(String key) { return null; }
      }
    """);
    Registry.get("properties.file.encoding.legacy.support").setValue(false);
  }

  @AfterEach
  void tearDown() {
    Registry.get("properties.file.encoding.legacy.support").resetToDefault();
    var encodingManager = (EncodingProjectManagerImpl)EncodingProjectManager.getInstance(projectFixture.get());
    runInEdtAndWait(() -> {
      for (VirtualFile file : encodingManager.getAllMappings().keySet()) {
        encodingManager.setEncoding(file, null);
      }
    });
    encodingManager.setNative2AsciiForPropertiesFiles(null, false);
    encodingManager.setDefaultCharsetForPropertiesFiles(null, null);
    javaVersion(LanguageLevel.JDK_1_6);
  }

  @Test
  public void testJava8WithConversion() throws IOException {
    javaVersion(LanguageLevel.JDK_1_8);

    PsiFile javaFile = addClass("Test.java", """
      import java.util.*;
      public final class Test {
        public static void main(String[] args) {
          String value = ResourceBundle.getBundle("test").getString(<weak_warning descr="Unsupported characters for the charset 'ISO-8859-1'">"<caret>key1"</weak_warning>);
        }
      }
      """);

    PsiFile props = addFile("test.properties", "key1=Java + ☕");
    fileEncoding(props, StandardCharsets.UTF_8);
    propertiesEncoding(props, null);

    checkHighlighting(javaFile);
    applyFix("Convert to escape sequences");
    checkFile(props, "key1=Java + \\u2615");
  }

  @Test
  public void testJava8WithNative2Ascii() {
    javaVersion(LanguageLevel.JDK_1_8);

    PsiFile javaFile = addClass("Test.java", """
      import java.util.*;
      public final class Test {
        public static void main(String[] args) {
          String value = ResourceBundle.getBundle("test").getString("<caret>key1");
        }
      }
      """);

    PsiFile props = addFile("test.properties", "key1=Java + ☕");
    EncodingProjectManager.getInstance(projectFixture.get()).setNative2AsciiForPropertiesFiles(props.getVirtualFile(), true);
    runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());

    fileEncoding(props, StandardCharsets.UTF_8);
    propertiesEncoding(props, null);

    checkHighlighting(javaFile);
  }

  @Test
  public void testJava8PlusConstantWithConversion() throws IOException {
    javaVersion(LanguageLevel.JDK_1_8);

    PsiFile javaFile = addClass("Test.java", """
      import java.util.*;
      public final class Test {
        private static final String KEY = <weak_warning descr="Unsupported characters for the charset 'ISO-8859-1'">"<caret>key1"</weak_warning>;
        public static void main(String[] args) {
          String value = ResourceBundle.getBundle("test").getString(KEY);
        }
      }
      """);

    PsiFile props = addFile("test.properties", "key1=Java + ☕");
    fileEncoding(props, StandardCharsets.UTF_8);
    propertiesEncoding(props, null);

    checkHighlighting(javaFile);
    applyFix("Convert to escape sequences");
    checkFile(props, "key1=Java + \\u2615");
  }

  @Test
  public void testJava9NoConversionNeeded() {
    javaVersion(LanguageLevel.JDK_1_9);

    PsiFile javaFile = addClass("Test.java", """
      import java.util.*;
      public final class Test {
        public static void main(String[] args) {
          String value = ResourceBundle.getBundle("test").getString("<caret>key1");
        }
      }
      """);

    PsiFile props = addFile("test.properties", "key1=Java + ☕");
    fileEncoding(props, StandardCharsets.UTF_8);
    propertiesEncoding(props, null);

    checkHighlighting(javaFile);
  }

  @Test
  public void testJava8WithCustomizedEncoding() {
    javaVersion(LanguageLevel.JDK_1_8);

    PsiFile javaFile = addClass("Test.java", """
      import java.util.*;
      public final class Test {
        public static void main(String[] args) {
          String value = ResourceBundle.getBundle("test").getString("<caret>key1");
        }
      }
      """);

    PsiFile props = addFile("test.properties", "key1=Java + ☕");
    fileEncoding(props, StandardCharsets.US_ASCII);
    propertiesEncoding(props, null);

    checkHighlighting(javaFile);
  }

  @Test
  public void testJava8WithCustomizedEncoding2() {
    javaVersion(LanguageLevel.JDK_1_8);

    PsiFile javaFile = addClass("Test.java", """
      import java.util.*;
      public final class Test {
        public static void main(String[] args) {
          String value = ResourceBundle.getBundle("test").getString("<caret>key1");
        }
      }
      """);

    PsiFile props = addFile("test.properties", "key1=Java + ☕");
    fileEncoding(props, StandardCharsets.UTF_8);
    propertiesEncoding(props, StandardCharsets.UTF_8);

    checkHighlighting(javaFile);
  }

  @Test
  public void testJava8NoConversionNeeded() {
    javaVersion(LanguageLevel.JDK_1_8);

    PsiFile javaFile = addClass("Test.java", """
      import java.util.*;
      public final class Test {
        public static void main(String[] args) {
          String value = ResourceBundle.getBundle("test").getString("<caret>key1");
        }
      }
      """);

    PsiFile props = addFile("test.properties", "key1=Java + Coffee");
    fileEncoding(props, StandardCharsets.UTF_8);
    propertiesEncoding(props, null);

    checkHighlighting(javaFile);
  }

  private static void javaVersion(LanguageLevel jdk) {
    var ext = LanguageLevelProjectExtension.getInstance(projectFixture.get());
    runInEdtAndWait(() -> WriteAction.run(() -> ext.setLanguageLevel(jdk)));
  }

  private static void fileEncoding(PsiFile file, Charset charset) {
    EncodingManager.getInstance().setEncoding(file.getVirtualFile(), charset);
  }

  private static void propertiesEncoding(PsiFile file, Charset charset) {
    EncodingManager.getInstance().setDefaultCharsetForPropertiesFiles(file.getVirtualFile(), charset);
  }

  @SuppressWarnings("SameParameterValue")
  private PsiFile addClass(String fileName, @Language("JAVA") String fileContent) {
    return codeInsightFixture.get().configureByText(fileName, fileContent);
  }

  @SuppressWarnings("SameParameterValue")
  private PsiFile addFile(String fileName, String fileContent) {
    return codeInsightFixture.get().configureByText(fileName, fileContent);
  }

  private void checkHighlighting(PsiFile file) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    runInEdtAndWait(() -> myFixture.openFileInEditor(file.getVirtualFile()));
    myFixture.checkHighlighting(true, false, true);
  }

  @SuppressWarnings("SameParameterValue")
  private void applyFix(String fixName) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.launchAction(myFixture.findSingleIntention(fixName));
  }

  @SuppressWarnings("SameParameterValue")
  private static void checkFile(PsiFile file, String expectedContent) throws IOException {
    assertEquals(expectedContent, ReadAction.computeBlocking(() -> file.getText()));
  }
}
