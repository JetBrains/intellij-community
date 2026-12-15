// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.impl.serialization.serializer

import com.esotericsoftware.kryo.kryo5.Kryo
import com.esotericsoftware.kryo.kryo5.KryoException
import com.esotericsoftware.kryo.kryo5.Serializer
import com.esotericsoftware.kryo.kryo5.io.Input
import com.esotericsoftware.kryo.kryo5.io.Output
import com.intellij.platform.workspace.storage.ConnectionId
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.EntityTypesResolver
import com.intellij.platform.workspace.storage.SymbolicEntityId
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.impl.ChildEntityId
import com.intellij.platform.workspace.storage.impl.EntityFamily
import com.intellij.platform.workspace.storage.impl.EntityId
import com.intellij.platform.workspace.storage.impl.ImmutableEntitiesBarrel
import com.intellij.platform.workspace.storage.impl.ImmutableEntityFamily
import com.intellij.platform.workspace.storage.impl.MutableEntitiesBarrel
import com.intellij.platform.workspace.storage.impl.ParentEntityId
import com.intellij.platform.workspace.storage.impl.arrayId
import com.intellij.platform.workspace.storage.impl.clazz
import com.intellij.platform.workspace.storage.impl.containers.Object2IntWithDefaultMap
import com.intellij.platform.workspace.storage.impl.createEntityId
import com.intellij.platform.workspace.storage.impl.findWorkspaceEntity
import com.intellij.platform.workspace.storage.impl.indices.EntityId2JarDir
import com.intellij.platform.workspace.storage.impl.indices.EntityStorageInternalIndex
import com.intellij.platform.workspace.storage.impl.indices.ImmutableMultimapStorageIndex
import com.intellij.platform.workspace.storage.impl.indices.MutableMultimapStorageIndex
import com.intellij.platform.workspace.storage.impl.indices.SymbolicIdInternalIndex
import com.intellij.platform.workspace.storage.impl.indices.Vfu2EntityId
import com.intellij.platform.workspace.storage.impl.indices.getHashingStrategy
import com.intellij.platform.workspace.storage.impl.serialization.PluginId
import com.intellij.platform.workspace.storage.impl.serialization.SerializableEntityId
import com.intellij.platform.workspace.storage.impl.serialization.StorageInterner
import com.intellij.platform.workspace.storage.impl.serialization.TypeInfo
import com.intellij.platform.workspace.storage.impl.serialization.getTypeInfo
import com.intellij.platform.workspace.storage.impl.toClassId
import com.intellij.platform.workspace.storage.impl.url.VirtualFileUrlImpl
import com.intellij.platform.workspace.storage.impl.url.VirtualFileUrlManagerImpl
import com.intellij.platform.workspace.storage.url.UrlRelativizer
import com.intellij.platform.workspace.storage.url.VirtualFileUrl
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import it.unimi.dsi.fastutil.objects.ObjectOpenCustomHashSet
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.toPersistentHashMap
import java.util.function.BiConsumer
import java.util.function.ToIntFunction


