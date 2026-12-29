// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.uiDesigner.lw;

import com.intellij.compiler.instrumentation.InstrumentationClassFinder;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.uiDesigner.compiler.Utils;
import com.sun.tools.javac.Main;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * IDEA-392515: reading a form file must never execute code from the component classes it names.
 * {@link CompiledClassPropertiesProvider} used to do exactly that through
 * {@code Introspector.getBeanInfo()}, which loads and instantiates {@code <Component>BeanInfo}.
 */
public class AsmClassPropertiesProviderTest {
  private static final String MARKER_PROPERTY = "uiDesigner.test.payloadMarker";

  @TempDir
  private Path myOutputDir;
  private Path myMarkerFile;
  private InstrumentationClassFinder myClassFinder;

  @BeforeEach
  void setUp() throws Exception {
    myMarkerFile = myOutputDir.resolve("payload-marker.txt");
    System.setProperty(MARKER_PROPERTY, myMarkerFile.toString());

    String testDataPath = PluginPathManager.getPluginHomePath("ui-designer") + "/testData/";
    List<String> sources = List.of("beanInfoSafety/Payload.java", "beanInfoSafety/HostileComponent.java",
                                   "beanInfoSafety/HostileComponentBeanInfo.java", "beanInfoSafety/NonPublicAccessorsComponent.java",
                                   "nonBaseModuleType/TimestampComponent.java",
                                   "enumProperty/Alignment.java", "enumProperty/EnumPropertyComponent.java");
    String[] args = new String[sources.size() + 2];
    args[0] = "-d";
    args[1] = myOutputDir.toString();
    for (int i = 0; i < sources.size(); i++) {
      args[i + 2] = testDataPath + sources.get(i);
    }
    assertEquals(0, Main.compile(args), "testData sources failed to compile");

    URL platformUrl = InstrumentationClassFinder.createJDKPlatformUrl(System.getProperty("java.home"));
    myClassFinder = new InstrumentationClassFinder(new URL[]{platformUrl}, new URL[]{outputDirUrl()});
  }

  @AfterEach
  void tearDown() {
    System.clearProperty(MARKER_PROPERTY);
    if (myClassFinder != null) {
      myClassFinder.releaseResources();
      myClassFinder = null;
    }
  }

  @Test
  public void testReadingFormDoesNotExecuteComponentCode() throws Exception {
    LwRootContainer rootContainer = readHostileForm(new AsmClassPropertiesProvider(myClassFinder));

    assertNoPayloadExecuted();

    LwContainer grid = (LwContainer)rootContainer.getComponent(0);
    LwComponent component = (LwComponent)grid.getComponent(0);
    assertEquals("HostileComponent", component.getComponentClassName());
    assertThat(component.getAssignedIntrospectedProperties()).extracting(LwIntrospectedProperty::getName)
      .containsExactly("label");
  }

  /**
   * IDEA-389274: Preview reads the form through the class loader of the {@link InstrumentationClassFinder}, which
   * cannot resolve types from non-base JDK modules - it would have to define {@code java.sql.Timestamp} itself, and
   * the JVM refuses to let a class loader define anything in a {@code java.*} package. Reading bytecode sidesteps it.
   */
  @Test
  public void testComponentWithNonBaseModuleTypeIsReadableThroughTheFinder() throws Exception {
    LwRootContainer rootContainer =
      readForm("nonBaseModuleType/TestTimestampComponent.form", new AsmClassPropertiesProvider(myClassFinder));

    LwComponent component = (LwComponent)((LwContainer)rootContainer.getComponent(0)).getComponent(0);
    assertEquals("TimestampComponent", component.getComponentClassName());
    assertThat(component.getAssignedIntrospectedProperties()).extracting(LwIntrospectedProperty::getName)
      .containsExactlyInAnyOrder("label", "customValue");
  }

  /**
   * An enum-typed property carries the enum class name and the constant name, and nothing resolves the enum class:
   * loading it would run its static initializer, and would bind the value to this class loader rather than to the
   * one that owns the component instance the value is applied to.
   */
  @Test
  public void testEnumPropertyIsReadAsADescriptor() throws Exception {
    LwRootContainer rootContainer =
      readForm("enumProperty/TestEnumPropertyComponent.form", new AsmClassPropertiesProvider(myClassFinder));

    assertNoPayloadExecuted();

    LwComponent component = (LwComponent)((LwContainer)rootContainer.getComponent(0)).getComponent(0);
    LwIntrospectedProperty[] properties = component.getAssignedIntrospectedProperties();
    assertThat(properties).extracting(LwIntrospectedProperty::getName).containsExactly("alignment");

    LwIntrospectedProperty property = properties[0];
    assertInstanceOf(LwIntroEnumProperty.class, property);
    assertEquals("Alignment", property.getPropertyClassName());

    EnumDescriptor value = (EnumDescriptor)component.getPropertyValue(property);
    assertEquals("Alignment", value.getClassName());
    assertEquals("RIGHT", value.getConstantName());
  }

