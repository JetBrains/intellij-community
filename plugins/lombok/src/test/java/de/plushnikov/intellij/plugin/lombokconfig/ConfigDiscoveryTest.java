// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.lombokconfig;

import com.intellij.mock.MockDumbService;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiFile;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.util.indexing.FileBasedIndex;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.MockitoSession;
import org.mockito.quality.Strictness;

import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static org.hamcrest.CoreMatchers.hasItems;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.when;

@TestApplication
public class ConfigDiscoveryTest {

  private static final String EXPECTED_VALUE = "xyz";
  private ConfigDiscovery discovery;
  private MockitoSession mockitoSession;

  @Mock
  private FileBasedIndex fileBasedIndex;

  @Mock
  private MyProject project;
  @Mock
  private PsiClass psiClass;
  @Mock
  private PsiFile psiFile;
  @Mock
  private VirtualFile virtualFile;
  @Mock
  private VirtualFile parentVirtualFile;
  @Mock
  private VirtualFile parentParVirtualFile;
  @Mock
  private VirtualFile parentParParVirtualFile;
  @Mock
  private VirtualFile parentParParParVirtualFile;

  @BeforeEach
  public void setUp() {
    mockitoSession = Mockito.mockitoSession().initMocks(this).strictness(Strictness.LENIENT).startMocking();
    discovery = new ConfigDiscovery() {
      @Override
      protected FileBasedIndex getFileBasedIndex() {
        return fileBasedIndex;
      }

      @Override
      protected @NotNull Collection<String> discoverPropertyWithCache(@NotNull ConfigKey configKey,
                                                                      @NotNull PsiFile psiFile) {
        return super.discoverProperty(configKey, psiFile);
      }
    };

    when(project.getService(DumbService.class)).thenReturn(new MockDumbService(project));
    when(psiFile.getProject()).thenReturn(project);
    when(psiClass.getContainingFile()).thenReturn(psiFile);
    when(psiFile.getOriginalFile()).thenReturn(psiFile);
    when(psiFile.getVirtualFile()).thenReturn(virtualFile);
    when(virtualFile.getParent()).thenReturn(parentVirtualFile);
    when(parentVirtualFile.getParent()).thenReturn(parentParVirtualFile);
    when(parentParVirtualFile.getParent()).thenReturn(parentParParVirtualFile);
    when(parentParParVirtualFile.getParent()).thenReturn(parentParParParVirtualFile);
  }

  @AfterEach
  public void tearDown() {
    mockitoSession.finishMocking();
  }

  @Test
  public void testDefaultStringConfigProperties() {
    final String property = discovery.getStringLombokConfigProperty(ConfigKey.ACCESSORS_CHAIN, psiClass);
    assertNotNull(property);
    assertEquals(ConfigKey.ACCESSORS_CHAIN.getConfigDefaultValue(), property);
  }

  @Test
  public void testStringConfigPropertySameDirectory() {
    final ConfigKey configKey = ConfigKey.ACCESSORS_CHAIN;
    when(fileBasedIndex.getValues(eq(LombokConfigIndex.NAME), eq(configKey), isA(GlobalSearchScope.class)))
      .thenReturn(makeValue(EXPECTED_VALUE));

    final String property = discovery.getStringLombokConfigProperty(configKey, psiClass);
    assertNotNull(property);
    assertEquals(EXPECTED_VALUE, property);
  }

  @Test
  public void testStringConfigPropertySubDirectory() {
    final ConfigKey configKey = ConfigKey.ACCESSORS_CHAIN;
    when(fileBasedIndex.getValues(eq(LombokConfigIndex.NAME), eq(configKey), isA(GlobalSearchScope.class)))
      .thenReturn(makeValue(EXPECTED_VALUE));

    final String property = discovery.getStringLombokConfigProperty(configKey, psiClass);
    assertNotNull(property);
    assertEquals(EXPECTED_VALUE, property);
  }

  @Test
  public void testStringConfigPropertySubDirectoryStopBubbling() {
    final ConfigKey configKey = ConfigKey.ACCESSORS_CHAIN;

    final String property = discovery.getStringLombokConfigProperty(configKey, psiClass);
    assertNotNull(property);
    assertEquals(configKey.getConfigDefaultValue(), property);
  }

  @Test
  public void testMultipleStringConfigProperty() {
    final ConfigKey configKey = ConfigKey.ACCESSORS_PREFIX;
    when(fileBasedIndex.getValues(eq(LombokConfigIndex.NAME), eq(configKey), any(GlobalSearchScope.class)))
      .thenReturn(makeValue("+_d;"), Collections.emptyList(), makeValue("-a;+cc"), makeValue("+a;+b"));

    final Collection<String> properties = discovery.getMultipleValueLombokConfigProperty(configKey, psiClass);
    assertThat(properties, hasItems("b", "cc", "_d"));
  }

  @NotNull
  private static List<ConfigValue> makeValue(String value) {
    return Collections.singletonList(new ConfigValue(value, false));
  }

  @Test
  public void testMultipleStringConfigPropertyWithStopBubbling() {
    final ConfigKey configKey = ConfigKey.ACCESSORS_PREFIX;
    when(fileBasedIndex.getValues(eq(LombokConfigIndex.NAME), eq(configKey), isA(GlobalSearchScope.class)))
      .thenReturn(makeValue("+_d;"));

    final Collection<String> properties = discovery.getMultipleValueLombokConfigProperty(configKey, psiClass);
    assertThat(properties, hasItems("_d"));
  }
}
