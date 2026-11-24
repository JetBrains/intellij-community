/*
 * Copyright 2000-2017 JetBrains s.r.o.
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
package com.intellij.ide.codeStyleSettings;

import com.intellij.application.options.CodeStyle;
import com.intellij.application.options.codeStyle.CodeStyleSchemesModel;
import com.intellij.application.options.codeStyle.CodeStyleSchemesModelListener;
import com.intellij.psi.codeStyle.CodeStyleScheme;
import com.intellij.psi.codeStyle.CodeStyleSchemes;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.psi.codeStyle.CodeStyleSettingsManager;
import com.intellij.psi.impl.source.codeStyle.CodeStyleSchemeImpl;
import com.intellij.psi.impl.source.codeStyle.CodeStyleSchemesImpl;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class CodeStyleSchemesModelTest extends CodeStyleTestCase {
  private CodeStyleSchemesModel myModel;
  private CodeStyleScheme myDefaultScheme;

  @Override
  protected void setUp() throws Exception {
    super.setUp();
    CodeStyle.dropTemporarySettings(getProject());
    myModel = new CodeStyleSchemesModel(getProject());
    myDefaultScheme = CodeStyleSchemes.getInstance().getDefaultScheme();
  }

  @Override
  protected void tearDown() throws Exception {
    try {
      for (CodeStyleScheme scheme : myModel.getSchemes().toArray(new CodeStyleScheme[0])) {
        if (myModel.canDeleteScheme(scheme)) {
          myModel.removeScheme(scheme);
        }
        else if (myModel.canResetScheme(scheme)) {
          myModel.restoreDefaults(scheme);
        }
      }
      CodeStyleScheme projectScheme = myModel.getProjectScheme();
      ((CodeStyleSchemeImpl)projectScheme).setCodeStyleSettings(CodeStyle.createTestSettings());
      myModel.selectScheme(myDefaultScheme, null);
      myModel.apply();
    }
    catch (Throwable e) {
      addSuppressedException(e);
    }
    finally {
      super.tearDown();
    }
  }

  public void testDefaults() {
    CodeStyleScheme defaultScheme = myModel.getSelectedScheme();
    assertEquals(CodeStyleScheme.DEFAULT_SCHEME_NAME, defaultScheme.getName());
    assertEquals(CodeStyle.createTestSettings(), defaultScheme.getCodeStyleSettings());
    assertFalse(myModel.isSchemeListModified());
    assertFalse(myModel.isUsePerProjectSettings());
  }

  public void testCopyToIde() {
    CodeStyleScheme projectScheme = myModel.getProjectScheme();
    myModel.selectScheme(projectScheme, null);
    assertEquals(CodeStyleScheme.PROJECT_SCHEME_NAME, myModel.getSelectedScheme().getName());
    CodeStyleSettings settings = myModel.getCloneSettings(projectScheme);
    settings.setDefaultRightMargin(66);
    CodeStyleScheme newScheme = myModel.exportProjectScheme("New Scheme");
    assertEquals(66, newScheme.getCodeStyleSettings().getDefaultRightMargin());
    assertNotSame(projectScheme.getCodeStyleSettings(), newScheme.getCodeStyleSettings());
  }

  public void testCopyToProject() {
    myModel.selectScheme(myModel.getProjectScheme(), null);
    assertTrue(myModel.isUsePerProjectSettings());
    myModel.apply();

    CodeStyleSettings defaultSettings = CodeStyle.createTestSettings();
    CodeStyleScheme projectScheme = myModel.getProjectScheme();
    assertEquals(defaultSettings.getDefaultRightMargin(), projectScheme.getCodeStyleSettings().getDefaultRightMargin());
    CodeStyleScheme scheme = myModel.createNewScheme("New Scheme", myModel.getSelectedScheme());
    CodeStyleSettings settings = scheme.getCodeStyleSettings();
    settings.setDefaultRightMargin(66);
    myModel.copyToProject(scheme);
    CodeStyleSettings currentSettings = CodeStyle.getSettings(getProject());
    assertEquals(66, currentSettings.getDefaultRightMargin());
  }

  public void testDiffersFromDefault() {
    CodeStyleScheme scheme = myModel.getSelectedScheme();
    CodeStyleSettings settings = myModel.getCloneSettings(scheme);
    assertFalse(myModel.differsFromDefault(scheme));
    settings.setDefaultRightMargin(66);
    assertTrue(myModel.differsFromDefault(scheme));
    myModel.reset();
    assertFalse(myModel.differsFromDefault(scheme));
  }

  public void testVisualGuidesDifferFromDefault() {
    CodeStyleScheme scheme = myModel.getSelectedScheme();
    CodeStyleSettings settings = myModel.getCloneSettings(scheme);
    assertFalse(myModel.differsFromDefault(scheme));
    settings.setDefaultSoftMargins(Arrays.asList(100,150));
    assertTrue(myModel.differsFromDefault(scheme));
    myModel.reset();
    assertFalse(myModel.differsFromDefault(scheme));
  }

  public void testListOrder() {
    CodeStyleScheme scheme1 = myModel.createNewScheme("New Scheme", myModel.getSelectedScheme());
    CodeStyleScheme scheme2 = myModel.createNewScheme("Another Scheme", myModel.getSelectedScheme());
    myModel.addScheme(scheme1, false);
    myModel.addScheme(scheme2, false);
    List<CodeStyleScheme> schemes = myModel.getAllSortedSchemes();
    StringBuilder sb = new StringBuilder();
    for (CodeStyleScheme scheme : schemes) {
      if (sb.length() > 0) sb.append('\n');
      sb.append(scheme.getName());
    }
    assertEquals(
      """
        Project
        Default
        Another Scheme
        New Scheme""",

      sb.toString()
    );
  }

  public void testReset() {
    CodeStyleScheme newScheme = myModel.createNewScheme("New Scheme", myModel.getSelectedScheme());
    myModel.addScheme(newScheme, false);
    CodeStyleSettings newSettings = myModel.getCloneSettings(newScheme);
    assertNotNull(newSettings);
    CodeStyleSettings before = myModel.getCloneSettings(myDefaultScheme);
    before.setDefaultRightMargin(66);
    assertEquals(3, myModel.getSchemes().size());
    myModel.reset();
    CodeStyleSettings after = myModel.getCloneSettings(myDefaultScheme);
    assertSame(CodeStyleSettings.getDefaults().getDefaultRightMargin(), after.getDefaultRightMargin());
    assertSame(before, after);
    assertEquals(2, myModel.getSchemes().size());
  }

  public void testNewModelLoadsSchemesAtFirstUse() {
    CodeStyleSchemesModel model = new CodeStyleSchemesModel(getProject());
    assertFalse(model.isLoaded());
    assertFalse(model.isUsePerProjectSettings());
    assertFalse(model.isSchemeListModified());
    assertFalse(model.containsModifiedCodeStyleSettings());
    assertFalse(model.isLoaded());

    assertTrue(model.getSchemes().contains(myDefaultScheme));
    assertTrue(model.isLoaded());
    assertFalse(model.isUsePerProjectSettings());
    assertFalse(model.isSchemeListModified());
    assertFalse(model.containsModifiedCodeStyleSettings());
  }

  public void testNewModelReadsUsePerProjectSettings() {
    CodeStyleSettingsManager settingsManager = CodeStyleSettingsManager.getInstance(getProject());
    boolean wasUsingPerProjectSettings = settingsManager.USE_PER_PROJECT_SETTINGS;
    settingsManager.USE_PER_PROJECT_SETTINGS = true;
    try {
      CodeStyleSchemesModel model = new CodeStyleSchemesModel(getProject());
      assertFalse(model.isLoaded());
      assertTrue(model.isUsePerProjectSettings());
      assertFalse(model.isSchemeListModified());
      assertFalse(model.isLoaded());

      assertTrue(model.getSchemes().contains(myDefaultScheme));
      assertTrue(model.isLoaded());
      assertTrue(model.isUsePerProjectSettings());
      assertFalse(model.isSchemeListModified());
    }
    finally {
      settingsManager.USE_PER_PROJECT_SETTINGS = wasUsingPerProjectSettings;
    }
  }

  public void testNewModelShowsSchemeAddedBeforeFirstUse() {
    CodeStyleSchemesModel model = new CodeStyleSchemesModel(getProject());
    CodeStyleScheme addedScheme = new CodeStyleSchemeImpl("Added Before First Use", false, myDefaultScheme);
    try {
      CodeStyleSchemesImpl.getSchemeManager().addScheme(addedScheme);
      assertFalse(model.isLoaded());
      assertTrue(model.getSchemes().contains(addedScheme));
      assertTrue(model.isLoaded());
    }
    finally {
      CodeStyleSchemesImpl.getSchemeManager().removeScheme(addedScheme);
    }
  }

  public void testResetOfNewModelLoadsSchemesAndFiresEvents() {
    CodeStyleSchemesModel model = new CodeStyleSchemesModel(getProject());
    AtomicInteger schemeListEvents = new AtomicInteger();
    AtomicInteger currentSchemeEvents = new AtomicInteger();
    model.addListener(new CodeStyleSchemesModelListener() {
      @Override
      public void schemeListChanged() {
        schemeListEvents.incrementAndGet();
      }

      @Override
      public void currentSchemeChanged(Object source) {
        currentSchemeEvents.incrementAndGet();
      }
    });

    assertFalse(model.isLoaded());
    model.reset();
    assertTrue(model.isLoaded());
    assertEquals(1, schemeListEvents.get());
    assertEquals(1, currentSchemeEvents.get());
    assertTrue(model.getSchemes().contains(myDefaultScheme));

    model.reset();
    assertEquals(2, schemeListEvents.get());
    assertEquals(2, currentSchemeEvents.get());
  }

  public void testConcurrentFirstUseReturnsSameCloneSettings() throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(8);
    CountDownLatch ready = new CountDownLatch(8);
    CountDownLatch start = new CountDownLatch(1);
    CodeStyleSchemesModel model = new CodeStyleSchemesModel(getProject());
    try {
      List<Future<CodeStyleSettings>> futures = new ArrayList<>();
      for (int i = 0; i < 8; i++) {
        futures.add(executor.submit(() -> {
          ready.countDown();
          if (!start.await(30, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Timed out waiting to start");
          }
          return model.getCloneSettings(myDefaultScheme);
        }));
      }

      assertTrue("Workers did not become ready", ready.await(30, TimeUnit.SECONDS));
      start.countDown();
      CodeStyleSettings cloneSettings = null;
      for (Future<CodeStyleSettings> future : futures) {
        CodeStyleSettings loadedCloneSettings = future.get(30, TimeUnit.SECONDS);
        if (cloneSettings == null) {
          cloneSettings = loadedCloneSettings;
          assertNotNull(cloneSettings);
        }
        else {
          assertSame(cloneSettings, loadedCloneSettings);
        }
      }
      assertTrue(model.isLoaded());
    }
    finally {
      start.countDown();
      executor.shutdownNow();
    }
  }

  public void testFailedFirstUseCanRetry() {
    FailingScheme failingScheme = addFailingScheme();
    try {
      CodeStyleSchemesModel model = new CodeStyleSchemesModel(getProject());
      failingScheme.failNextSettingsRequest();

      try {
        model.getSchemes();
        fail("The first load should fail");
      }
      catch (IllegalStateException expected) {
      }

      assertFalse(model.isLoaded());
      assertTrue(model.getSchemes().contains(failingScheme));
      assertTrue(model.isLoaded());
    }
    finally {
      removeFailingScheme(failingScheme);
    }
  }

  private static @NotNull FailingScheme addFailingScheme() {
    FailingScheme scheme = new FailingScheme(CodeStyleSchemes.getInstance().getDefaultScheme());
    CodeStyleSchemesImpl.getSchemeManager().addScheme(scheme);
    return scheme;
  }

  private static void removeFailingScheme(@NotNull FailingScheme scheme) {
    CodeStyleSchemesImpl.getSchemeManager().removeScheme(scheme);
  }

  private static final class FailingScheme extends CodeStyleSchemeImpl {
    private final AtomicBoolean myFailNextSettingsRequest = new AtomicBoolean();

    FailingScheme(@NotNull CodeStyleScheme parentScheme) {
      super("Failing Scheme", false, parentScheme);
    }

    @Override
    public @NotNull CodeStyleSettings getCodeStyleSettings() {
      if (myFailNextSettingsRequest.getAndSet(false)) {
        throw new IllegalStateException("Requested test failure");
      }
      return super.getCodeStyleSettings();
    }

    void failNextSettingsRequest() {
      myFailNextSettingsRequest.set(true);
    }
  }
}
