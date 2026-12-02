// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.theoryinpractice.testng.configuration;

import com.intellij.execution.CantRunException;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.target.TargetConfigurationWithLocalFsAccess;
import com.intellij.execution.target.TargetEnvironment;
import com.intellij.execution.target.TargetEnvironmentUtil;
import com.intellij.execution.target.TargetProgressIndicator;
import com.intellij.execution.target.local.LocalTargetEnvironmentRequest;
import com.intellij.execution.testframework.SearchForTestsTask;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileSystem;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.util.ClassUtil;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.rt.testng.TestNGXmlSuiteHelper;
import com.intellij.util.ObjectUtils;
import com.intellij.util.execution.ParametersListUtil;
import com.theoryinpractice.testng.TestngBundle;
import com.theoryinpractice.testng.model.TestData;
import com.theoryinpractice.testng.model.TestNGTestObject;
import com.theoryinpractice.testng.model.TestType;
import com.theoryinpractice.testng.util.TestNGUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.testng.xml.LaunchSuite;
import org.testng.xml.Parser;
import org.testng.xml.SuiteGenerator;
import org.testng.xml.XmlSuite;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

@SuppressWarnings("IO_FILE_USAGE")
public class SearchingForTestsTask extends SearchForTestsTask {
  private static final Logger LOG = Logger.getInstance(SearchingForTestsTask.class);
  protected final Map<PsiClass, Map<PsiMethod, List<String>>> myClasses;
  private final TestData myData;
  private final TestNGConfiguration myConfig;
  private final File myTempFile;
  private final @NotNull TargetEnvironment myTargetEnvironment;
  private final @NotNull TargetProgressIndicator myTargetProgressIndicator;
  private final Set<File> myGeneratedSuites = new LinkedHashSet<>();

  public SearchingForTestsTask(ServerSocket serverSocket,
                               TestNGConfiguration config,
                               File tempFile,
                               @NotNull TargetEnvironment targetEnvironment,
                               @Nullable TargetProgressIndicator targetProgressIndicator) {
    super(config.getProject(), serverSocket);
    myData = config.getPersistantData();
    myConfig = config;
    myTempFile = tempFile;
    myTargetEnvironment = targetEnvironment;
    myTargetProgressIndicator = targetProgressIndicator != null ? targetProgressIndicator : TargetProgressIndicator.EMPTY;
    myClasses = new LinkedHashMap<>();
  }

  /**
   * Appends to the temp file only after the last read. A restart happens only during a read, so the appends run once.
   * An override must do its reads before it calls this method.
   */
  @Override
  protected void onFound() {
    if (!myClasses.isEmpty()) {
      composeTestSuiteFromClasses();
    }
    else if (TestType.SUITE.getType().equals(myData.TEST_OBJECT)) {
      // Running a suite, make a local copy of the suite and apply our custom parameters to it and run that instead.
      try {
        composeTestSuiteFromXml();
      }
      catch (CantRunException e) {
        logCantRunException(e);
      }
    }

    try {
      FileUtil.writeToFile(myTempFile, "end".getBytes(StandardCharsets.UTF_8), true);
    }
    catch (IOException e) {
      LOG.error(e);
    }
  }

  /**
   * On a remote target, uploads the suite files and the temp file before {@link #finish()} releases the test process.
   */
  @Override
  public void onSuccess() {
    if (isLocalTarget()) {
      super.onSuccess();
      return;
    }
    List<File> files = new ArrayList<>(myGeneratedSuites);
    files.add(myTempFile);
    reuploadFiles(files.iterator());
  }

  private void reuploadFiles(@NotNull Iterator<File> files) {
    if (!files.hasNext()) {
      ApplicationManager.getApplication().invokeLater(super::onSuccess, myProject.getDisposed());
      return;
    }
    TargetEnvironmentUtil.reuploadRootFile(
      files.next(),
      myTargetEnvironment.getRequest(),
      myTargetEnvironment,
      myTargetProgressIndicator,
      () -> reuploadFiles(files)
    );
  }

  @Override
  protected void search() throws CantRunException {
    myClasses.clear();
    Project project = myProject;
    if (project == null) return;
    try {
      CantRunException exception = DumbService.getInstance(project).computeWithAlternativeResolveEnabled(() -> {
        try {
          fillTestObjects(myClasses);
          return null;
        }
        catch (CantRunException e) {
          return e;
        }
      });
      if (exception != null) throw exception;
    }
    catch (IndexNotReadyException e) {
      LOG.error(e);
    }
  }

