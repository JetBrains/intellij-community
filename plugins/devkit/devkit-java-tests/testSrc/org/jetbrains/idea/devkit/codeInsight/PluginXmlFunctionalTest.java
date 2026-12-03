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
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.extensions.LoadingOrder;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.project.IntelliJProjectUtil;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.roots.SourceFolder;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.ElementDescriptionUtil;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiPolyVariantReference;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.builders.JavaModuleFixtureBuilder;
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory;
import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase;
import com.intellij.testFramework.fixtures.TempDirTestFixture;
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

import java.io.IOException;
import java.util.List;

@TestDataPath("$CONTENT_ROOT/testData/codeInsight")
public class PluginXmlFunctionalTest extends JavaCodeInsightFixtureTestCase {
  private TempDirTestFixture myTempDirFixture;

  @Override
  protected void setUp() throws Exception {
    super.setUp();
    myTempDirFixture = IdeaTestFixtureFactory.getFixtureFactory().createTempDirTestFixture();
    myTempDirFixture.setUp();
    myFixture.enableInspections(new PluginXmlDomInspection(), new XmlUnresolvedReferenceInspection());
    RecursionManager.assertOnRecursionPrevention(getTestRootDisposable());
  }

  @Override
  protected void tearDown() throws Exception {
    try {
      myTempDirFixture.tearDown();
    }
    catch (Throwable e) {
      addSuppressedException(e);
    }
    finally {
      myTempDirFixture = null;
      super.tearDown();
    }
  }

  @Override
  protected String getBasePath() {
    return DevkitJavaTestsUtil.TESTDATA_PATH + "codeInsight";
  }

  @Override
  protected void tuneFixture(JavaModuleFixtureBuilder moduleBuilder) throws Exception {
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
  }

  // Gradle-like setup, but JBList not in Library
  public void testListenerUnresolvedTargetPlatform() {
    doHighlightingTest("ListenersUnresolvedTargetPlatform.xml");
  }

  public void testExtensionI18n() {
    IntelliJProjectUtil.markAsIntelliJPlatformProject(getProject(), true);
    doHighlightingTest("extensionI18n.xml", "MyBundle.properties", "AnotherBundle.properties");
  }

  public void testResourceBundleResolvesAfterBundleAdded() {
    myFixture.configureByText("plugin.xml", "<idea-plugin><resource-bundle>messages.Late<caret>Bundle</resource-bundle></idea-plugin>");
    var reference = (PsiPolyVariantReference)myFixture.getReferenceAtCaretPositionWithAssertion();
    assertEmpty(reference.multiResolve(false));

    myFixture.addFileToProject("messages/LateBundle.properties", "key=value");
    assertSize(1, reference.multiResolve(false));
  }

  public void testResourceBundleResolvesAfterBundlesCombined() {
    PropertiesFile first = PropertiesImplUtil.getPropertiesFile(myFixture.addFileToProject("messages/First.properties", "key=value"));
    PropertiesFile second = PropertiesImplUtil.getPropertiesFile(myFixture.addFileToProject("messages/Second.properties", "key=value"));
    myFixture.configureByText("plugin.xml", "<idea-plugin><resource-bundle>messages.Comb<caret>ined</resource-bundle></idea-plugin>");
    var reference = (PsiPolyVariantReference)myFixture.getReferenceAtCaretPositionWithAssertion();
    assertEmpty(reference.multiResolve(false));

    ResourceBundleManager manager = ResourceBundleManager.getInstance(getProject());
    manager.combineToResourceBundle(List.of(first, second), "Combined");
    assertSize(2, reference.multiResolve(false));

    manager.dissociateResourceBundle(first.getResourceBundle());
    assertEmpty(reference.multiResolve(false));
  }

  public void testMessageBundleViaIncluding() {
    myFixture.copyFileToProject("messageBundleIncluding.xml", "META-INF/messageBundleIncluding.xml");
    myFixture.copyFileToProject("messageBundleViaIncluding.xml", "META-INF/messageBundleViaIncluding.xml");
    doHighlightingTest("META-INF/messageBundleViaIncluding.xml", "MyBundle.properties");
  }

