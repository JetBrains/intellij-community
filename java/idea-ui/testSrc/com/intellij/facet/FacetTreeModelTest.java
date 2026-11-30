// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package com.intellij.facet;

import com.intellij.facet.impl.ui.FacetTreeModel;
import com.intellij.facet.mock.MockFacetConfiguration;
import com.intellij.facet.mock.MockFacetType;
import com.intellij.openapi.module.Module;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.facet.FacetTestFixture.facetModuleFixture;
import static com.intellij.facet.FacetTestFixture.facetTestFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class FacetTreeModelTest {
  private static final TestFixture<Module> moduleFixture = facetModuleFixture();
  private final TestFixture<FacetTestFixture> facetFixture = facetTestFixture(moduleFixture);
  private FacetTreeModel myModel;

  @Test
  public void testTopLevelFacets() {
    FacetInfo f1 = create();
    FacetInfo f2 = create();
    FacetInfo f3 = create();

    assertThat(myModel.getTopLevelFacets()).containsExactly(f1, f2, f3);
    assertTrue(myModel.getChildren(f1).isEmpty());
    assertTrue(myModel.getChildren(f2).isEmpty());
    assertTrue(myModel.getChildren(f3).isEmpty());
    assertNull(myModel.getParent(f1));
    assertNull(myModel.getParent(f2));
    assertNull(myModel.getParent(f3));
    assertTrue(myModel.hasFacetOfType(null, MockFacetType.ID));
    assertFalse(myModel.hasFacetOfType(f1, MockFacetType.ID));

    assertSame(f2, myModel.findNearestFacet(f1));
    assertSame(f3, myModel.findNearestFacet(f2));
    assertSame(f2, myModel.findNearestFacet(f3));

    myModel.removeFacetInfo(f2);
    assertThat(myModel.getTopLevelFacets()).containsExactly(f1, f3);
    assertSame(f3, myModel.findNearestFacet(f1));
    assertSame(f1, myModel.findNearestFacet(f3));

    myModel.removeFacetInfo(f1);
    assertThat(myModel.getTopLevelFacets()).containsExactly(f3);
    assertNull(myModel.findNearestFacet(f3));
  }

  @Test
  public void testNestedFacets() {
    FacetInfo f1 = create();
    FacetInfo f1a = create(f1);
    FacetInfo f1b = create(f1);
    FacetInfo f1a1 = create(f1a);
    FacetInfo f2 = create();
    assertThat(myModel.getTopLevelFacets()).containsExactly(f1, f2);
    assertThat(myModel.getChildren(f1)).containsExactly(f1a, f1b);
    assertThat(myModel.getChildren(f1a)).containsExactly(f1a1);
    assertThat(myModel.getChildren(f2)).isEmpty();
    assertThat(myModel.getChildren(f1b)).isEmpty();

    assertNull(myModel.getParent(f1));
    assertNull(myModel.getParent(f2));
    assertSame(f1, myModel.getParent(f1a));
    assertSame(f1, myModel.getParent(f1b));
    assertSame(f1a, myModel.getParent(f1a1));

    assertTrue(myModel.hasFacetOfType(f1, MockFacetType.ID));
    assertSame(f1a, myModel.findNearestFacet(f1a1));
    assertSame(f1a, myModel.findNearestFacet(f1a1));
  }

  private FacetInfo create(FacetInfo underlying) {
    final FacetInfo info = new FacetInfo(MockFacetType.getInstance(), "239", new MockFacetConfiguration(), underlying);
    myModel.addFacetInfo(info);
    return info;
  }

  private FacetInfo create() {
    return create(null);
  }

  @BeforeEach
  public void setUp() {
    myModel = new FacetTreeModel();
  }
}
