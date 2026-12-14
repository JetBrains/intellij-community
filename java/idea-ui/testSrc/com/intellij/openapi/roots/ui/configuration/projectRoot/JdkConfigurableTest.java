// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.ui.configuration.projectRoot;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.SimpleJavaSdkType;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.navigation.History;
import com.intellij.ui.navigation.Place;
import com.intellij.util.SystemProperties;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class JdkConfigurableTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  @Test
  public void testRenameUpdatesEditableSdkBeforeApply() {
    EdtTestUtil.runInEdtAndWait(() -> {
      var project = projectFixture.get();
      var originalName = "sdkEditorTest-" + UUID.randomUUID();
      var newName = originalName + "-renamed";
      var sdkTable = ProjectJdkTable.getInstance(project);
      var sdk = SimpleJavaSdkType.getInstance().createJdk(originalName, SystemProperties.getJavaHome());
      ApplicationManager.getApplication().runWriteAction(() -> sdkTable.addJdk(sdk));

      try {
        var model = new ProjectSdksModel();
        model.reset(project);
        var editableSdk = model.findSdk(originalName);
        assertNotNull(editableSdk);
        assertNotSame(sdk, editableSdk);

        var history = new History(new Place.Navigator() {
        });
        var configurable = new JdkConfigurable(editableSdk, model, () -> {
        }, history, project);
        try {
          configurable.setDisplayName(newName);

          assertEquals(newName, editableSdk.getName());
          assertSame(editableSdk, model.findSdk(newName));
          assertNull(model.findSdk(originalName));
          assertEquals(originalName, sdk.getName());
          assertTrue(configurable.isModified());

          configurable.apply();
          model.apply();

          assertEquals(newName, sdk.getName());
        }
        catch (ConfigurationException e) {
          throw new RuntimeException(e);
        }
        finally {
          configurable.disposeUIResources();
        }
      }
      finally {
        ApplicationManager.getApplication().runWriteAction(() -> sdkTable.removeJdk(sdk));
      }
    });
  }
}