  public void testExtensionsHighlighting() {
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

  public void testTechnologyInstallPluginIds() {
    addPluginXml("resolvedPlugin", """
          <id>com.resolved.plugin</id>
      """
    );
    doHighlightingTest("technologyInstallPluginIds.xml");
  }

  public void testTechnologyInstallPluginIdsCompletion() {
    addPluginXml("resolvedPlugin", """
          <id>com.resolved.plugin</id>
      """
    );
    myFixture.configureByFile("technologyInstallPluginIdsCompletion.xml");
    myFixture.completeBasic();
    assertContainsElements(myFixture.getLookupElementStrings(), "com.resolved.plugin");
  }

  public void testExtensionsDependencies() {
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

  public void testExtensionsInheritDependenciesThroughXInclude() throws IOException {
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
    ApplicationManager.getApplication().runWriteAction(
      (Computable<SourceFolder>)() -> PsiTestUtil.addSourceContentToRoots(getModule(), myTempDirFixture.getFile("main"))
    );

    myFixture.configureFromExistingVirtualFile(extraFile);
    doHighlightingTest();
  }

  public void testExtensionsInheritDependenciesAfterXIncludeIsAdded() throws IOException {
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
    ApplicationManager.getApplication().runWriteAction(
      (Computable<SourceFolder>)() -> PsiTestUtil.addSourceContentToRoots(getModule(), myTempDirFixture.getFile("main"))
    );

    myFixture.configureFromExistingVirtualFile(extraFile);
    assertTrue(ContainerUtil.exists(myFixture.doHighlighting(), info -> "Missing dependency declaration for using extension point 'q.ep'".equals(info.getDescription())));

    var document = FileDocumentManager.getInstance().getDocument(pluginXml);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
      document.insertString(document.getText().indexOf("</idea-plugin>"), "  <xi:include href=\"extra.xml\"/>\n");
      PsiDocumentManager.getInstance(getProject()).commitDocument(document);
    });

    doHighlightingTest();
  }