internal class StorageSerializerUtil(
  private val typesResolver: EntityTypesResolver,
  private val virtualFileManager: VirtualFileUrlManager,
  private val interner: StorageInterner,
  private val urlRelativizer: UrlRelativizer?,
  private val classCache: Object2IntWithDefaultMap<TypeInfo>,
) {

  internal fun getParentEntityIdSerializer(): Serializer<ParentEntityId> = object : Serializer<ParentEntityId>(false, true) {
    override fun write(kryo: Kryo, output: Output, `object`: ParentEntityId) {
      kryo.writeClassAndObject(output, `object`.id.toSerializableEntityId())
    }

    override fun read(kryo: Kryo, input: Input, type: Class<out ParentEntityId>): ParentEntityId {
      val entityId = kryo.readClassAndObject(input) as SerializableEntityId
      return ParentEntityId(entityId.toEntityId(classCache))
    }
  }

  internal fun getChildEntityIdSerializer(): Serializer<ChildEntityId> = object : Serializer<ChildEntityId>(false, true) {
    override fun write(kryo: Kryo, output: Output, `object`: ChildEntityId) {
      kryo.writeClassAndObject(output, `object`.id.toSerializableEntityId())
    }

    override fun read(kryo: Kryo, input: Input, type: Class<out ChildEntityId>): ChildEntityId {
      val entityId = kryo.readClassAndObject(input) as SerializableEntityId
      return ChildEntityId(entityId.toEntityId(classCache))
    }
  }

  internal fun getImmutableEntitiesBarrelSerializer(): Serializer<ImmutableEntitiesBarrel> =
    object : Serializer<ImmutableEntitiesBarrel>(false, true) {
      override fun write(kryo: Kryo, output: Output, `object`: ImmutableEntitiesBarrel) {
        val res = java.util.HashMap<TypeInfo, EntityFamily<*>>()
        `object`.entityFamilies.forEachIndexed { i, v ->
          if (v == null) return@forEachIndexed
          val clazz = i.findWorkspaceEntity()
          val typeInfo = clazz.typeInfo
          res[typeInfo] = v
        }

        output.writeInt(res.size)
        res.forEach { (typeInfo, entityFamily) ->
          kryo.writeObject(output, typeInfo)
          try {
            kryo.writeObject(output, entityFamily)
          } catch (e: KryoException) {
            if (e.isClassNotRegisteredException) {
              throw UnsupportedClassException(typeInfo.pluginId, typeInfo.fqName, e.extractedNotRegisteredClassFqn)
            }
            throw e
          }
        }
      }

      @Suppress("UNCHECKED_CAST")
      override fun read(kryo: Kryo, input: Input, type: Class<out ImmutableEntitiesBarrel>): ImmutableEntitiesBarrel {
        val mutableBarrel = MutableEntitiesBarrel.create()

        val size = input.readInt()
        repeat(size) {
          val typeInfo = kryo.readObject(input, TypeInfo::class.java)
          val entityFamily = kryo.readObject(input, ImmutableEntityFamily::class.java)

          val classId = classCache.getOrPut(typeInfo) { typesResolver.resolveClass(typeInfo.fqName, typeInfo.pluginId, typeInfo.moduleId).toClassId() }
          mutableBarrel.fillEmptyFamilies(classId)
          mutableBarrel.entityFamilies[classId] = entityFamily
        }
        return mutableBarrel.toImmutable()
      }
    }

  internal fun getConnectionIdSerializer(): Serializer<ConnectionId> = object : Serializer<ConnectionId>(false, true) {
    override fun write(kryo: Kryo, output: Output, `object`: ConnectionId) {
      val parentClassType = `object`.parentClass.findWorkspaceEntity()
      val childClassType = `object`.childClass.findWorkspaceEntity()
      val parentTypeInfo = parentClassType.typeInfo
      val childTypeInfo = childClassType.typeInfo

      kryo.writeClassAndObject(output, parentTypeInfo)
      kryo.writeClassAndObject(output, childTypeInfo)
      output.writeString(`object`.connectionType.name)
      output.writeBoolean(`object`.isParentNullable)
    }

    @Suppress("UNCHECKED_CAST")
    override fun read(kryo: Kryo, input: Input, type: Class<out ConnectionId>): ConnectionId {
      val parentClazzInfo = kryo.readClassAndObject(input) as TypeInfo
      val childClazzInfo = kryo.readClassAndObject(input) as TypeInfo

      val parentClass = classCache.computeIfAbsent(parentClazzInfo, ToIntFunction {
        (typesResolver.resolveClass(parentClazzInfo.fqName, parentClazzInfo.pluginId, parentClazzInfo.moduleId) as Class<WorkspaceEntity>).toClassId()
      })
      val childClass = classCache.computeIfAbsent(childClazzInfo, ToIntFunction {
        (typesResolver.resolveClass(childClazzInfo.fqName, childClazzInfo.pluginId, childClazzInfo.moduleId) as Class<WorkspaceEntity>).toClassId()
      })

      val connectionType = ConnectionId.ConnectionType.valueOf(input.readString())
      val parentNullable = input.readBoolean()
      return ConnectionId.create(parentClass, childClass, connectionType, parentNullable)
    }
  }

  internal fun getEntityIdSerializer(): Serializer<EntityId> = object : Serializer<EntityId>(false, true) {
    override fun write(kryo: Kryo, output: Output, `object`: EntityId) {
      output.writeInt(`object`.arrayId)
      val typeClass = `object`.clazz.findWorkspaceEntity()
      val typeInfo = typeClass.typeInfo
      kryo.writeClassAndObject(output, typeInfo)
    }

    override fun read(kryo: Kryo, input: Input, type: Class<out EntityId>): EntityId {
      val arrayId = input.readInt()
      val clazzInfo = kryo.readClassAndObject(input) as TypeInfo
      val clazz = classCache.computeIfAbsent(clazzInfo, ToIntFunction {
        typesResolver.resolveClass(clazzInfo.fqName, clazzInfo.pluginId, clazzInfo.moduleId).toClassId()
      })
      return createEntityId(arrayId, clazz)
    }
  }

  internal val virtualFileUrlImplementationClass: Class<out VirtualFileUrl>
    get() = (virtualFileManager as VirtualFileUrlManagerImpl).virtualFileUrlImplementationClass

  internal fun getVirtualFileUrlSerializer(): Serializer<VirtualFileUrl> = object : Serializer<VirtualFileUrl>(false, true) {
    override fun write(kryo: Kryo, output: Output, obj: VirtualFileUrl) {
      // TODO Write IDs only

      val urlToWrite = urlRelativizer?.toRelativeUrl(obj.url) ?: (obj as VirtualFileUrlImpl).getUrlSegments()
      kryo.writeObject(output, urlToWrite)
    }

    @Suppress("UNCHECKED_CAST")
    override fun read(kryo: Kryo, input: Input, type: Class<out VirtualFileUrl>): VirtualFileUrl {
      // TODO consider the case when the saved cache had relative paths, and now we are expecting absolute paths
      //  (because of the Registry key value change)

      if (urlRelativizer == null) {
        val url = kryo.readObject(input, ArrayList::class.java) as List<String>
        return (virtualFileManager as VirtualFileUrlManagerImpl).fromUrlSegments(url)
      }
      else {
        val serializedUrl = kryo.readObject(input, String::class.java) as String
        val convertedUrl = urlRelativizer.toAbsoluteUrl(serializedUrl)
        return virtualFileManager.storeAndGet(convertedUrl)
      }
    }
  }

  internal fun getSymbolicIdIndexSerializer(): Serializer<SymbolicIdInternalIndex> = object : Serializer<SymbolicIdInternalIndex>(
    false, true) {
    override fun write(kryo: Kryo, output: Output, persistenIndex: SymbolicIdInternalIndex) {
      output.writeInt(persistenIndex.index.keys.size)
      persistenIndex.index.forEach(BiConsumer { key, value ->
        kryo.writeObject(output, key.toSerializableEntityId())
        kryo.writeClassAndObject(output, value)
      })
    }

    override fun read(kryo: Kryo, input: Input, type: Class<out SymbolicIdInternalIndex>): SymbolicIdInternalIndex {
      val res = SymbolicIdInternalIndex.MutableSymbolicIdInternalIndex.from(SymbolicIdInternalIndex())
      repeat(input.readInt()) {
        val key = kryo.readObject(input, SerializableEntityId::class.java).toEntityId(classCache)
        val value = kryo.readClassAndObject(input) as SymbolicEntityId<*>
        res.index(key, value)
      }
      return res.toImmutable()
    }
  }

  internal fun getEntityStorageIndexSerializer(): Serializer<EntityStorageInternalIndex<EntitySource>> =
    object : Serializer<EntityStorageInternalIndex<EntitySource>>(false, true) {
      override fun write(kryo: Kryo, output: Output, entityStorageIndex: EntityStorageInternalIndex<EntitySource>) {
        output.writeInt(entityStorageIndex.index.keys.size)
        entityStorageIndex.index.forEach { entry ->
          kryo.writeObject(output, entry.longKey.toSerializableEntityId())
          kryo.writeClassAndObject(output, entry.value)
        }
      }

      override fun read(kryo: Kryo,
                        input: Input,
                        type: Class<out EntityStorageInternalIndex<EntitySource>>): EntityStorageInternalIndex<EntitySource> {
        val size = input.readInt()
        val res = EntityStorageInternalIndex.MutableEntityStorageInternalIndex.from(EntityStorageInternalIndex<EntitySource>(false, size))
        repeat(size) {
          val key = kryo.readObject(input, SerializableEntityId::class.java).toEntityId(classCache)
          val value = kryo.readClassAndObject(input) as EntitySource
          res.index(key, value)
        }
        return res.toImmutable()
      }
    }

  internal fun getEntityId2JarDirSerializer(): Serializer<EntityId2JarDir> = object : Serializer<EntityId2JarDir>() {
    override fun write(kryo: Kryo, output: Output, entityId2JarDir: EntityId2JarDir) {
      output.writeInt(entityId2JarDir.keys.size)
      entityId2JarDir.keys.forEach { key ->
        val values: Set<VirtualFileUrl> = entityId2JarDir.getValues(key)
        kryo.writeObject(output, key.toSerializableEntityId())
        output.writeInt(values.size)
        for (value in values) {
          kryo.writeObject(output, value)
        }
      }
    }

    override fun read(kryo: Kryo, input: Input, type: Class<out EntityId2JarDir>): EntityId2JarDir {
      val res = EntityId2JarDir()
      repeat(input.readInt()) {
        val key = kryo.readObject(input, SerializableEntityId::class.java).toEntityId(classCache)
        repeat(input.readInt()) {
          res.put(key, kryo.readObject(input, VirtualFileUrl::class.java))
        }
      }
      return res
    }
  }

  internal fun getVfu2EntityIdSerializer(): Serializer<Vfu2EntityId> = object : Serializer<Vfu2EntityId>() {
    override fun write(kryo: Kryo, output: Output, vfu2EntityId: Vfu2EntityId) {
      output.writeInt(vfu2EntityId.keys.size)
      vfu2EntityId.forEach { (key: VirtualFileUrl, value) ->
        kryo.writeObject(output, key)
        output.writeInt(value.size)
        value.forEach { entityId -> kryo.writeObject(output, entityId.toSerializableEntityId()) }
      }
    }

    override fun read(kryo: Kryo, input: Input, type: Class<out Vfu2EntityId>): Vfu2EntityId {
      val vfu2EntityIdSize = input.readInt()
      val vfu2EntityId = Vfu2EntityId(vfu2EntityIdSize, getHashingStrategy())
      repeat(vfu2EntityIdSize) {
        val file = kryo.readObject(input, VirtualFileUrl::class.java) as VirtualFileUrl
        val size = input.readInt()
        val entityIds = LongOpenHashSet(size)
        repeat(size) {
          entityIds.add(kryo.readObject(input, SerializableEntityId::class.java).toEntityId(classCache))
        }
        vfu2EntityId.put(file, entityIds)
      }
      return vfu2EntityId
    }
  }

  internal fun getEntityId2VfuPersistentMapSerializer(): Serializer<PersistentMap<Long, Any>> = object : Serializer<PersistentMap<Long, Any>>() {
    override fun write(kryo: Kryo, output: Output, entityId2VfuOld: PersistentMap<Long, Any>) {
      val serializableIndex = entityId2VfuOld.mapKeys { it.key.toSerializableEntityId() }
      kryo.writeClassAndObject(output, serializableIndex)
    }

    @Suppress("UNCHECKED_CAST")
    override fun read(kryo: Kryo, input: Input, type: Class<out PersistentMap<Long, Any>>): PersistentMap<Long, Any> {
      val data = kryo.readClassAndObject(input) as Map<SerializableEntityId, Any>
      return data.mapKeys { it.key.toEntityId(classCache) }.toPersistentHashMap()
    }
  }
  
  internal fun getVfuSetSerializer(): Serializer<ObjectOpenCustomHashSet<VirtualFileUrl>> = object : Serializer<ObjectOpenCustomHashSet<VirtualFileUrl>>() {
    override fun write(kryo: Kryo, output: Output, vfuSet: ObjectOpenCustomHashSet<VirtualFileUrl>) {
      output.writeInt(vfuSet.size)
      vfuSet.forEach { kryo.writeObject(output, it) }
    }

    @Suppress("UNCHECKED_CAST")
    override fun read(kryo: Kryo, input: Input, type: Class<out ObjectOpenCustomHashSet<VirtualFileUrl>>): ObjectOpenCustomHashSet<VirtualFileUrl> {
      val vfuSetSize = input.readInt()
      val result = ObjectOpenCustomHashSet(vfuSetSize, getHashingStrategy())
      repeat(vfuSetSize) {
        val vfu = kryo.readObject(input, VirtualFileUrl::class.java) as VirtualFileUrl
        result.add(vfu)
      }
      return result
    }
  }

  internal fun getMultimapStorageIndexSerializer(): Serializer<ImmutableMultimapStorageIndex> = object : Serializer<ImmutableMultimapStorageIndex>() {
    override fun write(kryo: Kryo, output: Output, multimapIndex: ImmutableMultimapStorageIndex) {
      kryo.writeClassAndObject(output, multimapIndex.toMap().mapKeys { it.key.toSerializableEntityId() })
    }

    @Suppress("UNCHECKED_CAST")
    override fun read(kryo: Kryo, input: Input?, type: Class<out ImmutableMultimapStorageIndex>): ImmutableMultimapStorageIndex {
      val data = kryo.readClassAndObject(input) as Map<SerializableEntityId, Set<SymbolicEntityId<*>>>
      val index = MutableMultimapStorageIndex.from(ImmutableMultimapStorageIndex())
      data.forEach { (key, value) ->
        index.populateIndex(key.toEntityId(classCache), value)
      }
      return index.toImmutable()
    }
  }


  private val Class<*>.typeInfo: TypeInfo
    get() = getTypeInfo(this, interner, typesResolver)

  private fun EntityId.toSerializableEntityId(): SerializableEntityId {
    val arrayId = this.arrayId
    val clazz = this.clazz.findWorkspaceEntity()
    return interner.intern(SerializableEntityId(arrayId, clazz.typeInfo))
  }

  private fun SerializableEntityId.toEntityId(classCache: Object2IntWithDefaultMap<TypeInfo>): EntityId {
    val classId = classCache.computeIfAbsent(type, ToIntFunction {
      typesResolver.resolveClass(name = this.type.fqName, pluginId = this.type.pluginId, moduleId = this.type.moduleId).toClassId()
    })
    return createEntityId(arrayId = this.arrayId, clazz = classId)
  }


  private val KryoException.isClassNotRegisteredException: Boolean
    get() = message?.contains("Class is not registered:") ?: false

  private val KryoException.extractedNotRegisteredClassFqn: String
    get() {
      if (message == null) {
        return UNKNOWN_CLASS
      }

      val notRegisteredClassMessage = "Class is not registered: "
      val regex = Regex("$notRegisteredClassMessage[a-zA-Z0-9.$]+")
      return regex.find(message!!)?.value?.substringAfter(notRegisteredClassMessage) ?: UNKNOWN_CLASS
    }

  private val UNKNOWN_CLASS = "unknown class"

}

internal class UnsupportedClassException(
  pluginId: PluginId, entityClassFqn: String, unsupportedClassFqn: String
): Exception(
  "Unsupported class $unsupportedClassFqn in the entity $entityClassFqn with $pluginId plugin." +
  "Please make sure that you do not use anonymous implementations of ${EntitySource::class.java.name} and ${SymbolicEntityId::class.java.name}"
)
