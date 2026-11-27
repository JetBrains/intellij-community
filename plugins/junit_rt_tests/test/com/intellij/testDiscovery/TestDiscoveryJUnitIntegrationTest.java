// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testDiscovery;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.junit.JUnitConfiguration;
import com.intellij.execution.testDiscovery.TestDiscoveryDataSocketListener;
import com.intellij.execution.testDiscovery.TestDiscoveryExtension;
import com.intellij.execution.testDiscovery.TestDiscoveryIndex;
import com.intellij.execution.testDiscovery.actions.TestDiscoveryMethodUtil;
import com.intellij.java.execution.ConfigurationTestFixture;
import com.intellij.java.execution.TestFrameworkIntegrationUtil.ProcessOutput;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.Couple;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiMethod;
import com.intellij.testFramework.MapDataContext;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.MultiMap;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.intellij.java.execution.ConfigurationTestFixture.configurationTestFixture;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.addMavenLibs;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.doStartTestsProcess;
import static com.intellij.java.execution.TestFrameworkIntegrationUtil.getRepoManager;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// TODO parametrize by TD protocol
// TODO get agent from sources
@TestApplication
@ParameterizedClass(name = "{0}", quoteTextArguments = false)
@MethodSource("data")
public class TestDiscoveryJUnitIntegrationTest {
  @Parameter
  public String myJUnitVersion;

  public static Collection<Object[]> data() {
    return Arrays.asList(createParams("4.12"),
                         createParams("4.11"),
                         createParams("4.10"));
  }

  private static Object[] createParams(final String version) {
    return new Object[]{version};
  }

  private final TestFixture<ConfigurationTestFixture> fixture = configurationTestFixture(
    ConfigurationTestFixture.Options.compiling(
        testName -> VfsUtilCore.pathToUrl(PlatformTestUtil.getCommunityPath() + "/plugins/junit_rt_tests/testData/integration/testDiscovery/" +
                                          testName))
      .withSetUpModule(f -> setupModule(f)));
  private ConfigurationTestFixture myFixture;

  private void setupModule(ConfigurationTestFixture f) throws Exception {
    String contentRoot = f.getTestContentRoot();
    ModuleRootModificationUtil.updateModel(f.getModule(),
                                           model -> {
                                             ContentEntry entry = model.addContentEntry(contentRoot);
                                             entry.addSourceFolder(contentRoot + "/src", false);
                                             entry.addSourceFolder(contentRoot + "/test", true);
                                           });
    addMavenLibs(f.getModule(), new JpsMavenRepositoryLibraryDescriptor("junit", "junit", myJUnitVersion), getRepoManager());
  }

  @BeforeEach
  void setUp() {
    myFixture = fixture.get();
    Registry.get(TestDiscoveryExtension.TEST_DISCOVERY_REGISTRY_KEY).setValue(true, myFixture.getProject());
  }

  @Test
  public void testSimpleIndex() throws Exception {
    runTestConfiguration(myFixture.findClass(myFixture.getModule(), "PersonTest"));
    assertTestDiscoveryIndex("Person", "getName", t("PersonTest", "testPersonName"));
  }

  @Test
  public void testFewTestsInClass() throws Exception {
    runTestConfiguration(myFixture.findClass(myFixture.getModule(), "PersonTest"));
    assertTestDiscoveryIndex("Person", "getName", t("PersonTest", "testPersonName1"), t("PersonTest", "testPersonName2"));
  }

  @Test
  public void testFewTestClasses() throws Exception {
    runTestConfiguration(ReadAction.computeBlocking(() -> myFixture.getJavaFacade().findPackage("")));
    assertTestDiscoveryIndex("Person", "getName", t("PersonTest1", "testPersonName"), t("PersonTest2", "testPersonName"));
  }

  @Test
  public void testClassLoaderMagic() throws Exception {
    runTestConfiguration(myFixture.findClass(myFixture.getModule(), "Test"));
    assertTestDiscoveryIndex("Magic", "abracadabra", t("Test", "testClassLoaderMagic"));
  }

  @Test
  public void testConstructor() throws Exception {
    runTestConfiguration(myFixture.findClass(myFixture.getModule(), "PersonTest"));
    assertTestDiscoveryIndex("Person", "<init>", t("PersonTest", "testPerson"));
  }

  private void assertTestDiscoveryIndex(String className, String methodName, Pair<String, String>... expectedTests) {
    Couple<String> methodKey = ReadAction.computeBlocking(() -> {
      PsiClass aClass = myFixture.getJavaFacade().findClass(className);
      PsiMethod[] methods = "<init>".equals(methodName) ? aClass.getConstructors() : aClass.findMethodsByName(methodName, false);
      assertEquals(1, methods.length, Arrays.toString(methods));
      return TestDiscoveryMethodUtil.getMethodKey(methods[0]);
    });

    TestDiscoveryIndex testDiscoveryIndex = TestDiscoveryIndex.getInstance(myFixture.getProject());
    MultiMap<String, String> rawActualTests1 =
      testDiscoveryIndex.getTestsByMethodName(methodKey.getFirst(), methodKey.getSecond(), JUnitConfiguration.FRAMEWORK_ID);
    MultiMap<String, String> rawActualTests2 = testDiscoveryIndex.getTestsByClassName(className, JUnitConfiguration.FRAMEWORK_ID);

    Set<Pair<String, String>> actualTests1 =
      rawActualTests1.entrySet().stream().flatMap(e -> e.getValue().stream().map(m -> Pair.create(e.getKey(), m)))
                     .collect(Collectors.toSet());
    Set<Pair<String, String>> actualTests2 =
      rawActualTests2.entrySet().stream().flatMap(e -> e.getValue().stream().map(m -> Pair.create(e.getKey(), m)))
                     .collect(Collectors.toSet());
    assertEquals(ContainerUtil.newHashSet(expectedTests), actualTests1);
    assertEquals(ContainerUtil.newHashSet(expectedTests), actualTests2);

    Set<String> modules = actualTests1
      .stream()
      .flatMap(
        test -> testDiscoveryIndex.getTestModulesByMethodName(test.getFirst(), test.getSecond(), JUnitConfiguration.FRAMEWORK_ID).stream())
      .collect(Collectors.toSet());
    assertEquals(1, modules.size(), modules.toString());
    String module = modules.iterator().next();
    assertEquals(myFixture.getModule().getName(), module);

    for (Pair<String, String> test : expectedTests) {
      assertTrue(testDiscoveryIndex.hasTestTrace(test.getFirst(), test.getSecond(), JUnitConfiguration.FRAMEWORK_ID));
    }
    assertFalse(testDiscoveryIndex.hasTestTrace("dummy test name", "123", JUnitConfiguration.FRAMEWORK_ID));

  }

  private static Pair<String, String> t(String testClassName, String testMethodName) {
    return Pair.create(testClassName, testMethodName);
  }

  private void runTestConfiguration(@NotNull PsiElement psiElement) throws ExecutionException {
    MapDataContext context = new MapDataContext();
    context.put(PlatformCoreDataKeys.MODULE, myFixture.getModule());
    JUnitConfiguration configuration = myFixture.createConfiguration(psiElement, context);
    ProcessOutput processOutput = doStartTestsProcess(configuration);
    TestDiscoveryDataSocketListener socketListener =
      configuration.getUserData(TestDiscoveryExtension.SOCKET_LISTENER_KEY);
    socketListener.awaitTermination();
    configuration.putUserData(TestDiscoveryExtension.SOCKET_LISTENER_KEY, null);
    assertEquals(List.of(), processOutput.err);
  }
}
