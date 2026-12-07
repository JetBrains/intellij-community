package fleet.util.serialization.test

import fleet.util.serialization.VersionedSerializer
import fleet.util.serialization.migrationSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

@Serializable
data class IntData(val i: Int)

@Serializable
data class BooleanData(val b: Boolean)

@Serializable
data class StringData(val s: String)

object BooleanToIntMigrationSerializer : VersionedSerializer<IntData>(
  fallbackSerializer = migrationSerializer(BooleanData.serializer()) { IntData(if (it.b) 1 else 0) },
  versionedSerializers = mapOf("1" to IntData.serializer()),
  actualVersion = "1"
)

class VersionedSerializerTest {
  @Test
  fun decodeFromNewFormat() {
    val data = IntData(42)
    val encoded = Json.encodeToString(BooleanToIntMigrationSerializer, data)
    assertEquals("{\"i\":42,\"_key_\":\"1\"}", encoded)
    val decoded = Json.decodeFromString(BooleanToIntMigrationSerializer, encoded)
    assertEquals(data, decoded)
  }

  @Test
  fun decodeFromOldFormat() {
    val encoded1 = Json.encodeToString(BooleanData.serializer(), BooleanData(true))
    assertEquals("{\"b\":true}", encoded1)
    val decoded1 = Json.decodeFromString(BooleanToIntMigrationSerializer, encoded1)
    assertEquals(IntData(1), decoded1)

    val encoded2 = Json.encodeToString(BooleanData.serializer(), BooleanData(false))
    assertEquals("{\"b\":false}", encoded2)
    val decoded2 = Json.decodeFromString(BooleanToIntMigrationSerializer, encoded2)
    assertEquals(IntData(0), decoded2)
  }

  @Test
  fun decodeFromPreviousVersionedData() {
    val booleanToIntToStringMigrationSerializer = object : VersionedSerializer<StringData>(
      fallbackSerializer = migrationSerializer(BooleanData.serializer()) { StringData(it.b.toString()) },
      versionedSerializers = mapOf("1" to migrationSerializer(IntData.serializer()) { StringData(it.i.toString()) },
                                   "2" to StringData.serializer()),
      actualVersion = "2") {}

    val data = IntData(42)
    val encoded = Json.encodeToString(BooleanToIntMigrationSerializer, data)
    assertEquals("{\"i\":42,\"_key_\":\"1\"}", encoded)
    val decoded = Json.decodeFromString(booleanToIntToStringMigrationSerializer, encoded)
    assertEquals(StringData("42"), decoded)
  }

  @Test
  fun migrateFromPrimitiveToObject() {
    val intToStringDataSerializer = object : VersionedSerializer<StringData>(
      fallbackSerializer = migrationSerializer(Int.serializer()) { StringData(it.toString()) },
      versionedSerializers = mapOf("1" to StringData.serializer()),
      actualVersion = "1") {}
    val encoded = Json.encodeToString(Int.serializer(), 42)
    val decoded = Json.decodeFromString(intToStringDataSerializer, encoded)
    assertEquals(StringData("42"), decoded)
  }

  @Test
  fun migrateFromObjectToPrimitive() {
    val stringDataToIntSerializer = object : VersionedSerializer<Int>(
      fallbackSerializer = migrationSerializer(StringData.serializer()) { it.s.toInt() },
      versionedSerializers = mapOf("1" to Int.serializer()),
      actualVersion = "1") {}
    val encoded = Json.encodeToString(StringData.serializer(), StringData("42"))
    assertEquals("{\"s\":\"42\"}", encoded)
    val decoded = Json.decodeFromString(stringDataToIntSerializer, encoded)
    assertEquals(42, decoded)
  }
}