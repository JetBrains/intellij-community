// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.framework.detection;

import com.intellij.facet.Facet;
import com.intellij.facet.FacetManager;
import com.intellij.facet.FacetTestFixture;
import com.intellij.facet.mock.MockFacet;
import com.intellij.facet.mock.MockFacetConfiguration;
import com.intellij.facet.mock.MockFacetDetector;
import com.intellij.facet.mock.MockFacetType;
import com.intellij.facet.mock.MockSubFacetType;
import com.intellij.framework.detection.impl.FacetBasedDetectedFrameworkDescription;
import com.intellij.framework.detection.impl.FrameworkDetectionManager;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.testFramework.DynamicPluginTestUtilsKt;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.intellij.facet.FacetTestFixture.facetModuleFixture;
import static com.intellij.facet.FacetTestFixture.facetTestFixture;
import static com.intellij.framework.detection.FrameworkDetectionTestFixture.frameworkDetectionTestFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.disposableFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class FrameworkDetectionTest {
  private final TestFixture<Module> moduleFixture = facetModuleFixture();
  private final TestFixture<FacetTestFixture> facetFixture = facetTestFixture(moduleFixture);
  private final TestFixture<Disposable> testRootDisposable = disposableFixture().dependsOn(facetFixture);
  private final TestFixture<FrameworkDetectionTestFixture> detectionFixture = frameworkDetectionTestFixture(facetFixture, "testDynamicDetector");
  private VirtualFile myTestDir;
  private FrameworkDetectionManager myDetectionManager;

  @Test
  public void testDetect() {
    final VirtualFile file = createFrameworkConfig("my-config.xml");
    final MockFacetConfiguration configuration = assertFrameworkDetectedIn(file);
    assertEquals("my-config.xml", configuration.getData());
  }

  @Test
  public void testWrongExtension() {
    createFrameworkConfig("my-config.txt");
    assertNoFrameworksDetected();
  }

  @Test
  public void testWrongName() {
    createFrameworkConfig("name.xml");
    assertNoFrameworksDetected();
  }

  @Test
  public void testWrongContent() {
    createFile("my-config.xml", "<aaa />");
    assertNoFrameworksDetected();
  }

  @Test
  public void testRevertDetected() {
    final VirtualFile file = createFrameworkConfig("my-config.xml");
    assertFrameworkDetectedIn(file);

    VfsTestUtil.clearContent(file);
    assertNoFrameworksDetected();
  }

  @Test
  public void testDynamicDetector() {
    VirtualFile file = createFrameworkConfig("my-config.xml");
    assertNoFrameworksDetected();

    EdtTestUtil.runInEdtAndWait(() -> Disposer.register(testRootDisposable.get(), DynamicPluginTestUtilsKt.loadExtensionWithText(
      "<framework.detector implementation=\"" + MockFacetDetector.class.getName() + "\"/>",
      "com.intellij")));

    assertFrameworkDetectedIn(file);
  }

  @Test
  public void testCreateFacet() {
    FacetTestFixture myFixture = facetFixture.get();
    createFrameworkConfig("my-config.xml");
    detectionFixture.get().setupFrameworks(detect());
    final MockFacet facet = assertThat(FacetManager.getInstance(myFixture.getModule()).getFacetsByType(MockFacetType.ID)).singleElement().actual();
    assertTrue(facet.isInitialized());
    assertTrue(facet.isConfigured());
    assertEquals("my-config.xml", facet.getConfiguration().getData());
  }

  @Test
  public void testCreateFacetAfterDetectionManually() {
    final VirtualFile file = createFrameworkConfig("my-config.xml");
    assertFrameworkDetectedIn(file);
    createMockFacet("my-config.xml");
    assertNoFrameworksDetected();
  }

  @Test
  public void testDetectTwoFacets() {
    final VirtualFile file1 = createFrameworkConfig("my-config1.xml");
    final VirtualFile file2 = createFrameworkConfig("my-config2.xml");
    final List<? extends DetectedFrameworkDescription> descriptions = detect();
    assertEquals(2, descriptions.size());

    VfsTestUtil.clearContent(file1);
    assertFrameworkDetectedIn(file2);

    VfsTestUtil.clearContent(file2);
    assertNoFrameworksDetected();
  }

  @Test
  public void testDetectFacetWithTwoConfigFiles() {
    final VirtualFile file1 = createFrameworkConfig("dir1/my-config.xml");
    final VirtualFile file2 = createFrameworkConfig("dir2/my-config.xml");
    assertFrameworkDetectedIn(file1, file2);

    VfsTestUtil.clearContent(file1);
    assertFrameworkDetectedIn(file2);

    VfsTestUtil.deleteFile(file2);
    assertNoFrameworksDetected();
  }

  @Test
  public void testDetectFacetAndSubFacet() {
    FacetTestFixture myFixture = facetFixture.get();
    createFrameworkConfig("my-config.xml");
    createFrameworkConfig("sub-my-config.xml");
    final List<? extends DetectedFrameworkDescription> descriptions = detect();
    assertEquals(2, descriptions.size());
    detectionFixture.get().setupFrameworks(descriptions);
    final MockFacet facet = assertThat(FacetManager.getInstance(myFixture.getModule()).getFacetsByType(MockFacetType.ID)).singleElement().actual();
    final Facet subFacet = assertThat(FacetManager.getInstance(myFixture.getModule()).getFacetsByType(MockSubFacetType.ID)).singleElement().actual();
    assertSame(facet, subFacet.getUnderlyingFacet());
    assertEquals("my-config.xml", facet.getConfiguration().getData());
    assertEquals("sub-my-config.xml", ((MockFacetConfiguration)subFacet.getConfiguration()).getData());
  }

  @Test
  public void testDoNotDetectSubFacetWithoutUnderlyingFacet() {
    createFrameworkConfig("sub-my-config.xml");
    assertNoFrameworksDetected();

    final VirtualFile file = createFrameworkConfig("my-config.xml");
    assertEquals(2, detect().size());

    VfsTestUtil.clearContent(file);
    assertNoFrameworksDetected();
  }

  @Test
  public void testRevertSubFacetDetection() {
    final VirtualFile file1 = createFrameworkConfig("my-config.xml");
    final VirtualFile file2 = createFrameworkConfig("sub-my-config.xml");
    assertEquals(2, detect().size());
    VfsTestUtil.clearContent(file2);
    assertFrameworkDetectedIn(file1);
  }

  @Test
  public void testDetectSubFacet() {
    FacetTestFixture myFixture = facetFixture.get();
    final MockFacet facet = createMockFacet("my-config.xml");
    final VirtualFile file = createFrameworkConfig("sub-my-config.xml");
    final MockFacetConfiguration configuration = assertFrameworkDetectedIn(file);
    assertEquals("sub-my-config.xml", configuration.getData());
    detectionFixture.get().setupFrameworks(detect());
    final Facet subFacet = assertThat(FacetManager.getInstance(myFixture.getModule()).getFacetsByType(MockSubFacetType.ID)).singleElement().actual();
    assertSame(facet, subFacet.getUnderlyingFacet());
  }

  @Test
  public void testTwoFacetsWithSubFacets() {
    createFrameworkConfig("my-config1.xml");
    createFrameworkConfig("my-config2.xml");
    createFrameworkConfig("sub-my-config1.xml");
    createFrameworkConfig("sub-my-config2.xml");
    assertEquals(4, detect().size());
  }

  @Test
  public void testNotDetectInExcludedDir() {
    FacetTestFixture myFixture = facetFixture.get();
    final VirtualFile dir = VfsTestUtil.createDir(myTestDir, "excluded");
    PsiTestUtil.addExcludedRoot(myFixture.getModule(), dir);
    createFrameworkConfig("excluded/my-config.xml");
    assertNoFrameworksDetected();
  }

  @Test
  public void testDirectoryExcludedFromDetection() {
    FacetTestFixture myFixture = facetFixture.get();
    DetectionExcludesConfiguration.getInstance(myFixture.getProject()).addExcludedFile(VfsTestUtil.createDir(myTestDir, "exc"), null);
    createFrameworkConfig("exc/my-config.xml");
    assertNoFrameworksDetected();
  }

  @Test
  public void testFrameworkExcludedFromDetection() {
    FacetTestFixture myFixture = facetFixture.get();
    DetectionExcludesConfiguration.getInstance(myFixture.getProject()).addExcludedFramework(FacetBasedFrameworkDetector.createFrameworkType(MockFacetType.getInstance()));
    createFrameworkConfig("my-config.xml");
    assertNoFrameworksDetected();
  }

  @Test
  public void testExcludeFromDetectionHonorFrameworkType() {
    FacetTestFixture myFixture = facetFixture.get();
    DetectionExcludesConfiguration.getInstance(myFixture.getProject()).addExcludedFramework(FacetBasedFrameworkDetector.createFrameworkType(MockSubFacetType.getInstance()));
    final VirtualFile file = createFrameworkConfig("my-config.xml");
    assertFrameworkDetectedIn(file);
  }

  private MockFacet createMockFacet(String fileName) {
    FacetTestFixture myFixture = facetFixture.get();
    MockFacet facet = WriteAction.computeAndWait(() -> FacetManager.getInstance(myFixture.getModule()).addFacet(MockFacetType.getInstance(), "f", null));
    facet.getConfiguration().setData(fileName);
    return facet;
  }

  @BeforeEach
  public void setUp(@TempDir Path tempDir) throws IOException {
    FacetTestFixture myFixture = facetFixture.get();
    VirtualFile testDir = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(tempDir.toRealPath());
    assertNotNull(testDir);
    PsiTestUtil.addSourceContentToRoots(myFixture.getModule(), testDir);
    myTestDir = testDir;
    myDetectionManager = FrameworkDetectionManager.getInstance(myFixture.getProject());
  }

  private void assertNoFrameworksDetected() {
    ReadAction.runBlocking(() -> myDetectionManager.runDetection());
    assertThat(getDetectedFrameworks()).isEmpty();
  }

  private List<? extends DetectedFrameworkDescription> getDetectedFrameworks() {
    return ReadAction.computeBlocking(() -> myDetectionManager.getDetectedFrameworks());
  }

  private MockFacetConfiguration assertFrameworkDetectedIn(VirtualFile... files) {
    final List<? extends DetectedFrameworkDescription> frameworks = detect();
    final DetectedFrameworkDescription description = assertThat(frameworks).singleElement().actual();
    Assertions.<VirtualFile>assertThat(description.getRelatedFiles()).containsExactlyInAnyOrder(files);
    return assertInstanceOf(MockFacetConfiguration.class, assertInstanceOf(FacetBasedDetectedFrameworkDescription.class, description).getConfiguration());
  }

  private List<? extends DetectedFrameworkDescription> detect() {
    ReadAction.runBlocking(() -> myDetectionManager.runDetection());
    return getDetectedFrameworks();
  }

  private VirtualFile createFrameworkConfig(String filePath) {
    return createFile(filePath, MockFacetDetector.ROOT_TAG);
  }

  private VirtualFile createFile(String filePath, final String text) {
    return VfsTestUtil.createFile(myTestDir, filePath, text);
  }
}
