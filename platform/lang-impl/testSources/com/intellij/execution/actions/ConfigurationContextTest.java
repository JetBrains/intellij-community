// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.actions;

import com.intellij.execution.Location;
import com.intellij.execution.PsiLocation;
import com.intellij.execution.RunManager;
import com.intellij.execution.RunManagerEx;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.impl.FakeConfigurationFactory;
import com.intellij.execution.impl.FakeRunConfiguration;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.extensions.ExtensionPoint;
import com.intellij.openapi.fileTypes.FileTypes;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Ref;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.MapDataContext;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ObjectUtils;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;

import javax.swing.Icon;
import java.util.List;
import java.util.Objects;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ConfigurationContextTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  @Test
  public void testBasicExistingConfigurations() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(FileTypes.PLAIN_TEXT, "qq<caret>q");
    EdtTestUtil.runInEdtAndWait(() -> {

      ConfigurationContext context = ConfigurationContext.getFromContext(createDataContext(), ActionPlaces.UNKNOWN);
      assertNull(context.findExisting());

      Disposable disposable = Disposer.newDisposable();
      try {
        RunConfigurationProducer.EP_NAME.getPoint().registerExtension(new FakeRunConfigurationProducer(""), disposable);
        List<RunnerAndConfigurationSettings> configs = getConfigurationsFromContext();
        assertEquals(1, configs.size());
        for (RunnerAndConfigurationSettings config : configs) {
          addConfiguration(config);
        }

        context = ConfigurationContext.getFromContext(createDataContext(), ActionPlaces.UNKNOWN);
        RunnerAndConfigurationSettings existing = context.findExisting();
        assertNotNull(existing);
        assertTrue(existing.getConfiguration() instanceof FakeRunConfiguration);
      }
      finally {
        Disposer.dispose(disposable);
      }

      context = ConfigurationContext.getFromContext(createDataContext(), ActionPlaces.UNKNOWN);
      assertNull(context.findExisting());
    });
  }

  @Test
  public void testPreferredExistingConfiguration() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(FileTypes.PLAIN_TEXT, "hello,<caret>world");
    EdtTestUtil.runInEdtAndWait(() -> {
      @SuppressWarnings("rawtypes")
      ExtensionPoint<RunConfigurationProducer> ep = RunConfigurationProducer.EP_NAME.getPoint();
      ep.registerExtension(new FakeRunConfigurationProducer("hello_"), codeInsightFixture.get().getTestRootDisposable());
      ep.registerExtension(new FakeRunConfigurationProducer("world_"), codeInsightFixture.get().getTestRootDisposable());

      FakeRunConfigurationProducer.SORTING = SortingMode.NONE;
      List<RunnerAndConfigurationSettings> configs = getConfigurationsFromContext();
      assertEquals(2, configs.size());
      for (RunnerAndConfigurationSettings config : configs) {
        addConfiguration(config);
      }

      FakeRunConfigurationProducer.SORTING = SortingMode.NAME_ASC;
      ConfigurationContext context = ConfigurationContext.getFromContext(createDataContext(), ActionPlaces.UNKNOWN);
      RunnerAndConfigurationSettings existing = context.findExisting();
      assertNotNull(existing);
      assertTrue(existing.getConfiguration().getName().startsWith("hello_"));

      FakeRunConfigurationProducer.SORTING = SortingMode.NAME_DESC;
      context = ConfigurationContext.getFromContext(createDataContext(), ActionPlaces.UNKNOWN);
      existing = context.findExisting();
      assertNotNull(existing);
      assertTrue(existing.getConfiguration().getName().startsWith("world_"));
    });
  }

  @Test
  public void test2ApplicableConfigurationsInContext() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(FileTypes.PLAIN_TEXT, "hello,<caret>world");
    EdtTestUtil.runInEdtAndWait(() -> {
      @SuppressWarnings("rawtypes") 
      ExtensionPoint<RunConfigurationProducer> ep = RunConfigurationProducer.EP_NAME.getPoint();
      ep.registerExtension(new FakeRunConfigurationProducer("hello_") {
        @Override
        public boolean isPreferredConfiguration(ConfigurationFromContext self, ConfigurationFromContext other) {
          return true;
        }
      }, codeInsightFixture.get().getTestRootDisposable());
      ep.registerExtension(new FakeRunConfigurationProducer("world_") {
        @Override
        public boolean isPreferredConfiguration(ConfigurationFromContext self, ConfigurationFromContext other) {
          return true;
        }
      }, codeInsightFixture.get().getTestRootDisposable());

      List<RunnerAndConfigurationSettings> configs = getConfigurationsFromContext();
      assertEquals(2, configs.size());
      RunnerAndConfigurationSettings configuration = configs.get(0);
      assertEquals("hello_", configuration.getName());
      addConfiguration(configuration);
      DataContext context = createDataContext();
      AnActionEvent event = TestActionEvent.createTestEvent(context);
      new RunNewConfigurationContextAction(DefaultRunExecutor.getRunExecutorInstance()).update(event);
      assertTrue(event.getPresentation().isEnabledAndVisible());
      assertEquals("Run 'world_'", event.getPresentation().getText());

      RunnerAndConfigurationSettings configuration1 = configs.get(1);
      assertEquals("world_", configuration1.getName());
      addConfiguration(configuration1);

      DataContext context1 = createDataContext();
      AnActionEvent event1 = TestActionEvent.createTestEvent(context1);
      new RunNewConfigurationContextAction(DefaultRunExecutor.getRunExecutorInstance()).update(event1);
      assertTrue(event1.getPresentation().isEnabledAndVisible());
      assertEquals("Run 'world_'", event1.getPresentation().getText());
    });
  }

  @Test
  public void test2ApplicableConfigurationsInContextNestedScopes() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile file = myFixture.configureByText(FileTypes.PLAIN_TEXT, "hello,<caret>world");
    EdtTestUtil.runInEdtAndWait(() -> {
      @SuppressWarnings("rawtypes") 
      ExtensionPoint<RunConfigurationProducer> ep = RunConfigurationProducer.EP_NAME.getPoint();
      ep.registerExtension(new FakeRunConfigurationProducer("hello_") {
        @Override
        public boolean isPreferredConfiguration(ConfigurationFromContext self, ConfigurationFromContext other) {
          return true;
        }
        @Override
        protected boolean setupConfigurationFromContext(@NotNull FakeRunConfiguration configuration,
                                                        @NotNull ConfigurationContext context,
                                                        @NotNull Ref<PsiElement> sourceElement) {
          super.setupConfigurationFromContext(configuration, context, sourceElement);
          sourceElement.set(file);
          return true;
        }
      }, codeInsightFixture.get().getTestRootDisposable());
      ep.registerExtension(new FakeRunConfigurationProducer("world_") {
        @Override
        public boolean isPreferredConfiguration(ConfigurationFromContext self, ConfigurationFromContext other) {
          return true;
        }
      }, codeInsightFixture.get().getTestRootDisposable());

      List<RunnerAndConfigurationSettings> configs = getConfigurationsFromContext();
      assertEquals(2, configs.size());
      RunnerAndConfigurationSettings configuration = configs.get(1);
      assertEquals("hello_", configuration.getName());
      addConfiguration(configuration);
    
      DataContext context = createDataContext();
      assertNull(ConfigurationContext.getFromContext(context, ActionPlaces.UNKNOWN).findExisting());
      AnActionEvent event = TestActionEvent.createTestEvent(context);
      new RunNewConfigurationContextAction(DefaultRunExecutor.getRunExecutorInstance()).update(event);
      assertFalse(event.getPresentation().isEnabledAndVisible());
    
      DataContext context1 = createDataContext();
      AnActionEvent event1 = TestActionEvent.createTestEvent(context1);
      new RunContextAction(DefaultRunExecutor.getRunExecutorInstance()).update(event1);
      assertTrue(event1.getPresentation().isEnabledAndVisible());
      assertEquals("Run 'world_'", event1.getPresentation().getText());
    });
  }

  @Test
  public void testRunActionUsesConfigurationSelectedOnFirstRun() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(FileTypes.PLAIN_TEXT, "qq<caret>q");
    EdtTestUtil.runInEdtAndWait(() -> {
      ConfigurationContext context = ConfigurationContext.getFromContext(createDataContext(), ActionPlaces.UNKNOWN);
      RunManager runManager = RunManager.getInstance(codeInsightFixture.get().getProject());
      RunnerAndConfigurationSettings initial = runManager.createConfiguration("initial", FakeConfigurationFactory.INSTANCE);
      RunnerAndConfigurationSettings selected = runManager.createConfiguration("selected", FakeConfigurationFactory.INSTANCE);
      Ref<RunnerAndConfigurationSettings> performed = Ref.create();
      ConfigurationFromContext configurationFromContext = new ConfigurationFromContext() {
        private RunnerAndConfigurationSettings mySettings = initial;

        @Override
        public @NotNull RunnerAndConfigurationSettings getConfigurationSettings() {
          return mySettings;
        }

        @Override
        public void setConfigurationSettings(RunnerAndConfigurationSettings configurationSettings) {
          mySettings = configurationSettings;
        }

        @Override
        public @NotNull PsiElement getSourceElement() {
          return myFixture.getFile();
        }

        @Override
        public void onFirstRun(ConfigurationContext configurationContext, Runnable startRunnable) {
          setConfigurationSettings(selected);
          startRunnable.run();
        }
      };
      BaseRunConfigurationAction action = new BaseRunConfigurationAction(() -> "", () -> "", (Icon)null) {
        @Override
        protected void perform(@NotNull RunnerAndConfigurationSettings configurationSettings,
                               @NotNull ConfigurationContext configurationContext) {
          performed.set(configurationSettings);
        }

        @Override
        protected void updatePresentation(@NotNull Presentation presentation,
                                          @NotNull String actionText,
                                          ConfigurationContext configurationContext) {
        }
      };

      action.perform(configurationFromContext, context);

      assertSame(selected, performed.get());
      assertSame(selected, context.getConfiguration());
    });
  }

  @Test
  public void testManagedConfigurationIsNotAddedAgain() {
    EdtTestUtil.runInEdtAndWait(() -> {
      RunManager runManager = RunManager.getInstance(codeInsightFixture.get().getProject());
      RunnerAndConfigurationSettings managed = runManager.createConfiguration("managed", FakeConfigurationFactory.INSTANCE);
      RunnerAndConfigurationSettings unmanaged = runManager.createConfiguration("unmanaged", FakeConfigurationFactory.INSTANCE);
      addConfiguration(managed);

      assertFalse(RunContextAction.shouldAddNewConfiguration((RunManagerEx)runManager, managed, null));
      assertTrue(RunContextAction.shouldAddNewConfiguration((RunManagerEx)runManager, unmanaged, null));
      assertFalse(RunContextAction.shouldAddNewConfiguration((RunManagerEx)runManager, unmanaged, unmanaged));
    });
  }

  private @NotNull DataContext createDataContext() {
    MapDataContext dataContext = new MapDataContext();
    dataContext.put(CommonDataKeys.PROJECT, codeInsightFixture.get().getProject());
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    int offset = myFixture.getEditor().getCaretModel().getOffset();
    PsiElement element = Objects.requireNonNull(myFixture.getFile().findElementAt(offset));
    dataContext.put(Location.DATA_KEY, PsiLocation.fromPsiElement(element));
    return dataContext;
  }

  private void addConfiguration(@NotNull RunnerAndConfigurationSettings configuration) {
    assertTrue(configuration.getConfiguration() instanceof FakeRunConfiguration);
    final RunManager runManager = RunManager.getInstance(codeInsightFixture.get().getProject());
    runManager.addConfiguration(configuration);
    Disposer.register(codeInsightFixture.get().getTestRootDisposable(), new Disposable() {
      @Override
      public void dispose() {
        runManager.removeConfiguration(configuration);
      }
    });
  }

  @NotNull
  private @Unmodifiable List<RunnerAndConfigurationSettings> getConfigurationsFromContext() {
    DataContext dataContext = createDataContext();
    List<ConfigurationFromContext> list = PreferredProducerFind.getConfigurationsFromContext(
      dataContext.getData(Location.DATA_KEY),
      ConfigurationContext.getFromContext(dataContext, ActionPlaces.UNKNOWN),
      false,
      true
    );
    return ContainerUtil.map(list, ConfigurationFromContext::getConfigurationSettings);
  }

  private static class FakeRunConfigurationProducer extends LazyRunConfigurationProducer<FakeRunConfiguration> {
    private static SortingMode SORTING = SortingMode.NONE;

    private final String myNamePrefix;

    FakeRunConfigurationProducer(@NotNull String namePrefix) {
      myNamePrefix = namePrefix;
    }

    @Override
    protected boolean setupConfigurationFromContext(@NotNull FakeRunConfiguration configuration,
                                                    @NotNull ConfigurationContext context,
                                                    @NotNull Ref<PsiElement> sourceElement) {
      configuration.setName(myNamePrefix + configuration.getName());
      sourceElement.set(context.getPsiLocation());
      return true;
    }

    @Override
    public boolean isConfigurationFromContext(@NotNull FakeRunConfiguration configuration, @NotNull ConfigurationContext context) {
      return configuration.getName().startsWith(myNamePrefix);
    }

    @Override
    public boolean isPreferredConfiguration(ConfigurationFromContext self, ConfigurationFromContext other) {
      FakeRunConfiguration selfConfig = ObjectUtils.tryCast(self.getConfiguration(), FakeRunConfiguration.class);
      FakeRunConfiguration otherConfig = ObjectUtils.tryCast(other.getConfiguration(), FakeRunConfiguration.class);
      if (selfConfig == null || otherConfig == null) {
        return false;
      }
      if (SORTING == SortingMode.NAME_ASC) {
        return selfConfig.getName().compareTo(otherConfig.getName()) < 0;
      }
      if (SORTING == SortingMode.NAME_DESC) {
        return selfConfig.getName().compareTo(otherConfig.getName()) > 0;
      }
      return false;
    }

    @NotNull
    @Override
    public ConfigurationFactory getConfigurationFactory() {
      return FakeConfigurationFactory.INSTANCE;
    }
  }

  private enum SortingMode { NAME_ASC, NAME_DESC, NONE }
}
