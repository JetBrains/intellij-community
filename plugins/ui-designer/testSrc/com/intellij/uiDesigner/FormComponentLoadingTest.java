// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.uiDesigner;

import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.JavaSdk;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.projectRoots.SdkModificator;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.testFramework.TrustedProjectsTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.uiDesigner.lw.LwComponent;
import com.intellij.uiDesigner.lw.LwContainer;
import com.intellij.uiDesigner.lw.LwIntrospectedProperty;
import com.intellij.uiDesigner.lw.LwRootContainer;
import com.intellij.uiDesigner.radComponents.RadComponent;
import com.intellij.uiDesigner.radComponents.RadContainer;
import com.intellij.uiDesigner.radComponents.RadErrorComponent;
import com.intellij.uiDesigner.radComponents.RadRootContainer;
import com.sun.tools.javac.Main;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JButton;
import javax.swing.JComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * How the GUI Designer resolves the component classes a form names, from the module the form belongs to.
 */
@TestApplication
public class FormComponentLoadingTest {
  private static final String MARKER_PROPERTY = "uiDesigner.test.payloadMarker";

  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaModuleCodeInsightFixture(PluginPathManager.getPluginHomePath("ui-designer") + "/testData");

  @TempDir
  private Path myClassesDir;
  private Path myMarkerFile;
  private JavaCodeInsightTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = codeInsightFixture.get();
    Path classesDir = myClassesDir;
    myMarkerFile = classesDir.resolve("payload-marker.txt");
    System.setProperty(MARKER_PROPERTY, myMarkerFile.toString());

    List<String> sources = List.of("beanInfoSafety/Payload.java",
                                   "beanInfoSafety/HostileComponent.java",
                                   "beanInfoSafety/HostileComponentBeanInfo.java",
                                   "enumProperty/Alignment.java",
                                   "enumProperty/EnumPropertyComponent.java");
    String[] args = new String[sources.size() + 2];
    args[0] = "-d";
    args[1] = classesDir.toString();
    for (int i = 0; i < sources.size(); i++) {
      args[i + 2] = myFixture.getTestDataPath() + "/" + sources.get(i);
    }
    assertEquals(0, Main.compile(args), "testData sources failed to compile");

