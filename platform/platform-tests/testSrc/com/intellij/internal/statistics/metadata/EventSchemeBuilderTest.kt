// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistics.metadata

import com.intellij.internal.statistic.eventLog.EventLogGroup
import com.intellij.internal.statistic.eventLog.FeatureUsageData
import com.intellij.internal.statistic.eventLog.events.EventField
import com.intellij.internal.statistic.eventLog.events.EventFields
import com.intellij.internal.statistic.eventLog.events.ObjectEventField
import com.intellij.internal.statistic.eventLog.events.ObjectListEventField
import com.intellij.internal.statistic.eventLog.events.scheme.EventsSchemeBuilder
import com.intellij.internal.statistic.eventLog.events.scheme.EventsSchemeBuilder.buildEventsScheme
import com.intellij.internal.statistic.eventLog.events.scheme.EventsSchemeBuilder.pluginInfoFields
import com.intellij.internal.statistic.eventLog.events.scheme.FieldDescriptor
import com.intellij.internal.statistic.eventLog.events.scheme.GroupDescriptor
import com.intellij.internal.statistic.eventLog.events.scheme.PluginSchemeDescriptor
import com.intellij.internal.statistic.eventLog.validator.rules.beans.EventGroupContextData
import com.intellij.internal.statistic.eventLog.validator.rules.impl.CustomValidationRule
import com.intellij.internal.statistic.eventLog.validator.rules.impl.CustomValidationRuleFactory
import com.intellij.internal.statistic.service.fus.collectors.CounterUsagesCollector
import com.intellij.openapi.Disposable
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.jetbrains.fus.reporting.api.IEventContext
import com.jetbrains.fus.reporting.api.ValidationResultType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@Suppress("EventLogDescription")
@TestApplication
class EventSchemeBuilderTest {
  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun `test generate string field validated by regexp`() {
    doFieldTest(EventFields.StringValidatedByRegexpReference("count", "integer"), hashSetOf("{regexp#integer}"))
  }

  @Test
  fun `test generate string field validated by regexp with default value`() {
    doFieldTest(
      EventFields.StringValidatedByRegexpReferenceWithDefault("model", "llm_model", defaultValue = "unknown"),
      hashSetOf("{regexp#llm_model}", "{default_value:unknown}")
    )
  }

  @Test
  fun `test generate string field validated by regexp with no default value`() {
    doFieldTest(
      EventFields.StringValidatedByRegexpReferenceWithDefault("model", "llm_model", defaultValue = null),
      hashSetOf("{regexp#llm_model}")
    )
  }

  @Test
  fun `test generate llm model field with unknown default value`() {
    doFieldTest(EventFields.LLMModelField("model"), hashSetOf("{regexp#llm_model}", "{default_value:unknown}"))
  }

  @Test
  fun `test generate llm model field with custom default value`() {
    doFieldTest(EventFields.LLMModelField("model", defaultValue = "other"), hashSetOf("{regexp#llm_model}", "{default_value:other}"))
  }

  @Test
  fun `test generate llm model field with no default value`() {
    doFieldTest(EventFields.LLMModelField("model", defaultValue = null), hashSetOf("{regexp#llm_model}"))
  }

  @Test
  fun `test generate string field validated by enum`() {
    doFieldTest(EventFields.StringValidatedByEnum("system", "os"), hashSetOf("{enum#os}"))
  }

  @Test
  fun `test generate string field validated by custom rule`() {
    val customValidationRule = TestCustomValidationRule("custom_rule")
    CustomValidationRule.EP_NAME.point.registerExtension(customValidationRule, disposable)
    doFieldTest(EventFields.StringValidatedByCustomRule("class", TestCustomValidationRule::class.java), hashSetOf("{util#custom_rule}"))
  }

  @Test
  fun `test generate string field validated by custom rule factory`() {
    val testCustomValidationRuleFactory = TestCustomValidationRuleFactory("custom_rule_factory")
    CustomValidationRuleFactory.EP_NAME.point.registerExtension(testCustomValidationRuleFactory, disposable)
    doFieldTest(EventFields.StringValidatedByCustomRule("class", TestCustomValidationRule::class.java), hashSetOf("{util#custom_rule_factory}"))
  }

  @Test
  fun `test generate string field validated by custom rule with required true`() {
    val customValidationRule = TestCustomValidationRule("custom_rule")
    CustomValidationRule.EP_NAME.point.registerExtension(customValidationRule, disposable)
    doFieldTest(
      EventFields.StringValidatedByCustomRule("class", TestCustomValidationRule::class.java, required = true),
      hashSetOf("{util#custom_rule}", "{required:true}")
    )
  }

