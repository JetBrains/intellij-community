// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileEditor.impl.LoadTextUtil;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.registry.RegistryValue;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.encoding.EncodingProjectManager;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.createChildDirectory;
import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class CompilerEncodingServiceTest {
  private static final Charset WINDOWS_1251 = Charset.forName("windows-1251");
  private static final Charset WINDOWS_1252 = Charset.forName("windows-1252");

  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture = heavyJavaCodeInsightFixture("");
  private Project myProject;
  private Module myModule;

  @BeforeEach
  void setUp() {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    myProject = fixture.getProject();
    myModule = fixture.getModule();
    Registry.get("properties.file.encoding.legacy.support").setValue(false);
  }

  @AfterEach
  void tearDown() {
    Registry.get("properties.file.encoding.legacy.support").resetToDefault();
  }

  private Collection<Charset> projectDefaultPlus(Charset @NotNull ... charsets) {
    Set<Charset> result = new HashSet<>();
    result.add(getProjectDefault());
    result.addAll(Arrays.asList(charsets));
    return result;
  }

  @Test
  public void testDefaultEncoding() {
    assertThat(getService().getAllModuleEncodings(myModule)).containsExactlyInAnyOrder(getProjectDefault());
    assertEquals(getProjectDefault(), getService().getPreferredModuleEncoding(myModule));
  }

  @Test
  public void testJavaFileEncoding() {
    assertThat(getService().getAllModuleEncodings(myModule)).containsExactlyInAnyOrder(getProjectDefault());
    final VirtualFile file = createFile("A.java");
    assertEquals(getProjectDefault(), file.getCharset());
    assertThat(getService().getAllModuleEncodings(myModule)).containsExactlyInAnyOrder(getProjectDefault());
    EncodingProjectManager.getInstance(myProject).setEncoding(file, WINDOWS_1251);

    assertThat(getService().getAllModuleEncodings(myModule)).containsExactlyInAnyOrderElementsOf(projectDefaultPlus(WINDOWS_1251));
  }

  @Test
  public void testPropertiesEncodingTest() {
    final VirtualFile file = createFile("A.properties");
    assertEquals(UTF_8, file.getCharset());
    EncodingProjectManager.getInstance(myProject).setEncoding(file, WINDOWS_1251);

    assertThat(getService().getAllModuleEncodings(myModule)).containsExactlyInAnyOrder(getProjectDefault());
  }

  @SuppressWarnings({"TextBlockMigration", "NonAsciiCharacters"})
  @Test
  public void testPropertiesAutoEncoding() throws IOException {
    //
    final Ref<byte[]> content = Ref.create();
    final VirtualFile file = createFile("test.properties");
    WriteAction.run(() -> {
      content.set(("one=1\n" +
                   "two=2\n").getBytes(ISO_8859_1));
      file.setBinaryContent(content.get());
    });
    file.setCharset(null);
    assertEquals(UTF_8, file.getCharset());

    //
    WriteAction.run(() -> {
      content.set(ArrayUtil.mergeArrays(content.get(), ("three=3️⃣\n" +
                                                        "four=4️⃣\n").getBytes(UTF_8)));
      file.setBinaryContent(content.get());
    });
    file.setCharset(null);
    assertEquals(UTF_8, file.getCharset());

    //
    WriteAction.run(() -> {
      content.set(ArrayUtil.mergeArrays(content.get(), ("five=fünf\n" +
                                                        "six=sechs\n").getBytes(ISO_8859_1)));

      file.setBinaryContent(content.get());
    });
    file.setCharset(null);
    assertEquals(ISO_8859_1, file.getCharset());
  }

  @Test
  public void testBigPropertiesAutoEncoding() throws IOException {
    final VirtualFile file = createFile("test.properties");

    WriteAction.run(() -> {
      @SuppressWarnings("NonAsciiCharacters")
      byte[] bytes = "verifyEmail.tooltip=初回ログイン後またはアドレスの変更が送信された後に、ユーザーに自分の電子メールアドレスを確認するように要求します。\n"
        .repeat(64).getBytes(UTF_8);
      file.setBinaryContent(bytes);
    });

    LoadTextUtil.loadText(file, 1024);
    assertEquals(UTF_8, file.getCharset());
  }

  //TODO RC: Test is temporarily ignored because it relies on LoadTextUtil.loadText(file, length) to always set file
  // encoding even by partial content -> nowadays the method .loadText(file, length) only set encoding if file.length==length.
  // The test must be updated accordingly, and re-enabled afterwards.
  public void _testCheckEncodingStability() throws IOException {
    final VirtualFile file = createFile("test.properties");
    {
      byte[] bytes = """
        one=eins
        two=zwei
        three=drei
        four=vier
        """.getBytes(ISO_8859_1);
      WriteAction.run(() -> {
        file.setBinaryContent(bytes);
      });

      for (int i = 1; i < bytes.length; i++) {
        CharSequence text = LoadTextUtil.loadText(file, i);
        assertEquals(UTF_8,
                     file.getCharset(),
                     "Text encoding mismatch: expected UTF-8 the entire file. " +
                     "Found: " + file.getCharset() + " in part of content: '" + text + "'");
      }
    }

    // rewrite content
    {
      @SuppressWarnings("NonAsciiCharacters")
      byte[] bytes = """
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
        """.getBytes(ISO_8859_1);
      WriteAction.run(() -> {
        file.setBinaryContent(bytes);
      });

      for (int i = 1; i < bytes.length; i++) {
        CharSequence text = LoadTextUtil.loadText(file, i);
        assertEquals(ISO_8859_1,
                     file.getCharset(),
                     "Text encoding mismatch: expected ISO-8859-1 for the entire file. " +
                     "Found: " + file.getCharset() + " in part of content: '" + text + "'");
      }
    }
  }

  @Test
  public void testPropertiesEncodingFeatureFlagTest() {
    RegistryValue registryValue = Registry.get("properties.file.encoding.legacy.support");
    try {
      registryValue.setValue(true);
      final VirtualFile file = createFile("A.properties");
      assertEquals(ISO_8859_1, file.getCharset());
      EncodingProjectManager.getInstance(myProject).setEncoding(file, WINDOWS_1251);

      assertThat(getService().getAllModuleEncodings(myModule)).containsExactlyInAnyOrder(getProjectDefault());
    }
    finally {
      registryValue.resetToDefault();
    }
  }


  @Test
  public void testTwoJavaFilesWithDifferentEncodings() {
    final VirtualFile fileA = createFile("A.java");
    final VirtualFile fileB = createFile("B.java");
    assertEquals(getProjectDefault(), fileA.getCharset());
    assertEquals(getProjectDefault(), fileB.getCharset());
    EncodingProjectManager.getInstance(myProject).setEncoding(fileA, WINDOWS_1251);
    EncodingProjectManager.getInstance(myProject).setEncoding(fileB, WINDOWS_1252);

    assertThat(getService().getAllModuleEncodings(myModule)).containsExactlyInAnyOrderElementsOf(projectDefaultPlus(WINDOWS_1251, WINDOWS_1252));
  }

  @Test
  public void testJavaAndNonJavaFilesWithDifferentEncodings() {
    final VirtualFile fileA = createFile("A.java");
    final VirtualFile fileB = createFile("B.properties");
    assertEquals(getProjectDefault(), fileA.getCharset());
    assertEquals(UTF_8, fileB.getCharset());
    EncodingProjectManager.getInstance(myProject).setEncoding(fileA, WINDOWS_1251);
    EncodingProjectManager.getInstance(myProject).setEncoding(fileB, WINDOWS_1252);

    assertThat(getService().getAllModuleEncodings(myModule)).containsExactlyInAnyOrderElementsOf(projectDefaultPlus(WINDOWS_1251));
  }

  @Test
  public void testJavaAndNonJavaFilesWithDifferentEncodingsFeatureFlag() {
    RegistryValue registryValue = Registry.get("properties.file.encoding.legacy.support");
    try {
      registryValue.setValue(true);

      final VirtualFile fileA = createFile("A.java");
      final VirtualFile fileB = createFile("B.properties");
      assertEquals(getProjectDefault(), fileA.getCharset());
      assertEquals(ISO_8859_1, fileB.getCharset());
      EncodingProjectManager.getInstance(myProject).setEncoding(fileA, WINDOWS_1251);
      EncodingProjectManager.getInstance(myProject).setEncoding(fileB, WINDOWS_1252);

      assertThat(getService().getAllModuleEncodings(myModule)).containsExactlyInAnyOrderElementsOf(projectDefaultPlus(WINDOWS_1251));
    }
    finally {
      registryValue.resetToDefault();
    }
  }

  @Test
  public void testSourceRootEncodingDominatesOnFileEncoding() {
    final VirtualFile file = createFile("A.java");
    assertEquals(getProjectDefault(), file.getCharset());
    EncodingProjectManager.getInstance(myProject).setEncoding(file, WINDOWS_1251);
    assertThat(getService().getAllModuleEncodings(myModule)).containsExactlyInAnyOrderElementsOf(projectDefaultPlus(WINDOWS_1251));
    assertEquals(WINDOWS_1251, getService().getPreferredModuleEncoding(myModule));

    EncodingProjectManager.getInstance(myProject).setEncoding(file.getParent(), WINDOWS_1252);

    assertThat(getService().getAllModuleEncodings(myModule)).containsExactlyInAnyOrder(WINDOWS_1251, WINDOWS_1252);
    assertEquals(WINDOWS_1252, getService().getPreferredModuleEncoding(myModule));
  }

  @Test
  public void testUseContentRootEncodingIfEncodingForSourceRootIsNotSpecified() throws IOException {
    VirtualFile contentRoot = heavyFixture.get().createTempVirtualDir();
    PsiTestUtil.addContentRoot(myModule, contentRoot);
    VirtualFile srcDir = createChildDirectory(contentRoot, "src");
    PsiTestUtil.addSourceRoot(myModule, srcDir);
    EncodingProjectManager.getInstance(myProject).setEncoding(contentRoot, WINDOWS_1251);
    assertThat(getService().getAllModuleEncodings(myModule)).containsExactlyInAnyOrder(WINDOWS_1251);
  }

  private VirtualFile createFile(final String fileName) {
    try {
      final VirtualFile file = heavyFixture.get().createFile(fileName, "").getVirtualFile();
      assertNotNull(file);
      return file;
    }
    catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  @NotNull
  private Charset getProjectDefault() {
    return EncodingProjectManager.getInstance(myProject).getDefaultCharset();
  }

  private CompilerEncodingService getService() {
    return CompilerEncodingService.getInstance(myProject);
  }
}
