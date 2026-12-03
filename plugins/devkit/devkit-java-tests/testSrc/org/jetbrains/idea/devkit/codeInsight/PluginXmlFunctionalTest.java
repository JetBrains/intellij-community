// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.codeInsight;

import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.daemon.impl.analysis.XmlPathReferenceInspection;
import com.intellij.codeInsight.daemon.impl.analysis.XmlUnresolvedReferenceInspection;
import com.intellij.codeInsight.hints.declarative.InlayHintsProviderExtensionBean;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementPresentation;
import com.intellij.codeInsight.template.TemplateManager;
import com.intellij.codeInsight.template.impl.MacroCallNode;
import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.intellij.codeInsight.template.macro.CompleteSmartMacro;
import com.intellij.codeInspection.LocalInspectionEP;
import com.intellij.codeInspection.xml.DeprecatedClassUsageInspection;
import com.intellij.diagnostic.ITNReporter;
import com.intellij.icons.AllIcons;
import com.intellij.lang.LanguageExtensionPoint;
import com.intellij.lang.properties.PropertiesImplUtil;
import com.intellij.lang.properties.ResourceBundleManager;
import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.notification.impl.NotificationGroupEP;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.extensions.LoadingOrder;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.project.IntelliJProjectUtil;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.ElementDescriptionUtil;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiPolyVariantReference;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.TempDirTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.components.JBList;
import com.intellij.usageView.UsageViewNodeTextLocation;
import com.intellij.usageView.UsageViewTypeLocation;
import com.intellij.util.PathUtil;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.xmlb.annotations.XCollection;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.jetbrains.idea.devkit.inspections.PluginXmlDomInspection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestDataPath("$CONTENT_ROOT/testData/codeInsight")
@TestApplication
public class PluginXmlFunctionalTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaModuleCodeInsightFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "codeInsight", true, moduleBuilder -> {
      var annotationsJar = PathUtil.getJarPathForClass(ApiStatus.class);
      moduleBuilder.addLibrary("annotations", annotationsJar);
      var platformUtilJar = PathUtil.getJarPathForClass(XCollection.class);
      moduleBuilder.addLibrary("platform-util", platformUtilJar);
      var platformIdeJar = PathUtil.getJarPathForClass(JBList.class);
      moduleBuilder.addLibrary("platform-ide", platformIdeJar);
      var platformIdeImplJar = PathUtil.getJarPathForClass(ITNReporter.class);
      moduleBuilder.addLibrary("platform-ide-impl", platformIdeImplJar);
      var platformIdeCore = PathUtil.getJarPathForClass(Configurable.class);
      moduleBuilder.addLibrary("platform-ide-core", platformIdeCore);
      var platformIdeCoreImpl = PathUtil.getJarPathForClass(NotificationGroupEP.class);
      moduleBuilder.addLibrary("platform-ide-core-impl", platformIdeCoreImpl);
      var platformAnalysisJar = PathUtil.getJarPathForClass(LocalInspectionEP.class);
      moduleBuilder.addLibrary("platform-analysis", platformAnalysisJar);
      var platformCore = PathUtil.getJarPathForClass(LanguageExtensionPoint.class);
      moduleBuilder.addLibrary("platform-core", platformCore);
      var platformEditorJar = PathUtil.getJarPathForClass(AnAction.class);
      moduleBuilder.addLibrary("platform-editor", platformEditorJar);
      var platformUiUtilJar = PathUtil.getJarPathForClass(AllIcons.class);
      moduleBuilder.addLibrary("platform-util-ui", platformUiUtilJar);
      var langApiJar = PathUtil.getJarPathForClass(InlayHintsProviderExtensionBean.class);
      moduleBuilder.addLibrary("lang-api", langApiJar);
    });

  private TempDirTestFixture myTempDirFixture;
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) throws Exception {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myTempDirFixture = IdeaTestFixtureFactory.getFixtureFactory().createTempDirTestFixture();
    myTempDirFixture.setUp();
    myFixture.enableInspections(new PluginXmlDomInspection(), new XmlUnresolvedReferenceInspection());
    RecursionManager.assertOnRecursionPrevention(myFixture.getTestRootDisposable());
  }

  @AfterEach
  void tearDown() throws Exception {
    if (myTempDirFixture != null) {
      myTempDirFixture.tearDown();
    }
  }

  // Gradle-like setup, but JBList not in Library
  @Test
  public void testListenerUnresolvedTargetPlatform() {
    doHighlightingTest("ListenersUnresolvedTargetPlatform.xml");
  }

  @Test
  public void testExtensionI18n() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    IntelliJProjectUtil.markAsIntelliJPlatformProject(myFixture.getProject(), true);
    doHighlightingTest("extensionI18n.xml", "MyBundle.properties", "AnotherBundle.properties");
  }

  @Test
  public void testResourceBundleResolvesAfterBundleAdded() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("plugin.xml", "<idea-plugin><resource-bundle>messages.Late<caret>Bundle</resource-bundle></idea-plugin>");
    var reference = (PsiPolyVariantReference)myFixture.getReferenceAtCaretPositionWithAssertion();
    ReadAction.runBlocking(() -> assertThat(reference.multiResolve(false)).isEmpty());

    myFixture.addFileToProject("messages/LateBundle.properties", "key=value");
    ReadAction.runBlocking(() -> assertEquals(1, reference.multiResolve(false).length));
  }

  @Test
  public void testResourceBundleResolvesAfterBundlesCombined() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PropertiesFile first = PropertiesImplUtil.getPropertiesFile(myFixture.addFileToProject("messages/First.properties", "key=value"));
    PropertiesFile second = PropertiesImplUtil.getPropertiesFile(myFixture.addFileToProject("messages/Second.properties", "key=value"));
    myFixture.configureByText("plugin.xml", "<idea-plugin><resource-bundle>messages.Comb<caret>ined</resource-bundle></idea-plugin>");
    var reference = (PsiPolyVariantReference)myFixture.getReferenceAtCaretPositionWithAssertion();
    ReadAction.runBlocking(() -> assertThat(reference.multiResolve(false)).isEmpty());

    ResourceBundleManager manager = ResourceBundleManager.getInstance(myFixture.getProject());
    manager.combineToResourceBundle(List.of(first, second), "Combined");
    ReadAction.runBlocking(() -> assertEquals(2, reference.multiResolve(false).length));

    EdtTestUtil.runInEdtAndWait(() -> manager.dissociateResourceBundle(first.getResourceBundle()));
    ReadAction.runBlocking(() -> assertThat(reference.multiResolve(false)).isEmpty());
  }

  @Test
  public void testMessageBundleViaIncluding() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("messageBundleIncluding.xml", "META-INF/messageBundleIncluding.xml");
    myFixture.copyFileToProject("messageBundleViaIncluding.xml", "META-INF/messageBundleViaIncluding.xml");
    doHighlightingTest("META-INF/messageBundleViaIncluding.xml", "MyBundle.properties");
  }

  @Test
  public void testExtensionsHighlighting() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    var root = "idea_core";
    addPluginXml(root, """
          <id>com.intellij</id>
          <extensionPoints>
              <extensionPoint name="completion.contributor" beanClass="com.intellij.codeInsight.completion.CompletionContributorEP" dynamic="true">
                  <with attribute="implementationClass" implements="com.intellij.codeInsight.completion.CompletionContributor"/>
              </extensionPoint>
              <extensionPoint name="myService" beanClass="foo.MyServiceDescriptor"/>
          </extensionPoints>
      """
    );
    addPluginXml("indirect", """
          <id>com.intellij.indirect</id>
          <extensionPoints>
              <extensionPoint name="indirect"/>
          </extensionPoints>
      """
    );
    addPluginXml("custom", """
          <id>com.intellij.custom</id>
          <depends>com.intellij.indirect</depends>
          <extensionPoints>
              <extensionPoint name="custom"/>
          </extensionPoints>
      """
    );
    addPluginXml("notInDependencies", """
          <id>com.intellij.notincluded</id>
          <extensionPoints>
              <extensionPoint name="notInDependencies"/>
          </extensionPoints>
      """
    );

    myFixture.addClass("package foo;\n\npublic class MyRunnable implements java.lang.Runnable {}");
    myFixture.addClass("package foo;\n\n@Deprecated public abstract class MyDeprecatedEP {}");
    myFixture.addClass("package foo;\n\npublic class MyDeprecatedEPImpl extends foo.MyDeprecatedEP {}");
    myFixture.addClass("package foo;\n\n@Deprecated(forRemoval=true) public interface MyDeprecatedForRemovalEP {}");
    myFixture.addClass("package foo;\n\npublic class MyDeprecatedForRemovalEPImpl implements MyDeprecatedForRemovalEP {}");
    myFixture.addClass("package foo;\n\npublic class MyAppStarter implements com.intellij.openapi.application.ApplicationStarter {}");
    myFixture.addClass(
      "package foo;\n\npublic class MyColorSettingsPage implements com.intellij.openapi.options.colors.ColorSettingsPage {}");
    myFixture.addClass("""
      package foo;
      import org.jetbrains.annotations.ApiStatus.Experimental;

      @Experimental
      public class MyExperimentalEP {
        @com.intellij.util.xmlb.annotations.Attribute
        @Experimental
        public String experimentalAttribute;
      }"""
    );
    //noinspection RedundantScheduledForRemovalAnnotation,SSBasedInspection
    myFixture.addClass("""
      package foo;
      import org.jetbrains.annotations.ApiStatus.ScheduledForRemoval;

      @ScheduledForRemoval(inVersion = "removeVersion")
      @Deprecated
      public class MyScheduledForRemovalEP {
        @com.intellij.util.xmlb.annotations.Attribute
        @Deprecated
        @ScheduledForRemoval
        public String scheduledForRemovalAttribute;
      }"""
    );
    myFixture.addClass("""
      package foo;
      import org.jetbrains.annotations.ApiStatus.Internal;

      @Internal
      public class MyInternalEP {
        @com.intellij.util.xmlb.annotations.Attribute
        @Internal public String internalAttribute;
      }"""
    );
    myFixture.addClass("""
      package foo;
      import org.jetbrains.annotations.ApiStatus.Obsolete;

      @Obsolete
      public class MyObsoleteEP {
        @com.intellij.util.xmlb.annotations.Attribute
        @Obsolete public String obsoleteAttribute;
      }"""
    );
    myFixture.addClass("""
      package foo;
      import com.intellij.util.xmlb.annotations.Attribute;
      import com.intellij.util.xmlb.annotations.Property;
      
      @Property(style = Property.Style.ATTRIBUTE)
      public class ClassLevelProperty {
        public String classLevel;
        @Attribute("customAttributeName") public int intProperty;
      }"""
    );
    myFixture.addClass("""
      package foo;
      import com.intellij.util.xmlb.annotations.Attribute;
      import com.intellij.openapi.extensions.RequiredElement;
      
      public class MyServiceDescriptor {
        @Attribute public String serviceImplementation;
        @Attribute public java.util.concurrent.TimeUnit timeUnit;
        @Attribute public java.lang.Integer integerNullable;
        @Attribute public int intPropertyForClass;
        @Attribute @RequiredElement(allowEmpty=true) public String canBeEmptyString;
        @Attribute public boolean forClass;
        @Attribute("class") public boolean _class;
        @Attribute("myClassName") public boolean className;
      }"""
    );

    configureByFile();
    myFixture.copyFileToProject("ExtensionsHighlighting-included.xml");
    myFixture.copyFileToProject("ExtensionsHighlighting-via-depends.xml");
    myFixture.checkHighlighting(true, false, false);

    doHighlightingTest("ExtensionsHighlighting-included.xml");
    doHighlightingTest("ExtensionsHighlighting-via-depends.xml");
  }

  @Test
  public void testTechnologyInstallPluginIds() {
    addPluginXml("resolvedPlugin", """
          <id>com.resolved.plugin</id>
      """
    );
    doHighlightingTest("technologyInstallPluginIds.xml");
  }

  @Test
  public void testTechnologyInstallPluginIdsCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    addPluginXml("resolvedPlugin", """
          <id>com.resolved.plugin</id>
      """
    );
    myFixture.configureByFile("technologyInstallPluginIdsCompletion.xml");
    myFixture.completeBasic();
    assertThat(myFixture.getLookupElementStrings()).contains("com.resolved.plugin");
  }

  @Test
  public void testExtensionsDependencies() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    addExtensionsModule("ExtensionsDependencies-module");

    var contentFile = addExtensionsModule("ExtensionsDependencies-content");
    var contentSubDescriptorFile = myFixture.copyFileToProject(
      "ExtensionsDependencies-content.subDescriptor.xml",
      "/ExtensionsDependencies-content/ExtensionsDependencies-content.subDescriptor.xml"
    );

    myFixture.addFileToProject("dummy-descriptor.xml", "<idea-plugin></idea-plugin>");
    doHighlightingTest("ExtensionsDependencies.xml", "ExtensionsDependencies-plugin.xml");

    myFixture.configureFromExistingVirtualFile(contentFile);
    doHighlightingTest();

    myFixture.configureFromExistingVirtualFile(contentSubDescriptorFile);
    doHighlightingTest();
  }

  @Test
  public void testExtensionsInheritDependenciesThroughXInclude() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    addPluginXml("q", """
      <id>q</id>
      <extensionPoints>
        <extensionPoint name="ep" interface="java.lang.Runnable"/>
      </extensionPoints>
      """);
    myTempDirFixture.createFile("main/META-INF/plugin.xml", """
      <idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude">
        <id>main</id>
        <depends>q</depends>
        <xi:include href="extra.xml"/>
      </idea-plugin>
      """);
    var extraFile = myTempDirFixture.createFile("main/META-INF/extra.xml", """
      <idea-plugin>
        <extensions defaultExtensionNs="q">
          <ep implementation="java.lang.Thread"/>
        </extensions>
      </idea-plugin>
      """);
    VirtualFile sourceContentRoot = myTempDirFixture.getFile("main");
    WriteAction.computeAndWait(
      () -> PsiTestUtil.addSourceContentToRoots(myFixture.getModule(), sourceContentRoot)
    );

    myFixture.configureFromExistingVirtualFile(extraFile);
    doHighlightingTest();
  }

  @Test
  public void testExtensionsInheritDependenciesAfterXIncludeIsAdded() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    addPluginXml("q", """
      <id>q</id>
      <extensionPoints>
        <extensionPoint name="ep" interface="java.lang.Runnable"/>
      </extensionPoints>
      """);
    var pluginXml = myTempDirFixture.createFile("main/META-INF/plugin.xml", """
      <idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude">
        <id>main</id>
        <depends>q</depends>
      </idea-plugin>
      """);
    var extraFile = myTempDirFixture.createFile("main/META-INF/extra.xml", """
      <idea-plugin>
        <extensions defaultExtensionNs="q">
          <ep implementation="java.lang.Thread"/>
        </extensions>
      </idea-plugin>
      """);
    VirtualFile sourceContentRoot = myTempDirFixture.getFile("main");
    WriteAction.computeAndWait(
      () -> PsiTestUtil.addSourceContentToRoots(myFixture.getModule(), sourceContentRoot)
    );

    myFixture.configureFromExistingVirtualFile(extraFile);
    assertTrue(ContainerUtil.exists(myFixture.doHighlighting(), info -> "Missing dependency declaration for using extension point 'q.ep'".equals(info.getDescription())));

    var document = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(pluginXml));
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      document.insertString(document.getText().indexOf("</idea-plugin>"), "  <xi:include href=\"extra.xml\"/>\n");
      PsiDocumentManager.getInstance(myFixture.getProject()).commitDocument(document);
    });

    doHighlightingTest();
  }

  private VirtualFile addExtensionsModule(String name) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    try {
      var moduleDescriptorFilename = name + ".xml";
      var moduleRoot = myFixture.getTempDirFixture().findOrCreateDir(name);
      var file = myFixture.copyFileToProject(moduleDescriptorFilename, "/" + name + "/" + moduleDescriptorFilename);
      var dependencyModule = PsiTestUtil.addModule(myFixture.getProject(), JavaModuleType.getModuleType(), name, moduleRoot);
      ModuleRootModificationUtil.setModuleSdk(dependencyModule, IdeaTestUtil.getMockJdk17());
      ModuleRootModificationUtil.addDependency(myFixture.getModule(), dependencyModule);
      return file;
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  @Test
  public void testDependsHighlighting() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    var root = "idea_core";
    addPluginXml(root, """
          <id>com.intellij</id>
          <module value="com.intellij.modules.vcs"/>
      """
    );
    addPluginXml("custom", "<id>com.intellij.custom</id>");
    addPluginXml("custom2", "<id>com.intellij.custom2</id>");
    addPluginXml("custom3", "<id>com.intellij.custom3</id>");
    addPluginXml("custom4", "<id>com.intellij.custom4</id>");
    addPluginXml("duplicated", "<id>com.intellij.duplicated</id>");

    myFixture.copyFileToProject("deprecatedAttributes.xml", "META-INF/optional.xml");
    configureByFile();
    myFixture.checkHighlighting(true, false, false);
  }

  @Test
  public void testDependsConfigFileCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("ExtensionsHighlighting.xml", "META-INF/used.xml");
    myFixture.copyFileToProject("ExtensionsHighlighting.xml", "META-INF/optional.xml");
    myFixture.copyFileToProject("ExtensionsHighlighting.xml", "META-INF/optional2.xml");
    configureByFile();

    myFixture.completeBasic();
    assertThat(myFixture.getLookupElementStrings()).containsExactlyInAnyOrder("optional.xml", "optional2.xml");
  }

  @Test
  public void testDependsCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    addPluginXml("platform", """
          <id>com.intellij</id>
          <module value="com.intellij.modules.vcs"/>
      """
    );
    addPluginXml("lang", """
          <id>com.intellij</id>
          <module value="com.intellij.modules.lang"/>
          <module value="com.intellij.modules.lang.another"/>
      """
    );
    addPluginXml("custom", "<id>com.intellij.custom</id>");
    configureByFile();

    myFixture.completeBasic();
    assertThat(myFixture.getLookupElementStrings()).contains("com.intellij.modules.vcs", "com.intellij.modules.lang", "com.intellij.modules.lang.another", "com.intellij.custom", "com.intellij.modules.os.mac", "com.intellij.modules.os.windows");
  }

  private void configureByFile() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureFromExistingVirtualFile(myFixture.copyFileToProject(PlatformTestUtil.getTestName(testMethodName, false) + ".xml", "META-INF/plugin.xml"));
  }

  @Test
  public void testExtensionQualifiedName() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("package foo; public class MyRunnable implements java.lang.Runnable {}");
    configureByFile();
    myFixture.checkHighlighting(false, false, false);
  }

  @Test
  public void testExtensionQualifiedNameUnnecessaryDeclaration() {
    doHighlightingTest("ExtensionQualifiedNameUnnecessaryDeclaration.xml");
  }

  @Test
  public void testInnerClassReferenceHighlighting() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("package foo; public class Foo { public static class Fubar {} }");
    myFixture.testHighlighting("innerClassReferenceHighlighting.xml");
  }

  @Test
  public void testInnerClassCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("package foo; public class Foo { public static class Fubar {} }");
    myFixture.configureByFile(PlatformTestUtil.getTestName(testMethodName, false) + ".xml");
    myFixture.completeBasic();
    myFixture.type('\n');
    myFixture.checkResultByFile(PlatformTestUtil.getTestName(testMethodName, false) + "_after.xml");
  }

  @Test
  public void testInnerClassCompletionInService() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    addPluginXml("idea_core", """
          <id>com.intellij</id>
          <extensionPoints>
              <extensionPoint name="completion.contributor"/>
              <extensionPoint name="myService" beanClass="foo.MyServiceDescriptor"/>
          </extensionPoints>
      """
    );
    myFixture.addClass("""
      package foo;
      import com.intellij.util.xmlb.annotations.Attribute;
      public class MyServiceDescriptor { @Attribute public String serviceImplementation; }"""
    );
    myFixture.addClass("package foo; public class Foo { public static class Fubar {} }");
    myFixture.configureByFile(PlatformTestUtil.getTestName(testMethodName, false) + ".xml");
    myFixture.completeBasic();
    myFixture.type('\n');
    myFixture.checkResultByFile(PlatformTestUtil.getTestName(testMethodName, false) + "_after.xml");
  }

  @Test
  public void testInnerClassSmartCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("package foo; public class Foo { public static class Fubar extends Foo {} }");
    myFixture.configureByFile(PlatformTestUtil.getTestName(testMethodName, false) + ".xml");
    myFixture.complete(CompletionType.SMART);
    myFixture.checkResultByFile(PlatformTestUtil.getTestName(testMethodName, false) + "_after.xml");
  }

  @Test
  public void testResolveExtensionsFromDependentDescriptor() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    addPluginXml("xxx", """
          <id>com.intellij.xxx</id>
          <extensionPoints>
              <extensionPoint name="completion.contributor"/>
          </extensionPoints>
      """
    );

    myFixture.copyFileToProject(PlatformTestUtil.getTestName(testMethodName, false) + "_main.xml", "META-INF/plugin.xml");
    myFixture.configureFromExistingVirtualFile(myFixture.copyFileToProject(PlatformTestUtil.getTestName(testMethodName, false) + "_dependent.xml", "META-INF/dep.xml"));
    VirtualFile sourceContentRoot = myTempDirFixture.getFile("");
    WriteAction.computeAndWait(
      () -> PsiTestUtil.addSourceContentToRoots(myFixture.getModule(), sourceContentRoot)
    );

    myFixture.checkHighlighting(false, false, false);
  }

  private void addPluginXml(String root, @Language("HTML") String text) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    try {
      myTempDirFixture.createFile(root + "/META-INF/plugin.xml", "<idea-plugin>" + text + "</idea-plugin>");
      VirtualFile rootDir = myTempDirFixture.getFile(root);
      WriteAction.computeAndWait(
        () -> PsiTestUtil.addSourceContentToRoots(myFixture.getModule(), rootDir)
      );
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  @Test
  public void testNoWordCompletionInClassPlaces() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("package foo; public class FooFooFooFooFoo { }");
    myFixture.addClass("package foo; public interface ExtIntf { }");

    myFixture.configureByFile(PlatformTestUtil.getTestName(testMethodName, false) + ".xml");
    myFixture.completeBasic();
    myFixture.type('\'');
    myFixture.checkResultByFile(PlatformTestUtil.getTestName(testMethodName, false) + "_after.xml");
  }

  @Test
  public void testNoClassCompletionOutsideJavaReferences() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("package foo; public class FooFooFooFooFoo { }");

    myFixture.configureByFile(PlatformTestUtil.getTestName(testMethodName, false) + ".xml");
    myFixture.completeBasic();
    myFixture.checkResultByFile(PlatformTestUtil.getTestName(testMethodName, false) + "_after.xml");
  }

  @Test
  public void testShowPackagesInActionClass() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("package foo.bar; public class BarAction extends com.intellij.openapi.actionSystem.AnAction { }");
    myFixture.addClass("package foo.goo; public class GooAction extends com.intellij.openapi.actionSystem.AnAction { }");
    myFixture.configureByFile(PlatformTestUtil.getTestName(testMethodName, false) + ".xml");
    myFixture.completeBasic();
    assertThat(myFixture.getLookupElementStrings()).containsExactlyInAnyOrder("bar", "goo");
    assertNotNull(
      ContainerUtil.find(
        myFixture.getLookup().getAdvertisements(),
        it -> it.contains("to see inheritors of com.intellij.openapi.actionSystem.AnAction")
      ),
      String.valueOf(myFixture.getLookup().getAdvertisements())
    );
  }

  @Test
  public void testShowAnActionInheritorsOnSmartCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("package foo.bar; public class BarAction extends com.intellij.openapi.actionSystem.AnAction { }");
    myFixture.addClass("package foo.goo; public class GooAction extends com.intellij.openapi.actionSystem.AnAction { }");
    myFixture.addClass("package another.goo; public class AnotherAction extends com.intellij.openapi.actionSystem.AnAction { }");
    myFixture.configureByFile(PlatformTestUtil.getTestName(testMethodName, false) + ".xml");
    myFixture.complete(CompletionType.SMART);
    assertThat(myFixture.getLookupElementStrings()).containsExactlyInAnyOrderElementsOf(List.of("foo.bar.BarAction", "foo.goo.GooAction"));
    assertNull(
      ContainerUtil.find(
        myFixture.getLookup().getAdvertisements(),
        it -> it.contains("to see inheritors of com.intellij.openapi.actionSystem.AnAction")
      ),
      String.valueOf(myFixture.getLookup().getAdvertisements())
    );
  }

  @Test
  public void testExtensionsSpecifyDefaultExtensionNs() {
    doHighlightingTest("extensionsSpecifyDefaultExtensionNs.xml");
  }

  @Test
  public void testDeprecatedExtensionAttribute() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(DeprecatedClassUsageInspection.class);
    doHighlightingTest("deprecatedExtensionAttribute.xml", "MyExtBean.java");
  }

  @Test
  public void testDeprecatedAttributes() {
    doHighlightingTest("deprecatedAttributes.xml");
  }

  @Test
  public void testExtensionAttributeDeclaredUsingAccessors() {
    doHighlightingTest("extensionAttributeWithAccessors.xml", "ExtBeanWithAccessors.java");
  }

  @Test
  public void testExtensionWithInnerTags() {
    doHighlightingTest("extensionWithInnerTags.xml", "ExtBeanWithInnerTags.java");
  }

  @Test
  public void testExtensionBeanWithDefaultValuesInAnnotations() {
    doHighlightingTest("extensionWithDefaultValuesInAnnotations.xml", "ExtBeanWithDefaultValuesInAnnotations.java");
  }

  @Test
  public void testExtensionDefinesWithAttributeViaAnnotation() {
    doHighlightingTest("extensionDefinesWithAttributeViaAnnotation.xml", "ExtensionDefinesWithAttributeViaAnnotation.java");
  }

  @Test
  public void testExtensionDefinesWithAttributeViaAnnotationCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("ExtensionDefinesWithAttributeViaAnnotation.java");
    myFixture.testCompletionVariants(
      "extensionDefinesWithAttributeViaAnnotation-completion.xml",
      "customAttributeName", "myAttributeWithoutAnnotation"
    );
  }

  @Test
  public void testExtensionDefinesWithTagViaAnnotation() {
    doHighlightingTest("extensionDefinesWithTagViaAnnotation.xml", "ExtensionDefinesWithTagViaAnnotation.java");
  }

  @Test
  public void testExtensionDefinesWithTagViaAnnotationCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("ExtensionDefinesWithTagViaAnnotation.java");
    myFixture.testCompletionVariants(
      "extensionDefinesWithTagViaAnnotation-completion.xml",
      "myTag", "myTagWithoutAnnotation"
    );
  }

  @Test
  public void testActionExtensionPointAttributeHighlighting() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("package foo.bar; public class BarAction extends com.intellij.openapi.actionSystem.AnAction { }");
    doHighlightingTest("actionExtensionPointAttribute.xml", "MyActionAttributeEPBean.java");
  }

  @Test
  public void testLanguageAttributeHighlighting() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.allowTreeAccessForFile(myFixture.copyFileToProject("MyLanguage.java"));
    doHighlightingTest("languageAttribute.xml", "MyLanguageAttributeEPBean.java");
  }

  @Test
  public void testLanguageAttributeCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.allowTreeAccessForFile(myFixture.copyFileToProject("MyLanguage.java"));
    myFixture.allowTreeAccessForFile(myFixture.copyFileToProject("MyLanguageAttributeEPBean.java"));
    myFixture.configureByFile("languageAttribute.xml");

    var lookupElements = myFixture.complete(CompletionType.BASIC);
    assertLookupElement(lookupElements, "MyAnonymousLanguageID", null, "MyLanguage.MySubLanguage");
    assertLookupElement(lookupElements, "MyLanguageID", null, "MyLanguage");
  }

  @Test
  public void testIconAttribute() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("package foo; public class FooAction extends com.intellij.openapi.actionSystem.AnAction { }");

    myFixture.enableInspections(DeprecatedClassUsageInspection.class);
    addIconClasses();
    doHighlightingTest("iconAttribute.xml", "MyIconAttributeEPBean.java");
  }

  @Test
  public void testIconAttributeCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    addIconClasses();
    myFixture.configureByFile("iconAttributeCompletion.xml");
    Registry.get("ide.completion.variant.limit").setValue("5000", myFixture.getTestRootDisposable());
    myFixture.completeBasic();

    var lookupElementStrings = myFixture.getLookupElementStrings();
    assertThat(lookupElementStrings).contains("AllIcons.Providers.Mysql", "MyIcons.MyCustomIcon", "my.FqnIcons.MyFqnIcon", "my.FqnIcons.Inner.MyInnerFqnIcon");
  }

  private void addIconClasses() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("""
      package icons;
      public final class MyIcons {
        public static final javax.swing.Icon MyCustomIcon = null;
      }"""
    );
    myFixture.addClass("""
      package my;
      public final class FqnIcons {
        public static final javax.swing.Icon MyFqnIcon = null;
        public static final class Inner {
          public static final javax.swing.Icon MyInnerFqnIcon = null;
        }
      }"""
    );
  }

  @Test
  public void testPluginWithModules() {
    doHighlightingTest("pluginWithModules.xml");
  }

  @Test
  public void testPluginAttributes() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("com/intellij/package-info.java", "package com.intellij;");
    doHighlightingTest("pluginAttributes.xml");
  }

  @Test
  public void testPluginWith99InUntilBuild() {
    doHighlightingTest("pluginWith99InUntilBuild.xml");
  }

  @Test
  public void testPluginWith9999InUntilBuild() {
    doHighlightingTest("pluginWith9999InUntilBuild.xml");
  }

  @Test
  public void testPluginWith9999InStrictUntilBuild() {
    doHighlightingTest("pluginWith9999InStrictUntilBuild.xml");
  }

  @Test
  public void testPluginForOldIdeWith9999InUntilBuild() {
    doHighlightingTest("pluginForOldIdeWith9999InUntilBuild.xml");
  }

  @Test
  public void testPluginWith10000InUntilBuild() {
    doHighlightingTest("pluginWith10000InUntilBuild.xml");
  }

  @Test
  public void testPluginWithStarInUntilBuild() {
    doHighlightingTest("pluginWithStarInUntilBuild.xml");
  }

  @Test
  public void testPluginWithBranchNumberInUntilBuild() {
    doHighlightingTest("pluginWithBranchNumberInUntilBuild.xml");
  }

  @Test
  public void testPluginWithInvalidSinceUntilBuild() {
    doHighlightingTest("pluginWithInvalidSinceUntilBuild.xml");
  }

  @Test
  public void testReplaceBigNumberInUntilBuildWithStarQuickFix() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("pluginWithBigNumberInUntilBuild_before.xml");
    myFixture.launchAction(myFixture.findSingleIntention("Change 'until-build'"));
    myFixture.checkResultByFile("pluginWithBigNumberInUntilBuild_after.xml");
  }

  @Test
  public void testPluginWithXInclude() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.copyFileToProject("pluginWithXInclude.xml", "META-INF/pluginWithXInclude.xml");
    myFixture.copyFileToProject("pluginWithXInclude-extensionPoints.xml", "META-INF/pluginWithXInclude-extensionPoints.xml");
    myFixture.copyFileToProject("pluginWithXInclude-extensionPointsWithModule.xml", "META-INF/pluginWithXInclude-extensionPointsWithModule.xml");
    myFixture.enableInspections(new XmlPathReferenceInspection());
    doHighlightingTest("META-INF/pluginWithXInclude.xml");
  }

  @Test
  public void testPluginXmlInIdeaProjectWithoutVendor() {
    testHighlightingInIdeaProject("pluginWithoutVendor.xml");
  }

  @Test
  public void testPluginXmlInIdeaProjectWithThirdPartyVendor() {
    testHighlightingInIdeaProject("pluginWithThirdPartyVendor.xml");
  }

  @Test
  public void testPluginWithJetBrainsAsVendor() {
    testHighlightingInIdeaProject("pluginWithJetBrainsAsVendor.xml");
  }

  @Test
  public void testPluginWithJetBrainsAndMeAsVendor() {
    testHighlightingInIdeaProject("pluginWithJetBrainsAndMeAsVendor.xml");
  }

  @Test
  public void testPluginXmlInIdeaProjectWithAndroidId() {
    testHighlightingInIdeaProject("pluginWithAndroidIdVendor.xml");
  }

  @Test
  public void testSpecifyJetBrainsAsVendorQuickFix() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    IntelliJProjectUtil.markAsIntelliJPlatformProject(myFixture.getProject(), true);
    try {
      myFixture.configureByFile("pluginWithoutVendor_before.xml");
      var fix = myFixture.findSingleIntention("Specify JetBrains");
      myFixture.launchAction(fix);
      myFixture.checkResultByFile("pluginWithoutVendor_after.xml");
    }
    finally {
      IntelliJProjectUtil.markAsIntelliJPlatformProject(myFixture.getProject(), false);
    }
  }

  @Test
  public void testPluginWithoutVersion() {
    doHighlightingTest("pluginWithoutVersion.xml");
    testHighlightingInIdeaProject("pluginWithoutVersion.xml");
  }

  @Test
  public void testOrderAttributeHighlighting() {
    doHighlightingTest("orderAttributeHighlighting.xml");
  }

  // separate tests for 'order' attribute completion because cannot test all cases with completeBasicAllCarets

  @Test
  public void testOrderAttributeCompletionKeywordsInEmptyValue() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testCompletionVariants(
      PlatformTestUtil.getTestName(testMethodName, true) + ".xml",
      LoadingOrder.FIRST_STR, LoadingOrder.LAST_STR,
      LoadingOrder.BEFORE_STR.trim(), LoadingOrder.AFTER_STR.trim()
    );
  }

  @Test
  public void testOrderAttributeCompletionBeforeKeyword() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testCompletion(PlatformTestUtil.getTestName(testMethodName, true) + ".xml", PlatformTestUtil.getTestName(testMethodName, true) + "_after.xml");
  }

  @Test
  public void testOrderAttributeCompletionKeywords() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    // no first/last because there's already 'first'
    myFixture.testCompletionVariants(
      PlatformTestUtil.getTestName(testMethodName, true) + ".xml",
      LoadingOrder.BEFORE_STR.trim(), LoadingOrder.AFTER_STR.trim()
    );
  }

  @Test
  public void testOrderAttributeCompletionIds() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testCompletionVariants(PlatformTestUtil.getTestName(testMethodName, true) + ".xml", "id1", "id2", "id3");
  }

  @Test
  public void testOrderAttributeCompletionIdsWithFirst() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testCompletionVariants(PlatformTestUtil.getTestName(testMethodName, true) + ".xml", "id1", "id2", "id3");
  }

  @Test
  public void testOrderAttributeCompletionFirstKeywordWithId() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testCompletion(PlatformTestUtil.getTestName(testMethodName, true) + ".xml", PlatformTestUtil.getTestName(testMethodName, true) + "_after.xml");
  }

  @Test
  public void testOrderAttributeCompletionLanguage() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testCompletionVariants(PlatformTestUtil.getTestName(testMethodName, true) + ".xml", "anyLanguage", "javaLanguage1", "withoutLanguage");
  }

  @Test
  public void testOrderAttributeCompletionFileType() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testCompletionVariants(PlatformTestUtil.getTestName(testMethodName, true) + ".xml", "javaFiletype1", "withoutFiletype");
  }

  private void testHighlightingInIdeaProject(String path) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    IntelliJProjectUtil.markAsIntelliJPlatformProject(myFixture.getProject(), true);
    try {
      doHighlightingTest(path);
    }
    finally {
      IntelliJProjectUtil.markAsIntelliJPlatformProject(myFixture.getProject(), false);
    }
  }

  @Test
  public void testErrorHandlerExtensionInJetBrainsPlugin() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("""
      import com.intellij.openapi.diagnostic.ErrorReportSubmitter;
      public class MyErrorHandler extends ErrorReportSubmitter {}"""
    );
    doHighlightingTest("errorHandlerExtensionInJetBrainsPlugin.xml");
  }

  @Test
  public void testErrorHandlerExtensionInNonJetBrainsPlugin() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("""
      import com.intellij.openapi.diagnostic.ErrorReportSubmitter;
      public class MyErrorHandler extends ErrorReportSubmitter {}"""
    );
    doHighlightingTest("errorHandlerExtensionInNonJetBrainsPlugin.xml");
  }

  @Test
  public void testExtensionPointPresentation() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(PlatformTestUtil.getTestName(testMethodName, true) + ".xml");
    ReadAction.runBlocking(() -> {
      var element = TargetElementUtil.findTargetElement(myFixture.getEditor(), TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED);
      assertNotNull(element);
      assertEquals("Extension Point", ElementDescriptionUtil.getElementDescription(element, UsageViewTypeLocation.INSTANCE));
      assertEquals("Extension Point bar", ElementDescriptionUtil.getElementDescription(element, UsageViewNodeTextLocation.INSTANCE));
    });
  }

  @Test
  public void testLoadForDefaultProject() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    configureByFile();
    myFixture.testHighlighting(true, true, true);
  }

  @Test
  public void testSkipForDefaultProject() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    configureByFile();
    myFixture.testHighlighting(true, true, true);
  }

  @Test
  public void testCreateRequiredAttribute() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(PlatformTestUtil.getTestName(testMethodName, true) + ".xml");
    myFixture.launchAction(myFixture.findSingleIntention("Define class attribute"));
    myFixture.checkResultByFile(PlatformTestUtil.getTestName(testMethodName, true) + "_after.xml");
  }

  @Test
  public void testActionCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    configureByFile();
    myFixture.addClass("package foo.bar; public class BarAction extends com.intellij.openapi.actionSystem.AnAction { }");
    myFixture.copyFileToProject("ActionCompletionBundle.properties");

    myFixture.completeBasic();
    var lookupElements = myFixture.getLookupElements();
    assertLookupElement(lookupElements, "actionId", " \"ActionId Text\"", "ActionId description");
    assertLookupElement(lookupElements, "actionId.localized", " \"Action Localized Text\"", "Action localized description");
    assertLookupElement(lookupElements, "BarAction", " \"Action without ID Localized Text\"", "Action without ID localized description");
    assertLookupElement(lookupElements, "actionId.missing.localized", null, null);
  }

  @Test
  public void testActionOverrideTextPlaceCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    configureByFile();
    myFixture.addClass("public interface CustomPlaces { String CUSTOM=\"custom\"; }");

    myFixture.completeBasic();
    var lookupElements = myFixture.getLookupElements();
    assertLookupElement(lookupElements, "BookmarksPopup", " (BOOKMARKS_VIEW_POPUP)", "ActionPlaces");
    assertLookupElement(lookupElements, "custom", " (CUSTOM)", "CustomPlaces");
  }

  @Test
  public void testActionOverrideTextPlaceResolve() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    configureByFile();

    var reference = myFixture.getReferenceAtCaretPositionWithAssertion();
    var resolvedField = ReadAction.computeBlocking(() -> assertInstanceOf(PsiField.class, reference.resolve()));
    assertEquals("BOOKMARKS_VIEW_POPUP", resolvedField.getName());
  }

  @Test
  public void testExtensionPointNameValidity() {
    doHighlightingTestWithWeakWarnings(PlatformTestUtil.getTestName(testMethodName, true) + ".xml");
  }

  @Test
  public void testExtensionPointValidity() {
    doHighlightingTest(PlatformTestUtil.getTestName(testMethodName, true) + ".xml");
  }

  @Test
  public void testValuesMaxLengths() {
    doHighlightingTest("ValuesMaxLengths.xml");
  }

  @Test
  public void testValuesRequiredOrInvalid() {
    doHighlightingTest("ValuesRequiredOrInvalid.xml");
  }

  @Test
  public void testValuesTemplateTexts() {
    doHighlightingTest("ValuesTemplateTexts.xml");
  }

  @Test
  public void testPluginWithSinceBuildGreaterThanUntilBuild() {
    doHighlightingTest("pluginWithSinceBuildGreaterThanUntilBuild.xml");
  }

  @Test
  public void testPluginWithSinceBuildGreaterThanStrictUntilBuild() {
    doHighlightingTest("pluginWithSinceBuildGreaterThanStrictUntilBuild.xml");
  }

  @Test
  public void testProductDescriptor() {
    doHighlightingTest("productDescriptor.xml");
  }

  @Test
  public void testProductDescriptorWithPlaceholders() {
    doHighlightingTest("productDescriptorWithPlaceholders.xml");
  }

  @Test
  public void testProductDescriptorInvalid() {
    doHighlightingTest("productDescriptorInvalid.xml");
  }

  @Test
  public void testRedundantComponentInterfaceClass() {
    doHighlightingTest("redundantComponentInterfaceClass.xml");
  }

  @Test
  public void testDeprecatedImplementationDetailAttribute() {
    doHighlightingTest("deprecatedImplementationDetail.xml");
  }

  @Test
  public void testInsertHandlerForClassAttributeInvokesSmartCompletionWhenTagCompleted() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    TemplateManagerImpl.setTemplateTesting(myFixture.getTestRootDisposable());
    myFixture.configureByText(
      "plugin.xml",
      //language=XML
      """
      <idea-plugin>
        <extensionPoints>
          <extensionPoint name="testEp" interface="java.lang.Number"/>
        </extensionPoints>
        <extensions defaultExtensionNs="com.intellij">
          <<caret>
        </extensions>
      </idea-plugin>
      """
    );

    var testEpLookupElement = completeEpAndGetLookupElement("testEp");

    myFixture.getLookup().setCurrentItem(testEpLookupElement);
    EdtTestUtil.runInEdtAndWait(() -> myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR));

    assertSmartCompletionInvoked();
  }

  private LookupElement completeEpAndGetLookupElement(@SuppressWarnings("SameParameterValue") String completedLookupString) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    var elements = myFixture.completeBasic();
    assertNotNull(elements);
    assertTrue(elements.length > 0, "Should have completion elements");

    var lookupElement = (LookupElement)null;
    for (var element : elements) {
      if (completedLookupString.equals(element.getLookupString())) {
        lookupElement = element;
        break;
      }
    }
    assertNotNull(lookupElement, "Should find the '" + completedLookupString + "' item in completion");
    return lookupElement;
  }

  private void assertSmartCompletionInvoked() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    var activeTemplate = TemplateManager.getInstance(myFixture.getProject()).getActiveTemplate(myFixture.getEditor());
    var variables = activeTemplate.getVariables();
    assertEquals(1, variables.size());
    var expression = variables.getFirst().getExpression();
    assertInstanceOf((MacroCallNode.class), expression);
    var macro = ((MacroCallNode)expression).getMacro();
    if (!(macro instanceof CompleteSmartMacro)) {
      fail("Expected CompleteSmartMacro, got " + macro);
    }
  }

  private void doHighlightingTest(String... filePaths) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting(true, false, false, filePaths);
  }

  private void doHighlightingTestWithWeakWarnings(String... filePaths) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting(true, false, true, filePaths);
  }

  private static void assertLookupElement(LookupElement[] variants, String lookupText, String tailText, String typeText) {
    var lookupElement = ContainerUtil.find(variants, it -> lookupText.equals(it.getLookupString()));
    assertNotNull(lookupElement, Arrays.toString(variants));

    var presentation = new LookupElementPresentation();
    ReadAction.runBlocking(() -> lookupElement.renderElement(presentation));

    assertEquals(lookupText, presentation.getItemText());
    assertEquals(tailText, presentation.getTailText());
    assertEquals(typeText, presentation.getTypeText());
  }
}