  @Test
  fun `test generate string field validated by custom rule with default value`() {
    val customValidationRule = TestCustomValidationRule("custom_rule")
    CustomValidationRule.EP_NAME.point.registerExtension(customValidationRule, disposable)
    doFieldTest(
      EventFields.StringValidatedByCustomRule("class", TestCustomValidationRule::class.java, defaultValue = "fallback"),
      hashSetOf("{util#custom_rule}", "{default_value:fallback}")
    )
  }

  @Test
  fun `test generate string field validated by custom rule with required and default value`() {
    val customValidationRule = TestCustomValidationRule("custom_rule")
    CustomValidationRule.EP_NAME.point.registerExtension(customValidationRule, disposable)
    doFieldTest(
      EventFields.StringValidatedByCustomRule("class", TestCustomValidationRule::class.java, required = true, defaultValue = "fallback"),
      hashSetOf("{util#custom_rule}", "{required:true}", "{default_value:fallback}")
    )
  }

  @Test
  fun `test generate string field validated by list of possible values`() {
    doFieldTest(EventFields.String("class", listOf("foo", "bar")), hashSetOf("{enum:foo|bar}"))
  }

  @Test
  fun `test generate string field with required true`() {
    doFieldTest(
      EventFields.String("status", listOf("open", "closed"), required = true),
      hashSetOf("{enum:open|closed}", "{required:true}")
    )
  }

  @Test
  fun `test generate string field with required false`() {
    doFieldTest(
      EventFields.String("status", listOf("open", "closed"), required = false),
      hashSetOf("{enum:open|closed}", "{required:false}")
    )
  }

  @Test
  fun `test generate string field with required unspecified`() {
    doFieldTest(
      EventFields.String("status", listOf("open", "closed"), required = null),
      hashSetOf("{enum:open|closed}")
    )
  }

  @Test
  fun `test generate string field with default value`() {
    doFieldTest(
      EventFields.String("mode", listOf("auto", "manual"), defaultValue = "auto"),
      hashSetOf("{enum:auto|manual}", "{default_value:auto}")
    )
  }

  @Test
  fun `test generate string field with explicitly removed default value`() {
    doFieldTest(
      EventFields.String("mode", listOf("auto", "manual"), defaultValue = ""),
      hashSetOf("{enum:auto|manual}", "{default_value:}")
    )
  }

  @Test
  fun `test generate string field with no default value`() {
    doFieldTest(
      EventFields.String("mode", listOf("auto", "manual"), defaultValue = null),
      hashSetOf("{enum:auto|manual}")
    )
  }

  @Test
  fun `test generate string field with required and default value`() {
    doFieldTest(
      EventFields.String("type", listOf("A", "B", "C"), required = true, defaultValue = "A"),
      hashSetOf("{enum:A|B|C}", "{required:true}", "{default_value:A}")
    )
  }

  @Test
  fun `test generate string field with required false and empty default`() {
    doFieldTest(
      EventFields.String("type", listOf("A", "B", "C"), required = false, defaultValue = ""),
      hashSetOf("{enum:A|B|C}", "{required:false}", "{default_value:}")
    )
  }

  @Test
  fun `test generate enum field`() {
    doFieldTest(EventFields.Enum("enum", TestEnum::class.java), hashSetOf("{enum:FOO|BAR}"))
  }

  @Test
  fun `test generate string list validated by custom rule`() {
    val customValidationRule = TestCustomValidationRule("index_id")
    CustomValidationRule.EP_NAME.point.registerExtension(customValidationRule, disposable)
    doFieldTest(EventFields.StringListValidatedByCustomRule("fields", TestCustomValidationRule::class.java), hashSetOf("{util#index_id}"))
  }

  @Test
  fun `test generate string list validated by custom rule with required true`() {
    val customValidationRule = TestCustomValidationRule("index_id")
    CustomValidationRule.EP_NAME.point.registerExtension(customValidationRule, disposable)
    doFieldTest(
      EventFields.StringListValidatedByCustomRule("fields", TestCustomValidationRule::class.java, required = true),
      hashSetOf("{util#index_id}", "{required:true}")
    )
  }

  @Test
  fun `test generate string list validated by custom rule with default value`() {
    val customValidationRule = TestCustomValidationRule("index_id")
    CustomValidationRule.EP_NAME.point.registerExtension(customValidationRule, disposable)
    doFieldTest(
      EventFields.StringListValidatedByCustomRule("fields", TestCustomValidationRule::class.java, defaultValue = "fallback"),
      hashSetOf("{util#index_id}", "{default_value:fallback}")
    )
  }

  @Test
  fun `test generate string list validated by custom rule with required and default value`() {
    val customValidationRule = TestCustomValidationRule("index_id")
    CustomValidationRule.EP_NAME.point.registerExtension(customValidationRule, disposable)
    doFieldTest(
      EventFields.StringListValidatedByCustomRule("fields", TestCustomValidationRule::class.java, required = true, defaultValue = "fallback"),
      hashSetOf("{util#index_id}", "{required:true}", "{default_value:fallback}")
    )
  }