  @Override
  protected void logCantRunException(ExecutionException e) {
    try {
      final String message = "CantRunException" + e.getMessage() + "\n";
      FileUtil.writeToFile(myTempFile, message.getBytes(StandardCharsets.UTF_8));
    }
    catch (IOException e1) {
      LOG.error(e1);
    }
  }

  private void composeTestSuiteFromClasses() {
    Map<String, Map<String, List<String>>> map = new LinkedHashMap<>();

    final boolean findTestMethodsForClass = shouldSearchForTestMethods();

    for (final Map.Entry<PsiClass, Map<PsiMethod, List<String>>> entry : myClasses.entrySet()) {
      ProgressManager.checkCanceled();
      final Map<PsiMethod, List<String>> depMethods = entry.getValue();
      LinkedHashMap<String, List<String>> methods = new LinkedHashMap<>();
      for (Map.Entry<PsiMethod, List<String>> method : depMethods.entrySet()) {
        methods.put(method.getKey().getName(), method.getValue());
      }
      if (findTestMethodsForClass && depMethods.isEmpty()) {
        for (PsiMethod method : entry.getKey().getMethods()) {
          if (TestNGUtil.hasTest(method)) {
            methods.put(method.getName(), Collections.emptyList());
          }
        }
      }
      final String className = ReadAction.compute(() -> ClassUtil.getJVMClassName(entry.getKey()));
      if (className != null) {
        map.put(className, methods);
      }
    }
    // We have groups we wish to limit to.
    Collection<String> groupNames = myConfig.calculateGroupNames();

    Map<String, String> testParams = buildTestParameters();

    int logLevel = 1;
    try {
      final Properties properties = new Properties();
      properties.load(new ByteArrayInputStream(myConfig.getVMParameters().getBytes(StandardCharsets.UTF_8)));
      final String verbose = properties.getProperty("-Dtestng.verbose");
      if (verbose != null) {
        logLevel = Integer.parseInt(verbose);
      }
    }
    catch (Exception ignore) { //not a number
    }

    File xmlFile;
    if (groupNames != null) {
      final LinkedHashMap<String, Collection<String>> methodNames = new LinkedHashMap<>();
      for (Map.Entry<String, Map<String, List<String>>> entry : map.entrySet()) {
        methodNames.put(entry.getKey(), entry.getValue().keySet());
      }
      LaunchSuite suite =
        SuiteGenerator.createSuite(myProject.getName(), null, methodNames, groupNames, testParams, "jdk", logLevel);
      xmlFile = suite.save(new File(getSuiteDirectory()));
    }
    else {
      XmlSuite suite = new XmlSuite();
      suite.setParameters(testParams);
      String programParameters = myConfig.getProgramParameters();
      if (programParameters != null && ParametersListUtil.parse(programParameters).contains("-threadcount")) {
        suite.setThreadCount(-1);
      }
      xmlFile = TestNGXmlSuiteHelper.writeSuite(map, myProject.getName(),
                                                getSuiteDirectory(),
                                                new TestNGXmlSuiteHelper.Logger() {
                                                  @Override
                                                  public void log(Throwable e) {
                                                    LOG.error(e);
                                                  }
                                                }, requireToDowngradeToHttp(), suite);
    }
    try {
      String path = toTargetPath(xmlFile) + "\n";
      FileUtil.writeToFile(myTempFile, path.getBytes(StandardCharsets.UTF_8), true);
    }
    catch (IOException e) {
      LOG.error(e);
    }
  }

  /**
   * Old testng versions (< 7.0.0) would load dtd from internet iff the dtd is not exactly <a href="https://testng.org/testng-1.0.dtd">testng-1.0.dtd</a>
   * Detect version from manifest is not possible now because manifest doesn't provide this information unfortunately
   */
  private boolean requireToDowngradeToHttp() {
    GlobalSearchScope searchScope = ObjectUtils.notNull(myConfig.getSearchScope(), GlobalSearchScope.allScope(myProject));
    PsiClass testMarker = JavaPsiFacade.getInstance(myProject).findClass(TestNGUtil.TEST_ANNOTATION_FQN, searchScope);
    String version = getVersion(testMarker);
    return version == null || StringUtil.compareVersionNumbers(version, "7.0.0") < 0;
  }