    VirtualFileManager.getInstance().refreshAndFindFileByNioPath(classesDir);
    ModuleRootModificationUtil.addModuleLibrary(myFixture.getModule(), VfsUtilCore.pathToUrl(classesDir.toString()));
  }

  @AfterEach
  void tearDown() {
    try {
      System.clearProperty(MARKER_PROPERTY);
    }
    finally {
      // the trusted state is stored per path in an application level service, do not leave an explicit one behind
      TrustedProjects.setProjectTrusted(myFixture.getProject(), true);
    }
  }

  /**
   * IDEA-392515: properties are discovered by reading bytecode, so reading a form never loads, initializes or
   * introspects the classes it names - in particular the {@code Introspector} is never given the chance to
   * instantiate a {@code <Component>BeanInfo} class from the project.
   */
  @Test
  public void testReadingFormDoesNotExecuteComponentCode() throws Exception {
    VirtualFile formFile = copyForm("beanInfoSafety/TestHostileComponent.form");

    LwRootContainer rootContainer =
      LoaderFactory.getInstance(myFixture.getProject()).readRootContainer(formFile, VfsUtilCore.loadText(formFile));

    if (Files.exists(myMarkerFile)) {
      fail("Component code was executed while reading the form: " + Files.readString(myMarkerFile).trim());
    }

    LwComponent component = (LwComponent)((LwContainer)rootContainer.getComponent(0)).getComponent(0);
    assertEquals("HostileComponent", component.getComponentClassName());
    assertThat(component.getAssignedIntrospectedProperties()).extracting(LwIntrospectedProperty::getName)
      .containsExactly("label");
  }

  /**
   * A module has no JDK of its own when it is misconfigured, and when the project was never loaded because it
   * is not trusted. Reading bytecode through the module classpath alone finds nothing then, so the standard
   * Swing classes have to come from the JDK the IDE itself runs on - otherwise every single component of
   * every form turns into an error placeholder.
   */
  @Test
  public void testStandardComponentsResolveWithoutAModuleSdk() throws Exception {
    ModuleRootModificationUtil.setModuleSdk(myFixture.getModule(), null);
    VirtualFile formFile = copyForm("beanInfoSafety/TestStandardComponent.form");

    LoaderFactory loaderFactory = LoaderFactory.getInstance(myFixture.getProject());
    LwRootContainer lwRootContainer = loaderFactory.readRootContainer(formFile, VfsUtilCore.loadText(formFile));
    RadRootContainer rootContainer =
      XmlReader.createRoot(new MyModuleProvider(myFixture.getModule()), lwRootContainer, loaderFactory.getLoader(formFile), null);

    RadComponent component = ((RadContainer)rootContainer.getComponent(0)).getComponent(0);
    assertFalse(component instanceof RadErrorComponent, "form rendered as an error component: " + component);
    assertEquals(JButton.class, component.getDelegee().getClass());
  }

  /**
   * IDEA-395451: the home of an IntelliJ Platform Plugin SDK is the IDE installation, and its JDK classes come from an
   * internal JDK. The SDK has the version of that JDK, but its home holds no {@code jrt:} file system.
   */
  @Test
  public void testStandardComponentsResolveWithAnSdkWhoseHomeIsNoJdk() throws Exception {
    Sdk jdk = JavaSdk.getInstance().createJdk("IDEA-395451", System.getProperty("java.home"), false);
    SdkModificator modificator = jdk.getSdkModificator();
    modificator.setHomePath(FileUtil.toSystemIndependentName(FileUtil.createTempDirectory("ideHome", "").getPath()));
    WriteAction.runAndWait(() -> {
      modificator.commitChanges();
      ProjectJdkTable.getInstance().addJdk(jdk, myFixture.getTestRootDisposable());
    });
    ModuleRootModificationUtil.setModuleSdk(myFixture.getModule(), jdk);
    VirtualFile formFile = copyForm("beanInfoSafety/TestStandardComponent.form");

    LoaderFactory loaderFactory = LoaderFactory.getInstance(myFixture.getProject());
    LwRootContainer lwRootContainer = loaderFactory.readRootContainer(formFile, VfsUtilCore.loadText(formFile));
    RadRootContainer rootContainer =
      XmlReader.createRoot(new MyModuleProvider(myFixture.getModule()), lwRootContainer, loaderFactory.getLoader(formFile), null);

    RadComponent component = ((RadContainer)rootContainer.getComponent(0)).getComponent(0);
    assertFalse(component instanceof RadErrorComponent, "form rendered as an error component: " + component);
    assertEquals(JButton.class, component.getDelegee().getClass());
  }

  /**
   * An enum-typed property is read as an {@link com.intellij.uiDesigner.lw.EnumDescriptor} and turned into a
   * constant by {@code IntroEnumProperty}, using the enum class of the design time class loader. Resolving the
   * enum while reading the form instead would bind the value to a different class loader than the component
   * instance it is applied to, and the setter would reject it with "argument type mismatch".
   */
  @Test
  public void testEnumPropertyIsAppliedToTheComponent() throws Exception {
    VirtualFile formFile = copyForm("enumProperty/TestEnumPropertyComponent.form");

    LoaderFactory loaderFactory = LoaderFactory.getInstance(myFixture.getProject());
    LwRootContainer lwRootContainer = loaderFactory.readRootContainer(formFile, VfsUtilCore.loadText(formFile));
    RadRootContainer rootContainer =
      XmlReader.createRoot(new MyModuleProvider(myFixture.getModule()), lwRootContainer, loaderFactory.getLoader(formFile), null);

    RadComponent component = ((RadContainer)rootContainer.getComponent(0)).getComponent(0);
    assertFalse(component instanceof RadErrorComponent, "form rendered as an error component: " + component);

    JComponent delegee = component.getDelegee();
    Object alignment = delegee.getClass().getMethod("getAlignment").invoke(delegee);
    assertEquals("RIGHT", String.valueOf(alignment));
  }

  /**
   * IDEA-392515: rendering a form creates instances of the component classes it names, which runs their static
   * initializers and constructors and has the {@code Introspector} instantiate their {@code BeanInfo}. In a project
   * the user has not trusted, none of that may happen - the components become placeholders instead.
   */
  @Test
  public void testUntrustedProjectDoesNotCreateProjectComponents() {
    TrustedProjectsTestUtil.withTrustedProjectsCheckEnabled(() -> {
      TrustedProjects.setProjectTrusted(myFixture.getProject(), false);
      VirtualFile formFile = copyForm("beanInfoSafety/TestHostileComponent.form");

      LoaderFactory loaderFactory = LoaderFactory.getInstance(myFixture.getProject());
      LwRootContainer lwRootContainer = loaderFactory.readRootContainer(formFile, VfsUtilCore.loadText(formFile));
      RadRootContainer rootContainer =
        XmlReader.createRoot(new MyModuleProvider(myFixture.getModule()), lwRootContainer, loaderFactory.getLoader(formFile), null);

      if (Files.exists(myMarkerFile)) {
        fail("Component code was executed for an untrusted project: " + Files.readString(myMarkerFile).trim());
      }

      RadComponent component = ((RadContainer)rootContainer.getComponent(0)).getComponent(0);
      assertInstanceOf(RadErrorComponent.class, component);
    });
  }

  /**
   * A container element names its class too, and that class can be one of the project as well. The placeholder has
   * to take the place of that container the same way it does for an atomic component - the whole form failing to
   * read would leave the user with nothing to edit.
   */
  @Test
  public void testUntrustedProjectDoesNotCreateProjectContainers() {
    TrustedProjectsTestUtil.withTrustedProjectsCheckEnabled(() -> {
      TrustedProjects.setProjectTrusted(myFixture.getProject(), false);
      VirtualFile formFile = copyForm("beanInfoSafety/TestHostileScrollPane.form");

      LoaderFactory loaderFactory = LoaderFactory.getInstance(myFixture.getProject());
      LwRootContainer lwRootContainer = loaderFactory.readRootContainer(formFile, VfsUtilCore.loadText(formFile));
      RadRootContainer rootContainer =
        XmlReader.createRoot(new MyModuleProvider(myFixture.getModule()), lwRootContainer, loaderFactory.getLoader(formFile), null);

      if (Files.exists(myMarkerFile)) {
        fail("Component code was executed for an untrusted project: " + Files.readString(myMarkerFile).trim());
      }

      RadComponent component = ((RadContainer)rootContainer.getComponent(0)).getComponent(0);
      assertInstanceOf(RadErrorComponent.class, component);
    });
  }

  /**
   * The counterpart of {@link #testUntrustedProjectDoesNotCreateProjectComponents}: a trusted project still renders
   * the component, and the standard components of a form are never affected by trust either way.
   */
  @Test
  public void testTrustedProjectCreatesProjectComponents() throws Exception {
    VirtualFile formFile = copyForm("beanInfoSafety/TestHostileComponent.form");

    LoaderFactory loaderFactory = LoaderFactory.getInstance(myFixture.getProject());
    LwRootContainer lwRootContainer = loaderFactory.readRootContainer(formFile, VfsUtilCore.loadText(formFile));
    RadRootContainer rootContainer =
      XmlReader.createRoot(new MyModuleProvider(myFixture.getModule()), lwRootContainer, loaderFactory.getLoader(formFile), null);

    RadComponent component = ((RadContainer)rootContainer.getComponent(0)).getComponent(0);
    assertFalse(component instanceof RadErrorComponent, "form rendered as an error component: " + component);
    assertEquals("HostileComponent", component.getComponentClass().getName());
  }

  private VirtualFile copyForm(String testDataPath) {
    return myFixture.copyFileToProject(testDataPath, StringUtil.getShortName(testDataPath, '/'));
  }


  private static final class MyModuleProvider implements ModuleProvider {
    private final Module myModule;

    private MyModuleProvider(@NotNull Module module) {
      myModule = module;
    }

    @Override
    public Module getModule() {
      return myModule;
    }

    @Override
    public Project getProject() {
      return myModule.getProject();
    }
  }
}