  @Test
  fun `test generate string list validated by regexp`() {
    doFieldTest(EventFields.StringListValidatedByRegexp("fields", "index_id"), hashSetOf("{regexp#index_id}"))
  }

  @Test
  fun `test generate string list validated by enum`() {
    doFieldTest(EventFields.StringListValidatedByEnum("fields", "index_id"), hashSetOf("{enum#index_id}"))
  }

  @Test
  fun `test generate string list validated by list of possible values`() {
    doFieldTest(EventFields.StringList("fields", listOf("foo", "bar")), hashSetOf("{enum:foo|bar}"))
  }

  @Test
  fun `test generate string list field with required true`() {
    doFieldTest(
      EventFields.StringList("fields", listOf("foo", "bar"), required = true),
      hashSetOf("{enum:foo|bar}", "{required:true}")
    )
  }

  @Test
  fun `test generate string list field with default value`() {
    doFieldTest(
      EventFields.StringList("fields", listOf("foo", "bar"), defaultValue = "foo"),
      hashSetOf("{enum:foo|bar}", "{default_value:foo}")
    )
  }

  @Test
  fun `test generate string list field with required and default value`() {
    doFieldTest(
      EventFields.StringList("fields", listOf("foo", "bar"), required = true, defaultValue = "foo"),
      hashSetOf("{enum:foo|bar}", "{required:true}", "{default_value:foo}")
    )
  }

  @Test
  fun `test generate string validated by inline regexp`() {
    doFieldTest(EventFields.StringValidatedByInlineRegexp("id", "\\d+.\\d+"), hashSetOf("{regexp:\\d+.\\d+}"))
  }

  @Test
  fun `test generate string list validated by inline regexp`() {
    doFieldTest(EventFields.StringListValidatedByInlineRegexp("fields", "\\d+.\\d+"), hashSetOf("{regexp:\\d+.\\d+}"))
  }

  @Test
  fun `test generate plugin info with class name`() {
    val expectedValues = hashSetOf(FieldDescriptor("quickfix_name", hashSetOf("{util#class_name}"))) + pluginInfoFields
    doCompositeFieldTest(EventFields.Class("quickfix_name"), expectedValues)
  }

  @Test
  fun `test generate plugin section`() {
    val descriptors = buildEventsScheme()
    assertTrue(descriptors.any { x -> x.plugin.id == "com.intellij" })
  }

  @Test
  fun `test system collector is not included when filtering by specific plugin id`() {
    val descriptors = buildEventsScheme(recorder = "FUS", pluginId = "org.jetbrains.hexana")
    assertFalse(descriptors.any { it.id == "fus.event.log" },
                "System collector 'fus.event.log' should not be included when filtering by a specific plugin id")
  }

  @Test
  fun `test generate fileName`() {
    val group = buildGroupDescription()
    assertEquals("EventSchemeBuilderTest.kt", group.fileName)
  }

  /**
   * Tests the generation of registered descriptions for event log groups and their associated events and fields.
   */
  @Test
  fun `test generate registered descriptions`() {
    val groupDescription = "Test group description5"
    val eventDescription = "Description of the test event"
    val fieldDescription = "Number of elements in the event"
    val eventLogGroup = EventLogGroup("test.group.id", 1, "FUS").apply {
      registerEvent("test_event", EventFields.Int("count", fieldDescription))
    }
    val collector = EventsSchemeBuilder.FeatureUsageCollectorInfo(TestCounterCollector(eventLogGroup), PluginSchemeDescriptor("testPlugin"))
    val descriptions = mapOf("FUS.test.group.id" to groupDescription, "FUS.test.group.id.test_event" to eventDescription)
    val groups = EventsSchemeBuilder.collectGroupsFromExtensions("count", listOf(collector), descriptions, "FUS")

    val groupDescriptor = groups.first()
    assertEquals(groupDescription, groupDescriptor.description)
    val eventDescriptor = groupDescriptor.schema.first()
    assertEquals(eventDescription, eventDescriptor.description)
    assertEquals(fieldDescription, eventDescriptor.fields.first().description)
  }

  /**
   * Test that the object array property ("parent.middle") of the event is present
   * in case there are object lists in the path to the field "parent.middle.child.count"
   */
  @Test
  fun `test object arrays fields`() {
    val eventLogGroup = EventLogGroup("test.group.id", 1, "FUS")
    eventLogGroup.registerEvent(
      "event.id",
      ObjectEventField("parent", ObjectListEventField("middle", ObjectEventField("child", EventFields.Int("count"))))
    )
    val collector = EventsSchemeBuilder.FeatureUsageCollectorInfo(TestCounterCollector(eventLogGroup), PluginSchemeDescriptor("testPlugin"))
    val groups = EventsSchemeBuilder.collectGroupsFromExtensions("count", listOf(collector), "FUS")

    val event = groups.first().schema.first().objectArrays
    assertNotNull(event, "Object arrays should be not null")
    assertEquals(1, event!!.size)
    assertEquals("parent.middle", event.first())
  }