  private VirtualFile addExtensionsModule(String name) {
    try {
      var moduleDescriptorFilename = name + ".xml";
      var moduleRoot = myFixture.getTempDirFixture().findOrCreateDir(name);
      var file = myFixture.copyFileToProject(moduleDescriptorFilename, "/" + name + "/" + moduleDescriptorFilename);
      var dependencyModule = PsiTestUtil.addModule(getProject(), JavaModuleType.getModuleType(), name, moduleRoot);
      ModuleRootModificationUtil.setModuleSdk(dependencyModule, IdeaTestUtil.getMockJdk17());
      ModuleRootModificationUtil.addDependency(getModule(), dependencyModule);
      return file;
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  public void testDependsHighlighting() {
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

  public void testDependsConfigFileCompletion() {
    myFixture.copyFileToProject("ExtensionsHighlighting.xml", "META-INF/used.xml");
    myFixture.copyFileToProject("ExtensionsHighlighting.xml", "META-INF/optional.xml");
    myFixture.copyFileToProject("ExtensionsHighlighting.xml", "META-INF/optional2.xml");
    configureByFile();

    myFixture.completeBasic();
    assertSameElements(myFixture.getLookupElementStrings(), "optional.xml", "optional2.xml");
  }

  public void testDependsCompletion() {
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
    assertContainsElements(
      myFixture.getLookupElementStrings(),
      "com.intellij.modules.vcs",
      "com.intellij.modules.lang", "com.intellij.modules.lang.another",
      "com.intellij.custom",
      "com.intellij.modules.os.mac", "com.intellij.modules.os.windows"
    );
  }

  private void configureByFile() {
    myFixture.configureFromExistingVirtualFile(myFixture.copyFileToProject(getTestName(false) + ".xml", "META-INF/plugin.xml"));
  }

  public void testExtensionQualifiedName() {
    myFixture.addClass("package foo; public class MyRunnable implements java.lang.Runnable {}");
    configureByFile();
    myFixture.checkHighlighting(false, false, false);
  }

  public void testExtensionQualifiedNameUnnecessaryDeclaration() {
    doHighlightingTest("ExtensionQualifiedNameUnnecessaryDeclaration.xml");
  }

  public void testInnerClassReferenceHighlighting() {
    myFixture.addClass("package foo; public class Foo { public static class Fubar {} }");
    myFixture.testHighlighting("innerClassReferenceHighlighting.xml");
  }

  public void testInnerClassCompletion() {
    myFixture.addClass("package foo; public class Foo { public static class Fubar {} }");
    myFixture.configureByFile(getTestName(false) + ".xml");
    myFixture.completeBasic();
    myFixture.type('\n');
    myFixture.checkResultByFile(getTestName(false) + "_after.xml");
  }

  public void testInnerClassCompletionInService() {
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
    myFixture.configureByFile(getTestName(false) + ".xml");
    myFixture.completeBasic();
    myFixture.type('\n');
    myFixture.checkResultByFile(getTestName(false) + "_after.xml");
  }

  public void testInnerClassSmartCompletion() {
    myFixture.addClass("package foo; public class Foo { public static class Fubar extends Foo {} }");
    myFixture.configureByFile(getTestName(false) + ".xml");
    myFixture.complete(CompletionType.SMART);
    myFixture.checkResultByFile(getTestName(false) + "_after.xml");
  }

  public void testResolveExtensionsFromDependentDescriptor() {
    addPluginXml("xxx", """
          <id>com.intellij.xxx</id>
          <extensionPoints>
              <extensionPoint name="completion.contributor"/>
          </extensionPoints>
      """
    );

    myFixture.copyFileToProject(getTestName(false) + "_main.xml", "META-INF/plugin.xml");
    myFixture.configureFromExistingVirtualFile(myFixture.copyFileToProject(getTestName(false) + "_dependent.xml", "META-INF/dep.xml"));
    ApplicationManager.getApplication().runWriteAction(
      (Computable<SourceFolder>)() -> PsiTestUtil.addSourceContentToRoots(getModule(), myTempDirFixture.getFile(""))
    );

    myFixture.checkHighlighting(false, false, false);
  }

  private void addPluginXml(String root, @Language("HTML") String text) {
    try {
      myTempDirFixture.createFile(root + "/META-INF/plugin.xml", "<idea-plugin>" + text + "</idea-plugin>");
      ApplicationManager.getApplication().runWriteAction(
        (ThrowableComputable<SourceFolder, RuntimeException>)() -> PsiTestUtil.addSourceContentToRoots(getModule(), myTempDirFixture.getFile(root))
      );
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  public void testNoWordCompletionInClassPlaces() {
    myFixture.addClass("package foo; public class FooFooFooFooFoo { }");
    myFixture.addClass("package foo; public interface ExtIntf { }");

    myFixture.configureByFile(getTestName(false) + ".xml");
    myFixture.completeBasic();
    myFixture.type('\'');
    myFixture.checkResultByFile(getTestName(false) + "_after.xml");
  }

  public void testNoClassCompletionOutsideJavaReferences() {
    myFixture.addClass("package foo; public class FooFooFooFooFoo { }");

    myFixture.configureByFile(getTestName(false) + ".xml");
    myFixture.completeBasic();
    myFixture.checkResultByFile(getTestName(false) + "_after.xml");
  }

  public void testShowPackagesInActionClass() {
    myFixture.addClass("package foo.bar; public class BarAction extends com.intellij.openapi.actionSystem.AnAction { }");
    myFixture.addClass("package foo.goo; public class GooAction extends com.intellij.openapi.actionSystem.AnAction { }");
    myFixture.configureByFile(getTestName(false) + ".xml");
    myFixture.completeBasic();
    assertSameElements(myFixture.getLookupElementStrings(), "bar", "goo");
    assertNotNull(
      toString(myFixture.getLookup().getAdvertisements()),
      ContainerUtil.find(
        myFixture.getLookup().getAdvertisements(),
        it -> it.contains("to see inheritors of com.intellij.openapi.actionSystem.AnAction")
      )
    );
  }

  public void testShowAnActionInheritorsOnSmartCompletion() {
    myFixture.addClass("package foo.bar; public class BarAction extends com.intellij.openapi.actionSystem.AnAction { }");
    myFixture.addClass("package foo.goo; public class GooAction extends com.intellij.openapi.actionSystem.AnAction { }");
    myFixture.addClass("package another.goo; public class AnotherAction extends com.intellij.openapi.actionSystem.AnAction { }");
    myFixture.configureByFile(getTestName(false) + ".xml");
    myFixture.complete(CompletionType.SMART);
    assertSameElements(myFixture.getLookupElementStrings(), List.of("foo.bar.BarAction", "foo.goo.GooAction"));
    assertNull(
      toString(myFixture.getLookup().getAdvertisements()),
      ContainerUtil.find(
        myFixture.getLookup().getAdvertisements(),
        it -> it.contains("to see inheritors of com.intellij.openapi.actionSystem.AnAction")
      )
    );
  }

  public void testExtensionsSpecifyDefaultExtensionNs() {
    doHighlightingTest("extensionsSpecifyDefaultExtensionNs.xml");
  }

  public void testDeprecatedExtensionAttribute() {
    myFixture.enableInspections(DeprecatedClassUsageInspection.class);
    doHighlightingTest("deprecatedExtensionAttribute.xml", "MyExtBean.java");
  }

  public void testDeprecatedAttributes() {
    doHighlightingTest("deprecatedAttributes.xml");
  }

  public void testExtensionAttributeDeclaredUsingAccessors() {
    doHighlightingTest("extensionAttributeWithAccessors.xml", "ExtBeanWithAccessors.java");
  }

  public void testExtensionWithInnerTags() {
    doHighlightingTest("extensionWithInnerTags.xml", "ExtBeanWithInnerTags.java");
  }

  public void testExtensionBeanWithDefaultValuesInAnnotations() {
    doHighlightingTest("extensionWithDefaultValuesInAnnotations.xml", "ExtBeanWithDefaultValuesInAnnotations.java");
  }

  public void testExtensionDefinesWithAttributeViaAnnotation() {
    doHighlightingTest("extensionDefinesWithAttributeViaAnnotation.xml", "ExtensionDefinesWithAttributeViaAnnotation.java");
  }

  public void testExtensionDefinesWithAttributeViaAnnotationCompletion() {
    myFixture.copyFileToProject("ExtensionDefinesWithAttributeViaAnnotation.java");
    myFixture.testCompletionVariants(
      "extensionDefinesWithAttributeViaAnnotation-completion.xml",
      "customAttributeName", "myAttributeWithoutAnnotation"
    );
  }

  public void testExtensionDefinesWithTagViaAnnotation() {
    doHighlightingTest("extensionDefinesWithTagViaAnnotation.xml", "ExtensionDefinesWithTagViaAnnotation.java");
  }

  public void testExtensionDefinesWithTagViaAnnotationCompletion() {
    myFixture.copyFileToProject("ExtensionDefinesWithTagViaAnnotation.java");
    myFixture.testCompletionVariants(
      "extensionDefinesWithTagViaAnnotation-completion.xml",
      "myTag", "myTagWithoutAnnotation"
    );
  }

  public void testActionExtensionPointAttributeHighlighting() {
    myFixture.addClass("package foo.bar; public class BarAction extends com.intellij.openapi.actionSystem.AnAction { }");
    doHighlightingTest("actionExtensionPointAttribute.xml", "MyActionAttributeEPBean.java");
  }

  public void testLanguageAttributeHighlighting() {
    myFixture.allowTreeAccessForFile(myFixture.copyFileToProject("MyLanguage.java"));
    doHighlightingTest("languageAttribute.xml", "MyLanguageAttributeEPBean.java");
  }

  public void testLanguageAttributeCompletion() {
    myFixture.allowTreeAccessForFile(myFixture.copyFileToProject("MyLanguage.java"));
    myFixture.allowTreeAccessForFile(myFixture.copyFileToProject("MyLanguageAttributeEPBean.java"));
    myFixture.configureByFile("languageAttribute.xml");

    var lookupElements = myFixture.complete(CompletionType.BASIC);
    assertLookupElement(lookupElements, "MyAnonymousLanguageID", null, "MyLanguage.MySubLanguage");
    assertLookupElement(lookupElements, "MyLanguageID", null, "MyLanguage");
  }

  public void testIconAttribute() {
    myFixture.addClass("package foo; public class FooAction extends com.intellij.openapi.actionSystem.AnAction { }");

    myFixture.enableInspections(DeprecatedClassUsageInspection.class);
    addIconClasses();
    doHighlightingTest("iconAttribute.xml", "MyIconAttributeEPBean.java");
  }

  public void testIconAttributeCompletion() {
    addIconClasses();
    myFixture.configureByFile("iconAttributeCompletion.xml");
    Registry.get("ide.completion.variant.limit").setValue("5000", getTestRootDisposable());
    myFixture.completeBasic();

    var lookupElementStrings = myFixture.getLookupElementStrings();
    assertContainsElements(
      lookupElementStrings,
      "AllIcons.Providers.Mysql",
      "MyIcons.MyCustomIcon",
      "my.FqnIcons.MyFqnIcon", "my.FqnIcons.Inner.MyInnerFqnIcon"
    );
  }

  private void addIconClasses() {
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

  public void testPluginWithModules() {
    doHighlightingTest("pluginWithModules.xml");
  }

  public void testPluginAttributes() {
    myFixture.addFileToProject("com/intellij/package-info.java", "package com.intellij;");
    doHighlightingTest("pluginAttributes.xml");
  }

  public void testPluginWith99InUntilBuild() {
    doHighlightingTest("pluginWith99InUntilBuild.xml");
  }

  public void testPluginWith9999InUntilBuild() {
    doHighlightingTest("pluginWith9999InUntilBuild.xml");
  }

  public void testPluginWith9999InStrictUntilBuild() {
    doHighlightingTest("pluginWith9999InStrictUntilBuild.xml");
  }

  public void testPluginForOldIdeWith9999InUntilBuild() {
    doHighlightingTest("pluginForOldIdeWith9999InUntilBuild.xml");
  }

  public void testPluginWith10000InUntilBuild() {
    doHighlightingTest("pluginWith10000InUntilBuild.xml");
  }

  public void testPluginWithStarInUntilBuild() {
    doHighlightingTest("pluginWithStarInUntilBuild.xml");
  }

  public void testPluginWithBranchNumberInUntilBuild() {
    doHighlightingTest("pluginWithBranchNumberInUntilBuild.xml");
  }

  public void testPluginWithInvalidSinceUntilBuild() {
    doHighlightingTest("pluginWithInvalidSinceUntilBuild.xml");
  }

  public void testReplaceBigNumberInUntilBuildWithStarQuickFix() {
    myFixture.configureByFile("pluginWithBigNumberInUntilBuild_before.xml");
    myFixture.launchAction(myFixture.findSingleIntention("Change 'until-build'"));
    myFixture.checkResultByFile("pluginWithBigNumberInUntilBuild_after.xml");
  }

  public void testPluginWithXInclude() {
    myFixture.copyFileToProject("pluginWithXInclude.xml", "META-INF/pluginWithXInclude.xml");
    myFixture.copyFileToProject("pluginWithXInclude-extensionPoints.xml", "META-INF/pluginWithXInclude-extensionPoints.xml");
    myFixture.copyFileToProject("pluginWithXInclude-extensionPointsWithModule.xml", "META-INF/pluginWithXInclude-extensionPointsWithModule.xml");
    myFixture.enableInspections(new XmlPathReferenceInspection());
    doHighlightingTest("META-INF/pluginWithXInclude.xml");
  }

  public void testPluginXmlInIdeaProjectWithoutVendor() {
    testHighlightingInIdeaProject("pluginWithoutVendor.xml");
  }

  public void testPluginXmlInIdeaProjectWithThirdPartyVendor() {
    testHighlightingInIdeaProject("pluginWithThirdPartyVendor.xml");
  }

  public void testPluginWithJetBrainsAsVendor() {
    testHighlightingInIdeaProject("pluginWithJetBrainsAsVendor.xml");
  }

  public void testPluginWithJetBrainsAndMeAsVendor() {
    testHighlightingInIdeaProject("pluginWithJetBrainsAndMeAsVendor.xml");
  }

  public void testPluginXmlInIdeaProjectWithAndroidId() {
    testHighlightingInIdeaProject("pluginWithAndroidIdVendor.xml");
  }

  public void testSpecifyJetBrainsAsVendorQuickFix() {
    IntelliJProjectUtil.markAsIntelliJPlatformProject(getProject(), true);
    try {
      myFixture.configureByFile("pluginWithoutVendor_before.xml");
      var fix = myFixture.findSingleIntention("Specify JetBrains");
      myFixture.launchAction(fix);
      myFixture.checkResultByFile("pluginWithoutVendor_after.xml");
    }
    finally {
      IntelliJProjectUtil.markAsIntelliJPlatformProject(getProject(), false);
    }
  }

  public void testPluginWithoutVersion() {
    doHighlightingTest("pluginWithoutVersion.xml");
    testHighlightingInIdeaProject("pluginWithoutVersion.xml");
  }

  public void testOrderAttributeHighlighting() {
    doHighlightingTest("orderAttributeHighlighting.xml");
  }

  // separate tests for 'order' attribute completion because cannot test all cases with completeBasicAllCarets

  public void testOrderAttributeCompletionKeywordsInEmptyValue() {
    myFixture.testCompletionVariants(
      getTestName(true) + ".xml",
      LoadingOrder.FIRST_STR, LoadingOrder.LAST_STR,
      LoadingOrder.BEFORE_STR.trim(), LoadingOrder.AFTER_STR.trim()
    );
  }

  public void testOrderAttributeCompletionBeforeKeyword() {
    myFixture.testCompletion(getTestName(true) + ".xml", getTestName(true) + "_after.xml");
  }

  public void testOrderAttributeCompletionKeywords() {
    // no first/last because there's already 'first'
    myFixture.testCompletionVariants(
      getTestName(true) + ".xml",
      LoadingOrder.BEFORE_STR.trim(), LoadingOrder.AFTER_STR.trim()
    );
  }

  public void testOrderAttributeCompletionIds() {
    myFixture.testCompletionVariants(getTestName(true) + ".xml", "id1", "id2", "id3");
  }

  public void testOrderAttributeCompletionIdsWithFirst() {
    myFixture.testCompletionVariants(getTestName(true) + ".xml", "id1", "id2", "id3");
  }

  public void testOrderAttributeCompletionFirstKeywordWithId() {
    myFixture.testCompletion(getTestName(true) + ".xml", getTestName(true) + "_after.xml");
  }

  public void testOrderAttributeCompletionLanguage() {
    myFixture.testCompletionVariants(getTestName(true) + ".xml", "anyLanguage", "javaLanguage1", "withoutLanguage");
  }

  public void testOrderAttributeCompletionFileType() {
    myFixture.testCompletionVariants(getTestName(true) + ".xml", "javaFiletype1", "withoutFiletype");
  }

  private void testHighlightingInIdeaProject(String path) {
    IntelliJProjectUtil.markAsIntelliJPlatformProject(getProject(), true);
    try {
      doHighlightingTest(path);
    }
    finally {
      IntelliJProjectUtil.markAsIntelliJPlatformProject(getProject(), false);
    }
  }

  public void testErrorHandlerExtensionInJetBrainsPlugin() {
    myFixture.addClass("""
      import com.intellij.openapi.diagnostic.ErrorReportSubmitter;
      public class MyErrorHandler extends ErrorReportSubmitter {}"""
    );
    doHighlightingTest("errorHandlerExtensionInJetBrainsPlugin.xml");
  }

  public void testErrorHandlerExtensionInNonJetBrainsPlugin() {
    myFixture.addClass("""
      import com.intellij.openapi.diagnostic.ErrorReportSubmitter;
      public class MyErrorHandler extends ErrorReportSubmitter {}"""
    );
    doHighlightingTest("errorHandlerExtensionInNonJetBrainsPlugin.xml");
  }

  public void testExtensionPointPresentation() {
    myFixture.configureByFile(getTestName(true) + ".xml");
    var element = TargetElementUtil.findTargetElement(myFixture.getEditor(), TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED);
    assertNotNull(element);
    assertEquals("Extension Point", ElementDescriptionUtil.getElementDescription(element, UsageViewTypeLocation.INSTANCE));
    assertEquals("Extension Point bar", ElementDescriptionUtil.getElementDescription(element, UsageViewNodeTextLocation.INSTANCE));
  }

  public void testLoadForDefaultProject() {
    configureByFile();
    myFixture.testHighlighting(true, true, true);
  }

  public void testSkipForDefaultProject() {
    configureByFile();
    myFixture.testHighlighting(true, true, true);
  }

  public void testCreateRequiredAttribute() {
    myFixture.configureByFile(getTestName(true) + ".xml");
    myFixture.launchAction(myFixture.findSingleIntention("Define class attribute"));
    myFixture.checkResultByFile(getTestName(true) + "_after.xml");
  }

  public void testActionCompletion() {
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

  public void testActionOverrideTextPlaceCompletion() {
    configureByFile();
    myFixture.addClass("public interface CustomPlaces { String CUSTOM=\"custom\"; }");

    myFixture.completeBasic();
    var lookupElements = myFixture.getLookupElements();
    assertLookupElement(lookupElements, "BookmarksPopup", " (BOOKMARKS_VIEW_POPUP)", "ActionPlaces");
    assertLookupElement(lookupElements, "custom", " (CUSTOM)", "CustomPlaces");
  }

  public void testActionOverrideTextPlaceResolve() {
    configureByFile();

    var reference = myFixture.getReferenceAtCaretPositionWithAssertion();
    var resolvedField = assertInstanceOf(reference.resolve(), PsiField.class);
    assertEquals("BOOKMARKS_VIEW_POPUP", resolvedField.getName());
  }

  public void testExtensionPointNameValidity() {
    doHighlightingTestWithWeakWarnings(getTestName(true) + ".xml");
  }

  public void testExtensionPointValidity() {
    doHighlightingTest(getTestName(true) + ".xml");
  }

  public void testValuesMaxLengths() {
    doHighlightingTest("ValuesMaxLengths.xml");
  }

  public void testValuesRequiredOrInvalid() {
    doHighlightingTest("ValuesRequiredOrInvalid.xml");
  }

  public void testValuesTemplateTexts() {
    doHighlightingTest("ValuesTemplateTexts.xml");
  }

  public void testPluginWithSinceBuildGreaterThanUntilBuild() {
    doHighlightingTest("pluginWithSinceBuildGreaterThanUntilBuild.xml");
  }

  public void testPluginWithSinceBuildGreaterThanStrictUntilBuild() {
    doHighlightingTest("pluginWithSinceBuildGreaterThanStrictUntilBuild.xml");
  }

  public void testProductDescriptor() {
    doHighlightingTest("productDescriptor.xml");
  }

  public void testProductDescriptorWithPlaceholders() {
    doHighlightingTest("productDescriptorWithPlaceholders.xml");
  }

  public void testProductDescriptorInvalid() {
    doHighlightingTest("productDescriptorInvalid.xml");
  }

  public void testRedundantComponentInterfaceClass() {
    doHighlightingTest("redundantComponentInterfaceClass.xml");
  }

  public void testDeprecatedImplementationDetailAttribute() {
    doHighlightingTest("deprecatedImplementationDetail.xml");
  }

  public void testInsertHandlerForClassAttributeInvokesSmartCompletionWhenTagCompleted() {
    TemplateManagerImpl.setTemplateTesting(getTestRootDisposable());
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
    myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR);

    assertSmartCompletionInvoked();
  }

  private LookupElement completeEpAndGetLookupElement(@SuppressWarnings("SameParameterValue") String completedLookupString) {
    var elements = myFixture.completeBasic();
    assertNotNull(elements);
    assertTrue("Should have completion elements", elements.length > 0);

    var lookupElement = (LookupElement)null;
    for (var element : elements) {
      if (completedLookupString.equals(element.getLookupString())) {
        lookupElement = element;
        break;
      }
    }
    assertNotNull("Should find the '" + completedLookupString + "' item in completion", lookupElement);
    return lookupElement;
  }

  private void assertSmartCompletionInvoked() {
    var activeTemplate = TemplateManager.getInstance(getProject()).getActiveTemplate(myFixture.getEditor());
    var variables = activeTemplate.getVariables();
    assertSize(1, variables);
    var expression = variables.getFirst().getExpression();
    assertInstanceOf(expression, (MacroCallNode.class));
    var macro = ((MacroCallNode)expression).getMacro();
    if (!(macro instanceof CompleteSmartMacro)) {
      fail("Expected CompleteSmartMacro, got " + macro);
    }
  }

  private void doHighlightingTest(String... filePaths) {
    myFixture.testHighlighting(true, false, false, filePaths);
  }

  private void doHighlightingTestWithWeakWarnings(String... filePaths) {
    myFixture.testHighlighting(true, false, true, filePaths);
  }

  private static void assertLookupElement(LookupElement[] variants, String lookupText, String tailText, String typeText) {
    var lookupElement = ContainerUtil.find(variants, it -> lookupText.equals(it.getLookupString()));
    assertNotNull(toString(variants, "\n"), lookupElement);

    var presentation = new LookupElementPresentation();
    lookupElement.renderElement(presentation);

    assertEquals(lookupText, presentation.getItemText());
    assertEquals(tailText, presentation.getTailText());
    assertEquals(typeText, presentation.getTypeText());
  }
}
