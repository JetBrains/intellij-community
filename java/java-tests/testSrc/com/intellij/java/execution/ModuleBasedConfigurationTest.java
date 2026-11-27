// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.execution;

import com.intellij.JavaTestUtil;
import com.intellij.execution.configurations.ModuleBasedConfiguration;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.roots.DependencyScope;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ModuleBasedConfigurationTest {
  private final TestFixture<ConfigurationTestFixture> fixture =
    configurationTestFixture(ConfigurationTestFixture.Options.configuration().withTestDataPath(JavaTestUtil.getJavaTestDataPath()));
  private ConfigurationTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
    myFixture.addModule("module1");
    myFixture.addModule("module2");
    myFixture.addModule("module3");
  }

  @Test
  public void testOriginalModule() {
    ModuleRootModificationUtil.addDependency(myFixture.getModule1(), myFixture.getModule2(), DependencyScope.TEST, true);
    ModuleRootModificationUtil.addDependency(myFixture.getModule2(), myFixture.getModule3(), DependencyScope.TEST, false);
    assertTrue(ModuleBasedConfiguration.canRestoreOriginalModule(myFixture.getModule1(), new Module[] {myFixture.getModule2()}));
    assertTrue(ModuleBasedConfiguration.canRestoreOriginalModule(myFixture.getModule1(), new Module[] {myFixture.getModule3()}));

    //not exported but on the classpath
    myFixture.addModule("module4");
    ModuleRootModificationUtil.addDependency(myFixture.getModule3(), myFixture.getModule4(), DependencyScope.TEST, false);
    assertTrue(ModuleBasedConfiguration.canRestoreOriginalModule(myFixture.getModule1(), new Module[] {myFixture.getModule4()}));

    myFixture.addModule("module5");
    assertFalse(ModuleBasedConfiguration.canRestoreOriginalModule(myFixture.getModule1(), new Module[] {myFixture.getModule(4)}));

    assertFalse(ModuleBasedConfiguration.canRestoreOriginalModule(myFixture.getModule2(), new Module[] {myFixture.getModule1()}));
  }
}