  @Test
  fun `test group data is added to events`() {
    val testField = EventFields.String("test_field", listOf("test_value_1", "test_value_2"))
    val groupDataEntry = Pair<EventField<*>, FeatureUsageData.() -> Unit>(
      testField as EventField<*>
    ) { fuData: FeatureUsageData -> fuData.addData("test_field", "test_value1") }
    val eventLogGroup = EventLogGroup("test.group.id", 1, "FUS", listOf(groupDataEntry)).apply {
      registerEvent("test_event1")
      registerEvent("test_event2")
    }

    val collector = EventsSchemeBuilder.FeatureUsageCollectorInfo(TestCounterCollector(eventLogGroup), PluginSchemeDescriptor("testPlugin"))
    val groups = EventsSchemeBuilder.collectGroupsFromExtensions("count", listOf(collector), "FUS")

    assertEquals(2, groups.first().schema.size)

    val event1 = groups.first().schema.first()
    assertEquals(1, event1.fields.size)
    assertEquals("test_field", event1.fields.first().path)
    assertTrue(event1.fields.first().value.contains("{enum:test_value_1|test_value_2}"))

    val event2 = groups.first().schema.last()
    assertEquals(1, event2.fields.size)
    assertEquals("test_field", event2.fields.first().path)
    assertTrue(event2.fields.first().value.contains("{enum:test_value_1|test_value_2}"))
  }

  private fun doFieldTest(eventField: EventField<*>, expectedValues: Set<String>) {
    val group = buildGroupDescription(eventField)
    val event = group.schema.first()
    assertThat(event.fields.first().value).containsExactlyInAnyOrderElementsOf(expectedValues)
  }

  @Test
  fun `test jcp field is excluded from scheme`() {
    val group = buildGroupDescription(EventFields.Jcp)
    val event = group.schema.first()
    assertThat(event.fields).describedAs("JCP payload field must not appear in the generated events scheme").isEmpty()
  }

  @Test
  fun `test jcp field is excluded but other fields remain`() {
    val eventLogGroup = EventLogGroup("test.group.id", 1, "FUS")
    eventLogGroup.registerEvent("test_event", EventFields.Int("count"), EventFields.Jcp)
    val collector = EventsSchemeBuilder.FeatureUsageCollectorInfo(TestCounterCollector(eventLogGroup), PluginSchemeDescriptor("testPlugin"))
    val groups = EventsSchemeBuilder.collectGroupsFromExtensions("count", listOf(collector), "FUS")

    val event = groups.first().schema.first()
    assertThat(event.fields.map { it.path }).containsExactlyInAnyOrderElementsOf(listOf("count"))
  }

  private fun doCompositeFieldTest(eventField: EventField<*>, expectedValues: Set<FieldDescriptor>) {
    val group = buildGroupDescription(eventField)
    val event = group.schema.first()
    assertThat(event.fields).containsExactlyInAnyOrderElementsOf(expectedValues)
  }

  private fun buildGroupDescription(eventField: EventField<*>? = null): GroupDescriptor {
    val eventLogGroup = EventLogGroup("test.group.id", 1, "FUS")
    if (eventField != null) {
      eventLogGroup.registerEvent("test_event", eventField)
    }
    val collector = EventsSchemeBuilder.FeatureUsageCollectorInfo(TestCounterCollector(eventLogGroup), PluginSchemeDescriptor("testPlugin"))
    val groups = EventsSchemeBuilder.collectGroupsFromExtensions("count", listOf(collector), "FUS")
    assertEquals(1, groups.size)
    return groups.first()
  }

  enum class TestEnum { FOO, BAR }

  class TestCounterCollector(private val eventLogGroup: EventLogGroup) : CounterUsagesCollector() {
    init {
      forceCalculateFileName()
    }
    override fun getGroup(): EventLogGroup = eventLogGroup
  }

  class TestCustomValidationRuleFactory(private val ruleId: String) : CustomValidationRuleFactory {
    override fun createValidator(contextData: EventGroupContextData): TestCustomValidationRule = TestCustomValidationRule(ruleId)
    override fun getRuleId(): String = ruleId
    override fun getRuleClass(): Class<*> = TestCustomValidationRule::class.java
  }

  class TestCustomValidationRule(private val ruleId: String) : CustomValidationRule() {
    override fun getRuleId(): String = ruleId
    override fun doValidate(data: String, context: IEventContext): ValidationResultType = ValidationResultType.ACCEPTED
  }
}
