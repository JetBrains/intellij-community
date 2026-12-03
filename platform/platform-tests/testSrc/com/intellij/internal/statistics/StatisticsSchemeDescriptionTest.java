// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistics;

import com.intellij.internal.statistic.FUCollectorTestCase;
import com.intellij.internal.statistic.eventLog.EventLogGroup;
import com.intellij.internal.statistic.eventLog.events.EventField;
import com.intellij.internal.statistic.eventLog.events.EventFields;
import com.intellij.internal.statistic.eventLog.events.EventId1;
import com.intellij.internal.statistic.eventLog.events.EventId2;
import com.intellij.internal.statistic.eventLog.events.IntEventField;
import com.intellij.internal.statistic.eventLog.events.ObjectEventData;
import com.intellij.internal.statistic.eventLog.events.ObjectEventField;
import com.intellij.internal.statistic.eventLog.events.ObjectListEventField;
import com.intellij.internal.statistic.eventLog.events.StringEventField;
import com.intellij.internal.statistic.eventLog.events.StringListEventField;
import com.intellij.internal.statistic.eventLog.validator.rules.impl.CustomValidationRule;
import com.intellij.openapi.Disposable;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.util.Consumer;
import com.jetbrains.fus.reporting.model.lion3.LogEvent;
import kotlin.Unit;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class StatisticsSchemeDescriptionTest {
  @TestDisposable
  Disposable testRootDisposable;

  public <T> void doTestListField(@NotNull EventField<T> field, @NotNull T value, @NotNull List<String> expected) {
    doTestField(field, value, obj -> {
      assertNotNull(obj);
      assertTrue(obj instanceof List);

      @SuppressWarnings("rawtypes") List<?> resultList = (List)obj;
      for (int i = 0, size = resultList.size(); i < size; i++) {
        Object item = resultList.get(i);
        assertEquals(item.toString(), expected.get(i));
      }
      assertEquals(resultList.size(), expected.size());
    });
  }

  public <T> void doTestField(@NotNull EventField<T> field, @NotNull T value, @NotNull String expected) {
    doTestField(field, value, obj -> {
      assertNotNull(obj);
      assertEquals(expected, obj.toString());
    });
  }

  public <T> void doTestField(@NotNull EventField<T> field, @NotNull T value, @NotNull Consumer<Object> validator) {
    EventLogGroup group = new EventLogGroup("group.id", 1);
    EventId1<T> event = group.registerEvent("test.event", field);

    List<LogEvent> events = FUCollectorTestCase.INSTANCE.collectLogEvents(testRootDisposable, () -> {
      event.log(value);
      return Unit.INSTANCE;
    });

    assertThat(events).hasSize(1);
    Map<String, Object> eventData = events.get(0).getEvent().getData();
    Object fieldValue = eventData.get(field.getName());
    validator.consume(fieldValue);
  }

  @Test
  public void testObjectEvent() {
 /* {
      "intField" : 43
      "obj": {
        "name" : "testName",
        "versions" : ["1", "2"]
      }
    } */

    EventLogGroup group = new EventLogGroup("newGroup", 1);
    StringEventField nameField = EventFields.StringValidatedByEnum("name", "os");
    StringListEventField versionsField = EventFields.StringListValidatedByCustomRule("versions", CustomValidationRule.class);
    IntEventField intEventField = EventFields.Int("intField");
    EventId2<Integer, ObjectEventData> event =
      group.registerEvent("testEvent", intEventField, new ObjectEventField("obj", nameField, versionsField));

    int intValue = 43;
    String testName = "testName";
    List<String> versionsValue = Arrays.asList("1", "2");
    List<LogEvent> events = FUCollectorTestCase.INSTANCE.collectLogEvents(testRootDisposable, () -> {
      event.log(43, new ObjectEventData(nameField.with("testName"), versionsField.with(Arrays.asList("1", "2"))));
      return Unit.INSTANCE;
    });

    assertThat(events).hasSize(1);
    Map<String, Object> eventData = events.get(0).getEvent().getData();
    assertEquals(intValue, eventData.get("intField"));
    Map<?, ?> objEventData = (Map<?, ?>)eventData.get("obj");
    assertEquals(testName, objEventData.get("name"));
    List<?> versions = (List<?>)objEventData.get("versions");
    assertEquals(versionsValue, versions);
  }

  @Test
  public void testLogOnlyRegisteredObjectFields() {
    EventLogGroup group = new EventLogGroup("newGroup", 1);
    StringEventField nameField = EventFields.StringValidatedByEnum("name", "os");
    IntEventField notRegisteredField = EventFields.Int("not_registered");
    EventId1<ObjectEventData> event = group.registerEvent("testEvent", new ObjectEventField("obj", nameField));

    FUCollectorTestCase.INSTANCE.collectLogEvents(testRootDisposable, () -> {
      assertThatThrownBy(() -> event.log(new ObjectEventData(nameField.with("testName"), notRegisteredField.with(1))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Field not_registered is not in allowed object fields");
      return Unit.INSTANCE;
    });
  }

  @Test
  public void testObjectListEventByFields() {
    EventLogGroup group = new EventLogGroup("newGroup", 1);
    IntEventField countField = EventFields.Int("count");
    StringEventField nameField = EventFields.StringValidatedByEnum("name", "os");
    EventId1<List<? extends ObjectEventData>> event =
      group.registerEvent("testEvent", new ObjectListEventField("objects", nameField, countField));

    List<LogEvent> events = FUCollectorTestCase.INSTANCE.collectLogEvents(testRootDisposable, () -> {
      ArrayList<ObjectEventData> objects = new ArrayList<>();
      objects.add(new ObjectEventData(nameField.with("testName1"), countField.with(1)));
      objects.add(new ObjectEventData(nameField.with("testName2"), countField.with(2)));
      event.log(objects);
      return Unit.INSTANCE;
    });

    assertThat(events).hasSize(1);
    Map<String, Object> eventData = events.get(0).getEvent().getData();
    List<?> objects = (List<?>)eventData.get("objects");
    assertThat(objects).hasSize(2);
  }

  @Test
  public void testPrimitiveTrueBooleanField() {
    doTestField(EventFields.Boolean("enabled"), true, "true");
  }

  @Test
  public void testPrimitiveFalseBooleanField() {
    doTestField(EventFields.Boolean("enabled"), false, "false");
  }

  @Test
  public void testPrimitiveIntField() {
    doTestField(EventFields.Int("count"), 123, "123");
  }

  @Test
  public void testPrimitiveRoundedIntField() {
    doTestField(EventFields.RoundedInt("rounded_count"), 123, "128");
  }

  @Test
  public void testPrimitiveNegativeAsRoundedIntField() {
    doTestField(EventFields.RoundedInt("rounded_count"), -1, "-1");
  }

  @Test
  public void testPrimitiveZeroAsRoundedIntField() {
    doTestField(EventFields.RoundedInt("rounded_count"), 0, "0");
  }

  @Test
  public void testPrimitiveLongField() {
    doTestField(EventFields.Long("duration_ms"), 123L, "123");
  }

  @Test
  public void testPrimitiveRoundedLongField() {
    doTestField(EventFields.RoundedLong("rounded_duration_ms"), 60L, "64");
  }

  @Test
  public void testPrimitiveNegativeAsRoundedLongField() {
    doTestField(EventFields.RoundedLong("rounded_duration_ms"), -1424612L, "-2097152");
  }

  @Test
  public void testPrimitiveZeroAsRoundedLongField() {
    doTestField(EventFields.RoundedLong("rounded_duration_ms"), 0L, "0");
  }

  @Test
  public void testPrimitiveDoubleField() {
    doTestField(EventFields.Double("probability"), 0.2, "0.2");
  }

  @Test
  public void testPrimitiveStringField() {
    doTestField(EventFields.StringValidatedByEnum("type", "os"), "OPENED", "OPENED");
  }

  @Test
  public void testClassNameField() {
    doTestField(
      EventFields.Class("class_name"),
      TestEventScheme.class,
      "com.intellij.internal.statistics.StatisticsSchemeDescriptionTest$TestEventScheme"
    );
  }

  @Test
  public void testEnumField() {
    doTestField(
      EventFields.Enum("type", TestEnumEvent.class),
      TestEnumEvent.CLOSED,
      "CLOSED"
    );
  }

  @Test
  public void testStringListField() {
    doTestListField(
      EventFields.StringListValidatedByCustomRule("errors", CustomValidationRule.class),
      List.of("foo", "bar"),
      List.of("foo", "bar")
    );
  }

  @Test
  public void testLongListField() {
    doTestListField(
      EventFields.LongList("performance"),
      List.of(123L, 15L, 123456L),
      List.of("123", "15", "123456")
    );
  }

  @Test
  public void testDictionaryField() {
    doTestField(
      EventFields.StringValidatedByDictionary("dictionary_event", "test_dictionary.ndjson"),
      "foo",
      "foo"
    );
  }

  @Test
  public void testDictionaryListField() {
    doTestListField(
      EventFields.StringListValidatedByDictionary("dictionary_event", "test_dictionary.ndjson"),
      List.of("foo", "bar"),
      List.of("foo", "bar")
    );
  }

  private static class TestEventScheme {}

  private enum TestEnumEvent { OPENED, CLOSED }
}