  private static String getVersion(PsiClass classFromCommon) {
    VirtualFile virtualFile = PsiUtilCore.getVirtualFile(classFromCommon);
    if (virtualFile != null) {
      ProjectFileIndex index = ProjectFileIndex.getInstance(classFromCommon.getProject());
      VirtualFile root = index.getClassRootForFile(virtualFile);
      if (root != null) {
        VirtualFileSystem fileSystem = root.getFileSystem();
        if (fileSystem instanceof JarFileSystem jarFs) {
          VirtualFile localFile = jarFs.getLocalByEntry(root);
          if (localFile != null) {
            String name = localFile.getNameWithoutExtension();
            if (name.startsWith("testng-")) {
              return StringUtil.trimStart(name, "testng-");
            }
          }
        }
      }
    }

    return null;
  }
  
  private boolean shouldSearchForTestMethods() {
    for (Map<PsiMethod, List<String>> methods : myClasses.values()) {
      if (!methods.isEmpty()) {
        return true;
      }
    }
    return false;
  }

  private void composeTestSuiteFromXml() throws CantRunException {
    final Map<String, String> buildTestParams = buildTestParameters();
    try {
      if (buildTestParams.isEmpty()) {
        String path = toTargetPathOfUserSuite(new File(myData.getSuiteName())) + "\n";
        FileUtil.writeToFile(myTempFile, path.getBytes(StandardCharsets.UTF_8), true);
        return;
      }
      final Parser parser = new Parser(new FileInputStream(myData.getSuiteName()));
      parser.setLoadClasses(false);
      final Collection<XmlSuite> suites = parser.parse();
      for (XmlSuite suite : suites) {
        Map<String, String> params = suite.getParameters();

        params.putAll(buildTestParams);

        final String fileId =
          FileUtil.sanitizeFileName(myProject.getName() + '_' + suite.getName() + '_' + Integer.toHexString(suite.getName().hashCode()) + ".xml");
        final File suiteFile = new File(getSuiteDirectory(), fileId);
        try (FileWriter fileWriter = new FileWriter(suiteFile, StandardCharsets.UTF_8)) {
          fileWriter.write(suite.toXml());
        }
        String path = toTargetPath(suiteFile) + "\n";
        FileUtil.writeToFile(myTempFile, path.getBytes(StandardCharsets.UTF_8), true);
      }
    }
    catch (Exception e) {
      LOG.info(e);
      throw new CantRunException(TestngBundle.message("dialog.message.unable.to.parse.suite", e.getMessage()));
    }
  }

  protected void fillTestObjects(final Map<PsiClass, Map<PsiMethod, List<String>>> classes)
    throws CantRunException {

    TestNGTestObject.fromConfig(myConfig).fillTestObjects(classes);
  }

  private Map<String, String> buildTestParameters() {
    Map<String, String> testParams = new HashMap<>();

    // Override with those from the test runner configuration
    if (!StringUtil.isEmptyOrSpaces(myData.PROPERTIES_FILE)) {
      File propertiesFile = new File(myData.PROPERTIES_FILE);
      if (propertiesFile.isFile()) {

        Properties properties = new Properties();
        try (FileInputStream inputStream = new FileInputStream(propertiesFile)) {
          properties.load(inputStream);
          properties.forEach((key, value) -> testParams.put((String)key, (String)value));

        }
        catch (IOException e) {
          LOG.error(e);
        }
      }
    }
    testParams.putAll(myData.TEST_PROPERTIES);
    return testParams;
  }

  private boolean isLocalTarget() {
    return myTargetEnvironment.getRequest() instanceof LocalTargetEnvironmentRequest;
  }

  private @NotNull String getSuiteDirectory() {
    return isLocalTarget() ? PathManager.getSystemPath() : myTempFile.getParent();
  }

  private @NotNull String toTargetPath(@NotNull File generatedFile) throws IOException {
    if (isLocalTarget()) {
      return generatedFile.getAbsolutePath();
    }
    Path uploadRootPath = myTempFile.toPath().getParent();
    for (TargetEnvironment.UploadRoot uploadRoot : myTargetEnvironment.getRequest().getUploadVolumes()) {
      if (uploadRootPath.equals(uploadRoot.getLocalRootPath())) {
        myGeneratedSuites.add(generatedFile);
        return myTargetEnvironment.getUploadVolumes()
          .get(uploadRoot)
          .resolveTargetPath(generatedFile.getName());
      }
    }
    throw new IOException("No upload volume for " + uploadRootPath);
  }

  private @NotNull String toTargetPathOfUserSuite(@NotNull File suiteFile) {
    String targetPath = myTargetEnvironment.getRequest().getConfiguration() instanceof TargetConfigurationWithLocalFsAccess configuration
                        ? configuration.getTargetPathIfLocalPathIsOnTarget(suiteFile.toPath())
                        : null;
    return targetPath != null
           ? targetPath
           : suiteFile.getAbsolutePath();
  }
}
