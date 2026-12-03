// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.featureStatistics;

import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.ide.util.TipAndTrickBean;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import org.jdom.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ProductivityFeaturesTest {
  private static final String XML_FILE = "TestProductivityFeatures.xml";
  private static final String XML_FEATURE_ID = "testXmlFeature";
  private static final String XML_GROUP_ID = "testXmlGroup";
  private static final String XML_ACTION_ID = "TestXmlFeatureAction";
  private static final String PLATFORM_FEATURE_ID = "SearchEverywhere";

  private ProductivityFeaturesRegistry myRegistry;
  private FeatureUsageTracker myTracker;
  private Disposable myBeanDisposable;

  @BeforeEach
  void setUp(@TestDisposable Disposable testRootDisposable) {
    myRegistry = ProductivityFeaturesRegistry.getInstance();
    ((ProductivityFeaturesRegistryImpl)myRegistry).prepareForTest();
    myTracker = FeatureUsageTracker.getInstance();

    ServiceContainerUtil.registerExtension(ApplicationManager.getApplication(), ProductivityFeaturesProvider.EP_NAME, new TestProductivityFeatureProvider(), testRootDisposable);

    myBeanDisposable = Disposer.newDisposable(testRootDisposable, "productivityFeatures bean");
    registerBean(XML_FILE, myBeanDisposable);

    TipAndTrickBean tip = new TipAndTrickBean();
    tip.fileName = "TestTip.html";
    tip.setPluginDescriptor(PluginManagerCore.getPlugin(PluginManagerCore.CORE_ID));
    ServiceContainerUtil.registerExtension(ApplicationManager.getApplication(), TipAndTrickBean.EP_NAME, tip, testRootDisposable);
  }

  @AfterEach
  void tearDown() {
    if (myRegistry != null) {
      ((ProductivityFeaturesRegistryImpl)myRegistry).prepareForTest();
    }
    myRegistry = null;
    myTracker = null;
    myBeanDisposable = null;
  }

  private static void registerBean(String file, Disposable parentDisposable) {
    ProductivityFeaturesBean bean = new ProductivityFeaturesBean();
    bean.file = file;
    ServiceContainerUtil.registerExtension(ApplicationManager.getApplication(), ProductivityFeaturesBean.EP_NAME, bean, parentDisposable);
  }

  @Test
  public void testXmlFeatureLoadedFromBean() {
    FeatureDescriptor featureDescriptor = myRegistry.getFeatureDescriptor(XML_FEATURE_ID);
    assertNotNull(featureDescriptor, "all features: " + myRegistry.getFeatureIds());
    assertEquals(XML_GROUP_ID, featureDescriptor.getGroupId());
    assertNull(featureDescriptor.getProvider());
    assertNotNull(myRegistry.getGroupDescriptor(XML_GROUP_ID));
    assertSame(featureDescriptor, myRegistry.findFeatureByAction(XML_ACTION_ID));
  }

  @Test
  public void testXmlFeatureLoadedFromBeanWithLeadingSlash(@TestDisposable Disposable testRootDisposable) {
    Disposer.dispose(myBeanDisposable);
    registerBean("/" + XML_FILE, testRootDisposable);
    ((ProductivityFeaturesRegistryImpl)myRegistry).prepareForTest();

    assertNotNull(myRegistry.getFeatureDescriptor(XML_FEATURE_ID));
  }

  @Test
  public void testXmlFeatureRemovedWithBean() {
    assertNotNull(myRegistry.getFeatureDescriptor(XML_FEATURE_ID));

    Disposer.dispose(myBeanDisposable);

    assertNull(myRegistry.getFeatureDescriptor(XML_FEATURE_ID));
    assertNull(myRegistry.findFeatureByAction(XML_ACTION_ID));
    assertNotNull(myRegistry.getFeatureDescriptor(TestProductivityFeatureProvider.tipId));
    assertNotNull(myRegistry.getFeatureDescriptor(PLATFORM_FEATURE_ID));
  }

  @Test
  public void testPlatformFeaturesLoadedFromBean() {
    FeatureDescriptor featureDescriptor = myRegistry.getFeatureDescriptor(PLATFORM_FEATURE_ID);
    assertNotNull(featureDescriptor, "all features: " + myRegistry.getFeatureIds());
    assertNull(featureDescriptor.getProvider());
    assertSame(featureDescriptor, myRegistry.findFeatureByAction(PLATFORM_FEATURE_ID));
  }

  @Test
  public void testPrepareForTestReloadsFromExtensionPoints() {
    assertNotNull(myRegistry.getFeatureDescriptor(XML_FEATURE_ID));

    ((ProductivityFeaturesRegistryImpl)myRegistry).prepareForTest();
    assertNotNull(myRegistry.getFeatureDescriptor(XML_FEATURE_ID));
    assertSame(myRegistry.getFeatureDescriptor(XML_FEATURE_ID), myRegistry.findFeatureByAction(XML_ACTION_ID));

    Disposer.dispose(myBeanDisposable);
    assertNull(myRegistry.getFeatureDescriptor(XML_FEATURE_ID));
    assertNull(myRegistry.findFeatureByAction(XML_ACTION_ID));
  }

  @Test
  public void testAddFeature(){
    TestProductivityFeatureProvider provider = ProductivityFeaturesProvider.EP_NAME.findExtension(TestProductivityFeatureProvider.class);

    final FeatureDescriptor featureDescriptor = myRegistry.getFeatureDescriptor(TestProductivityFeatureProvider.tipId);
    assertNotNull(featureDescriptor, "App: "+ApplicationManager.getApplication()+"; provider: "+provider+
                  "; registry: "+myRegistry+";\n all features: "+myRegistry.getFeatureIds());
    assertEquals(TestProductivityFeatureProvider.groupId, featureDescriptor.getGroupId());
  }

  @Test
  public void testAddGroup(){
    final GroupDescriptor groupDescriptor = myRegistry.getGroupDescriptor(TestProductivityFeatureProvider.groupId);
    assertNotNull(groupDescriptor);
    assertEquals("test", groupDescriptor.getDisplayName());
  }

  @Test
  public void testTriggerFeatureUsed(){
    myTracker.triggerFeatureUsed(TestProductivityFeatureProvider.tipId);
    final FeatureDescriptor featureDescriptor = myRegistry.getFeatureDescriptor(TestProductivityFeatureProvider.tipId);
    assertEquals(1, featureDescriptor.getUsageCount());
  }

  @Test
  public void testTriggerFeatureShow(){
    myTracker.triggerFeatureShown(TestProductivityFeatureProvider.tipId);
    final FeatureDescriptor featureDescriptor = myRegistry.getFeatureDescriptor(TestProductivityFeatureProvider.tipId);
    assertEquals(1, featureDescriptor.getShownCount());
  }

  @Test
  public void testStatistics(){
    long current = System.currentTimeMillis();
    myTracker.triggerFeatureUsed(TestProductivityFeatureProvider.tipId);
    final FeatureDescriptor featureDescriptor = myRegistry.getFeatureDescriptor(TestProductivityFeatureProvider.tipId);
    assertTrue(current <= featureDescriptor.getLastTimeUsed());
  }

  @Test
  public void testStoredStatistics() {
    final FeatureDescriptor featureDescriptor = myRegistry.getFeatureDescriptor(TestProductivityFeatureProvider.tipId);
    Element featureStatistics = new Element("features");
    Element element = new Element("feature");
    element.setAttribute("id", TestProductivityFeatureProvider.tipId);
    element.setAttribute("count", "1");
    element.setAttribute("last-shown", String.valueOf(System.currentTimeMillis()));
    element.setAttribute("last-used", String.valueOf(System.currentTimeMillis()));
    element.setAttribute("average-frequency", "0");
    element.setAttribute("shown-count", "1");
    featureStatistics.addContent(element);
    ((FeatureUsageTrackerImpl)myTracker).loadState(featureStatistics);
    assertEquals(1, featureDescriptor.getUsageCount());
    assertEquals(1, featureDescriptor.getShownCount());
  }
}
