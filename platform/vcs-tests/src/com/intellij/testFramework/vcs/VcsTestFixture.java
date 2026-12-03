// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.vcs;

import com.intellij.execution.process.ProcessOutput;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.VcsDirectoryMapping;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.VcsShowConfirmationOption;
import com.intellij.openapi.vcs.annotate.AnnotationProvider;
import com.intellij.openapi.vcs.annotate.FileAnnotation;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.fixtures.IdeaProjectTestFixture;
import com.intellij.util.ThrowableRunnable;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * The state and the helpers of a JUnit 6 VCS test that runs a VCS client in a heavy project.
 * Create it with {@link VcsTestFixturesKt#vcsTestFixture()}, and put {@code @TestApplication} on the test class.
 * <p>
 * The fixture does not create the project. The test or a VCS fixture calls {@link #initProject} and {@link #tearDownProject}.
 */
@TestOnly
public final class VcsTestFixture {
  private final String myTestName;
  private final State myState = new State();

  VcsTestFixture(@NotNull String testName) {
    myTestName = testName;
  }

  /**
   * Returns the name of the test method, without the parameters of a parameterized test.
   */
  public @NotNull String getTestName() {
    return myTestName;
  }

  public Project getProject() {
    return myState.myProject;
  }

  public VirtualFile getWorkingCopyDir() {
    return myState.getWorkingCopyDir();
  }

  public IdeaProjectTestFixture getProjectFixture() {
    return myState.myProjectFixture;
  }

  public File getClientBinaryPath() {
    return myState.myClientBinaryPath;
  }

  public void setClientBinaryPath(File clientBinaryPath) {
    myState.myClientBinaryPath = clientBinaryPath;
  }

  public boolean isTraceClient() {
    return myState.myTraceClient;
  }

  public void setTraceClient(boolean traceClient) {
    myState.myTraceClient = traceClient;
  }

  public TestClientRunner createClientRunner() {
    return myState.createClientRunner();
  }

  public TestClientRunner createClientRunner(@Nullable Map<String, String> clientEnvironment) {
    return myState.createClientRunner(clientEnvironment);
  }

  public void setVcsMappings(VcsDirectoryMapping... mappings) {
    myState.setVcsMappings(mappings);
  }

  public void setVcsMappings(List<VcsDirectoryMapping> mappings) {
    myState.setVcsMappings(mappings);
  }

  public void refreshVfs() {
    myState.refreshVfs();
  }

  public void initProject(@NotNull File clientRoot, String testName) throws Exception {
    initProject(clientRoot, testName, null);
  }

  /**
   * Creates the project with one module that has {@code clientRoot} as its content root.
   * The fixture runs {@code projectCreated} after it creates the project and before it creates the working copy directory.
   */
  public void initProject(@NotNull File clientRoot, String testName, @Nullable Runnable projectCreated) throws Exception {
    myState.myProjectCreated = projectCreated;
    try {
      myState.initProject(clientRoot, testName);
    }
    finally {
      myState.myProjectCreated = null;
    }
  }

  public void activateVCS(String vcsName) {
    myState.activateVCS(vcsName);
  }

  public VirtualFile createFileInCommand(@NotNull String name, @Nullable String content) {
    return myState.createFileInCommand(name, content);
  }

  public VirtualFile createFileInCommand(@NotNull VirtualFile parent, @NotNull String name, @Nullable String content) {
    return myState.createFileInCommand(parent, name, content);
  }

  public VirtualFile createDirInCommand(VirtualFile parent, String name) {
    return myState.createDirInCommand(parent, name);
  }

  public void tearDownProject() throws Exception {
    myState.tearDownProject();
  }

  /**
   * Tears down the project fixture only. The project stays the value of {@link #getProject()}.
   */
  public void tearDownProjectFixture() throws Exception {
    if (myState.myProjectFixture != null) {
      myState.myProjectFixture.tearDown();
      myState.myProjectFixture = null;
    }
  }

  public void setStandardConfirmation(String vcsName, VcsConfiguration.StandardConfirmation op, VcsShowConfirmationOption.Value value) {
    myState.setStandardConfirmation(vcsName, op, value);
  }

  public static void verify(ProcessOutput runResult) {
    AbstractVcsTestCase.verify(runResult);
  }

  public static void verify(ProcessOutput runResult, String... stdoutLines) {
    AbstractVcsTestCase.verify(runResult, stdoutLines);
  }

  public static void verifySorted(ProcessOutput runResult, String... stdoutLines) {
    AbstractVcsTestCase.verifySorted(runResult, stdoutLines);
  }

  public void renameFileInCommand(VirtualFile file, String newName) {
    myState.renameFileInCommand(file, newName);
  }

  public void deleteFileInCommand(VirtualFile file) {
    myState.deleteFileInCommand(file);
  }

  public void editFileInCommand(VirtualFile file, String newContent) {
    myState.editFileInCommand(file, newContent);
  }

  public @NotNull VirtualFile copyFileInCommand(@NotNull VirtualFile file, String toName) {
    return myState.copyFileInCommand(file, toName);
  }

  public void moveFileInCommand(VirtualFile file, VirtualFile newParent) {
    myState.moveFileInCommand(file, newParent);
  }

  public void verifyChange(Change c, String beforePath, String afterPath) {
    myState.verifyChange(c, beforePath, afterPath);
  }

  public FileAnnotation createTestAnnotation(@NotNull AnnotationProvider provider, VirtualFile file) throws VcsException {
    return myState.createTestAnnotation(provider, file);
  }

  public void setFileText(@NotNull VirtualFile file, @NotNull String text) throws IOException {
    myState.setFileText(file, text);
  }

  public static void setBinaryContent(VirtualFile file, byte[] content) {
    AbstractVcsTestCase.setBinaryContent(file, content);
  }

  public static <T extends Throwable> void runWithRetries(ThrowableRunnable<T> task) {
    AbstractVcsTestCase.runWithRetries(task);
  }

  /**
   * Holds the state of {@link AbstractVcsTestCase}, which also serves the JUnit 4 tests.
   */
  private static final class State extends AbstractVcsTestCase {
    private @Nullable Runnable myProjectCreated;

    @Override
    protected void projectCreated() {
      if (myProjectCreated != null) {
        myProjectCreated.run();
      }
    }
  }
}
