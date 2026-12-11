/*
 * Copyright 2000-2012 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jetbrains.jps.model;

import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.jps.model.impl.JpsModelImpl;
import org.jetbrains.jps.model.java.JpsJavaLibraryType;
import org.jetbrains.jps.model.java.JpsJavaSdkType;
import org.jetbrains.jps.model.library.JpsLibrary;
import org.jetbrains.jps.model.library.JpsLibraryCollection;
import org.jetbrains.jps.model.library.JpsOrderRootType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

public class JpsLibraryTest {
  private JpsProject myProject;

  @BeforeEach
  public void setUp() {
    myProject = new JpsModelImpl().getProject();
  }

  @Test
  public void testAddLibrary() {
    JpsLibrary a = myProject.addLibrary("a", JpsJavaLibraryType.INSTANCE);
    JpsLibraryCollection collection = myProject.getLibraryCollection();
    assertSameElements(collection.getLibraries(), a);
    assertSameElements(ContainerUtil.newArrayList(collection.getLibraries(JpsJavaLibraryType.INSTANCE)), a);
    assertThat(ContainerUtil.newArrayList(collection.getLibraries(JpsJavaSdkType.INSTANCE))).isEmpty();
  }

  @Test
  public void testAddRoot() {
    final JpsLibrary library = myProject.addLibrary("a", JpsJavaLibraryType.INSTANCE);
    library.addRoot("file://my-url", JpsOrderRootType.COMPILED);
    assertEquals("file://my-url", assertOneElement(library.getRoots(JpsOrderRootType.COMPILED)).getUrl());
  }

  private static void assertSameElements(Collection<?> actual, Object... expected) {
    assertThat(new ArrayList<Object>(actual)).containsExactlyInAnyOrder(expected);
  }

  private static <T> T assertOneElement(Collection<T> collection) {
    assertThat(collection).hasSize(1);
    return collection.iterator().next();
  }
}