  /**
   * IDEA-397666: the constant name goes into generated Java source, so a name that is not an identifier must not be read.
   */
  @Test
  public void testEnumPropertyWithInvalidConstantNameIsSkipped() throws Exception {
    String formText = Files.readString(testDataFile("enumProperty/TestEnumPropertyComponent.form"));
    for (String name : List.of("RIGHT); java.lang.System.exit(0); //", "java.lang.Runtime.RIGHT", "\\u0052IGHT", "RIGHT ", "")) {
      LwRootContainer rootContainer = Utils.getRootContainer(formText.replace("value=\"RIGHT\"", "value=\"" + name + "\""),
                                                             new AsmClassPropertiesProvider(myClassFinder));
      LwComponent component = (LwComponent)((LwContainer)rootContainer.getComponent(0)).getComponent(0);
      assertThat(component.getAssignedIntrospectedProperties()).as("constant name '%s'", name).isEmpty();
    }
  }

  /**
   * The finder of a form editor outlives a single read, so the jars of the module are released after each one. It has
   * to stay usable across that, and it has to pick up what the last build produced rather than answer from the classes
   * it read before.
   */
  @Test
  public void testFinderIsUsableAfterItsClasspathIsReleased() throws Exception {
    HashMap<String, LwIntrospectedProperty> before =
      new AsmClassPropertiesProvider(myClassFinder).getLwProperties("EnumPropertyComponent");
    assertThat(before.keySet()).contains("alignment").doesNotContain("title");

    myClassFinder.releaseClasspathResources();

    // same roots, so the same properties - a released finder that could not read its roots again would return null here
    HashMap<String, LwIntrospectedProperty> afterRelease =
      new AsmClassPropertiesProvider(myClassFinder).getLwProperties("EnumPropertyComponent");
    assertNotNull(afterRelease, "the finder stopped resolving its classpath after being released");
    assertThat(afterRelease.keySet()).contains("alignment").doesNotContain("title");

    // recompile the component with a second property, as a build would
    Path source = myOutputDir.resolve("EnumPropertyComponent.java");
    Files.writeString(source, """
      import javax.swing.*;

      public class EnumPropertyComponent extends JPanel {
        private Alignment alignment = Alignment.LEFT;
        private String title = "";

        public Alignment getAlignment() { return alignment; }
        public void setAlignment(Alignment alignment) { this.alignment = alignment; }
        public String getTitle() { return title; }
        public void setTitle(String title) { this.title = title; }
      }
      """);
    assertEquals(0, Main.compile(new String[]{"-d", myOutputDir.toString(), "-classpath", myOutputDir.toString(),
      source.toString()}));

    myClassFinder.releaseClasspathResources();

    HashMap<String, LwIntrospectedProperty> afterRebuild =
      new AsmClassPropertiesProvider(myClassFinder).getLwProperties("EnumPropertyComponent");
    assertNotNull(afterRebuild);
    assertThat(afterRebuild.keySet()).contains("alignment", "title");
  }

  @Test
  public void testUnknownComponentClassHasNoProperties() {
    // null (rather than an empty map) is what makes XmlReader render a per-component error placeholder
    assertNull(new AsmClassPropertiesProvider(myClassFinder).getLwProperties("no.such.Component"));
  }

  @Test
  public void testOnlyPublicInstanceAccessorsAreProperties() {
    HashMap<String, LwIntrospectedProperty> properties =
      new AsmClassPropertiesProvider(myClassFinder).getLwProperties("NonPublicAccessorsComponent");
    assertNotNull(properties);

    assertThat(properties.keySet()).contains("publicProperty");
    assertThat(properties.keySet())
      .doesNotContain("privateProperty", "protectedProperty", "packageLocalProperty", "staticProperty");
  }

  private static LwRootContainer readHostileForm(PropertiesProvider provider) throws Exception {
    return readForm("beanInfoSafety/TestHostileComponent.form", provider);
  }

  private static LwRootContainer readForm(String testDataPath, PropertiesProvider provider) throws Exception {
    return Utils.getRootContainer(Files.readString(testDataFile(testDataPath)), provider);
  }

  private static Path testDataFile(String testDataPath) {
    return Path.of(PluginPathManager.getPluginHomePath("ui-designer"), "testData", testDataPath);
  }

  private void assertNoPayloadExecuted() throws Exception {
    if (Files.exists(myMarkerFile)) {
      fail("Component code was executed while reading the form: " + Files.readString(myMarkerFile).trim());
    }
  }

  private URL outputDirUrl() throws Exception {
    return new File(myOutputDir.toString()).toURI().toURL();
  }
}
