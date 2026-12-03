// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.util.config;

import com.intellij.openapi.util.InvalidDataException;
import com.intellij.openapi.util.JDOMExternalizable;
import com.intellij.openapi.util.WriteExternalException;
import com.intellij.util.NewInstanceFactory;
import org.jdom.Element;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

public class ExternalizablePropertyTest {
  private final ExternalizablePropertyContainer myContainer = new ExternalizablePropertyContainer();
  private static final ListProperty<MockJDOMExternalizable> PROPERTY = new ListProperty<>("list");
  private static final Externalizer<MockJDOMExternalizable> EXTERNALIZER =
    new Externalizer.FactoryBased<>(NewInstanceFactory.fromClass(MockJDOMExternalizable.class));

  @Test
  public void testListProperty() {
    assertFalse(PROPERTY.getIterator(myContainer).hasNext());
    List defaultValue = PROPERTY.get(myContainer);
    assertEquals(0, defaultValue.size());
    ArrayList modifiableList = PROPERTY.getModifiableList(myContainer);
    assertSame(modifiableList, PROPERTY.get(myContainer));
    assertEquals(0, modifiableList.size());
    MockJDOMExternalizable item = new MockJDOMExternalizable();
    modifiableList.add(item);
    assertSame(item, PROPERTY.getIterator(myContainer).next());
  }

  @Test
  public void testReadList() throws InvalidDataException {
    Element containerElement = new Element("xxx");
    Element listElement = new Element("list");
    containerElement.addContent(listElement);
    listElement.addContent(new Element("unknown"));
    listElement.addContent(new Element("item"));
    listElement.addContent(new Element("unknown"));
    myContainer.registerProperty(PROPERTY, "item", EXTERNALIZER);
    myContainer.readExternal(containerElement);
    List<MockJDOMExternalizable> list = PROPERTY.get(myContainer);
    assertEquals(1, list.size());
  }

  @Test
  public void testDoesntWriteUnknownProperty() throws WriteExternalException {
    StringProperty property = new StringProperty("unknown", "");
    property.set(myContainer, "abc");
    assertEquals("abc", property.get(myContainer));

    Element element = new Element("element");
    myContainer.writeExternal(element);
    assertThat(element.getChildren()).isEmpty();
  }

  @Test
  public void testWriteList() throws WriteExternalException {
    myContainer.registerProperty(PROPERTY, "item", EXTERNALIZER);
    PROPERTY.getModifiableList(myContainer).add(new MockJDOMExternalizable());
    Element containerElement = new Element("xxx");
    myContainer.writeExternal(containerElement);

    List children = containerElement.getChildren();
    assertEquals(1, children.size());
    Element listElement = (Element)children.get(0);
    assertEquals("list", listElement.getName());
    children = listElement.getChildren();
    assertEquals(1, children.size());
    Element itemElement = (Element)children.get(0);
    assertEquals("item", itemElement.getName());
  }

  public static class MockJDOMExternalizable implements JDOMExternalizable {
    @Override
    public void readExternal(Element element) throws InvalidDataException {
    }

    @Override
    public void writeExternal(Element element) throws WriteExternalException {
    }
  }
}
