/*
 * Copyright (c) 2000-2007 JetBrains s.r.o. All Rights Reserved.
 */

package com.intellij.framework.detection;

import com.intellij.facet.Facet;
import com.intellij.facet.FacetManager;
import com.intellij.facet.FacetTestFixture;
import com.intellij.facet.mock.MockFacet;
import com.intellij.facet.mock.MockFacetConfiguration;
import com.intellij.facet.mock.MockFacetType;
import com.intellij.facet.mock.MockSubFacetType;
import com.intellij.framework.detection.impl.FrameworkDetectionProcessor;
import com.intellij.ide.util.importProject.FrameworkDetectionInWizardContext;
import com.intellij.ide.util.importProject.ModuleDescriptor;
import com.intellij.ide.util.projectWizard.importSources.JavaModuleSourceRoot;
import com.intellij.mock.MockProgressIndicator;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static com.intellij.facet.FacetTestFixture.facetModuleFixture;
import static com.intellij.facet.FacetTestFixture.facetTestFixture;
import static com.intellij.framework.detection.FrameworkDetectionTestFixture.frameworkDetectionTestFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class FrameworkDetectionInWizardTest {
  private static final TestFixture<Module> moduleFixture = facetModuleFixture();
  private final TestFixture<FacetTestFixture> facetFixture = facetTestFixture(moduleFixture);
  private final TestFixture<FrameworkDetectionTestFixture> detectionFixture = frameworkDetectionTestFixture(facetFixture);

  @Test
  public void testDetectFacet() {
    doDetect("detectFacet");
    MockFacet facet = assertThat(getFacets()).singleElement().actual();
    assertNull(facet.getUnderlyingFacet());
    assertEquals("my-config1.xml", facet.getConfiguration().getData());
  }

  private Collection<MockFacet> getFacets() {
    FacetTestFixture myFixture = facetFixture.get();
    return FacetManager.getInstance(myFixture.getModule()).getFacetsByType(MockFacetType.ID);
  }

  @Test
  public void testDetectSubFacet() {
    FacetTestFixture myFixture = facetFixture.get();
    doDetect("detectSubFacet");
    final List<MockFacet> facets = new ArrayList<>(getFacets());
    assertEquals(2, facets.size());
    assertNotEquals(facets.get(0).getName(), facets.get(1).getName());

    final Facet<?> subFacet = assertThat(FacetManager.getInstance(myFixture.getModule()).getFacetsByType(MockSubFacetType.ID)).singleElement().actual();
    final Facet<?> parentFacet = subFacet.getUnderlyingFacet();
    assertNotNull(parentFacet);
    assertTrue(facets.contains(parentFacet));

    assertEquals("sub-my-config2.xml", ((MockFacetConfiguration)subFacet.getConfiguration()).getData());
  }

  private void doDetect(String testName) {
    FacetTestFixture myFixture = facetFixture.get();
    final String path = PathManagerEx.getTestDataPath() + File.separator + "facet" + File.separator + "detection" + File.separator + testName;
    final File root = new File(path);
    FrameworkDetectionProcessor processor = new FrameworkDetectionProcessor(new MockProgressIndicator(), new FrameworkDetectionInWizardContext() {
      @Override
      protected List<ModuleDescriptor> getModuleDescriptors() {
        final ModuleDescriptor descriptor = new ModuleDescriptor(root, JavaModuleType.getModuleType(), new JavaModuleSourceRoot(root, null, "java"));
        descriptor.setName(myFixture.getModule().getName());
        return Collections.singletonList(descriptor);
      }

      @NotNull
      @Override
      protected String getContentPath() {
        return FileUtil.toSystemIndependentName(path);
      }
    });
    final List<? extends DetectedFrameworkDescription> descriptions = processor.processRoots(Collections.singletonList(root));
    detectionFixture.get().setupFrameworks(descriptions);
  }
}
