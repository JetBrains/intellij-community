package com.jetbrains.performancePlugin;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.projectRoots.SdkType;
import com.intellij.openapi.projectRoots.SimpleJavaSdkType;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.FixturesKt;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.SystemProperties;
import com.jetbrains.performancePlugin.commands.SetupProjectSdkCommand;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.File;

@TestApplication
public class SetupProjectSdkCommandTest {
  private static final TestFixture<Project> projectFixture =
    FixturesKt.projectFixture(FixturesKt.tempPathFixture(), OpenProjectTask.build(), true);

  @TestDisposable
  private Disposable myTestDisposable;

  @Test
  public void testSetupJavaHome() {
    String home = computeJavaHome();

    doCommand("mock-jdk-6" + System.currentTimeMillis(), SimpleJavaSdkType.getInstance(), home);

    Sdk sdk = ProjectRootManager.getInstance(projectFixture.get()).getProjectSdk();
    Assertions.assertNotNull(sdk);
    Assertions.assertTrue(FileUtil.pathsEqual(sdk.getHomePath(), home));
  }

  @Test
  public void testSetupJavaHomeIsIdempotent() {
    String home = computeJavaHome();
    String sdkName = "mock-jdk-6" + System.currentTimeMillis();

    doCommand(sdkName, SimpleJavaSdkType.getInstance(), home);
    Sdk firstSdk = ProjectRootManager.getInstance(projectFixture.get()).getProjectSdk();
    Assertions.assertNotNull(firstSdk);

    doCommand(sdkName, SimpleJavaSdkType.getInstance(), home);
    Sdk secondSdk = ProjectRootManager.getInstance(projectFixture.get()).getProjectSdk();

    Assertions.assertSame(firstSdk, secondSdk);
  }

  private void doCommand(@NotNull String sdkName, @NotNull SdkType type, @NotNull String home) {
    EdtTestUtil.runInEdtAndWait(() -> new SetupProjectSdkCommand("command-name " + sdkName + " " + type.getName() + " \"" + home + "\"", 1) {
      @Override
      protected void registerNewSdk(@NotNull Project project, @NotNull Sdk newSdk) {
        ProjectJdkTable.getInstance(project).addJdk(newSdk, myTestDisposable);
      }
    }.computePromise(System.out::println, projectFixture.get()));
  }

  @NotNull
  private static String computeJavaHome() {
    String home = SystemProperties.getJavaHome();
    if (home.endsWith("/jre")) home = new File(home).getParent();
    return home;
  }
}
