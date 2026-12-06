// THIS COMMENT SHOULD BE PRESENT IN gen/EntityAModifications.kt; gen/impl/EntityAImpl.kt; gen/impl/MetadataStorage.kt
// BOTH LINES
package com.intellij.workspaceModel.test.api.impl

import com.intellij.platform.workspace.storage.WorkspaceEntityInternalApi
import com.intellij.platform.workspace.storage.metadata.impl.MetadataStorageBase
import com.intellij.platform.workspace.storage.metadata.model.EntityMetadata
import com.intellij.platform.workspace.storage.metadata.model.FinalClassMetadata
import com.intellij.platform.workspace.storage.metadata.model.OwnPropertyMetadata
import com.intellij.platform.workspace.storage.metadata.model.StorageTypeMetadata
import com.intellij.platform.workspace.storage.metadata.model.ValueTypeMetadata

@OptIn(WorkspaceEntityInternalApi::class)
internal object MetadataStorageImpl : MetadataStorageBase() {
    override fun initializeMetadata() {
        val primitiveTypeStringNotNullable =
            ValueTypeMetadata.SimpleType.PrimitiveType(isNullable = false, type = "String")
        var typeMetadata: StorageTypeMetadata
        typeMetadata = EntityMetadata(
            fqName = "com.intellij.workspaceModel.test.api.EntityA",
            entityDataFqName = "com.intellij.workspaceModel.test.api.impl.EntityAData",
            supertypes = listOf("com.intellij.platform.workspace.storage.WorkspaceEntity"),
            properties = listOf(
                OwnPropertyMetadata(
                    isComputable = false,
                    isKey = false,
                    isOpen = false,
                    name = "entitySource",
                    valueType = ValueTypeMetadata.SimpleType.CustomType(
                        isNullable = false,
                        typeMetadata = FinalClassMetadata.KnownClass(fqName = "com.intellij.platform.workspace.storage.EntitySource")
                    ),
                    withDefault = false
                ),
                OwnPropertyMetadata(
                    isComputable = false,
                    isKey = false,
                    isOpen = false,
                    name = "nameA",
                    valueType = primitiveTypeStringNotNullable,
                    withDefault = false
                )
            ),
            extProperties = listOf(),
            isAbstract = false
        )
        addMetadata(typeMetadata)
        typeMetadata = EntityMetadata(
            fqName = "com.intellij.workspaceModel.test.api.EntityB",
            entityDataFqName = "com.intellij.workspaceModel.test.api.impl.EntityBData",
            supertypes = listOf("com.intellij.platform.workspace.storage.WorkspaceEntity"),
            properties = listOf(
                OwnPropertyMetadata(
                    isComputable = false,
                    isKey = false,
                    isOpen = false,
                    name = "entitySource",
                    valueType = ValueTypeMetadata.SimpleType.CustomType(
                        isNullable = false,
                        typeMetadata = FinalClassMetadata.KnownClass(fqName = "com.intellij.platform.workspace.storage.EntitySource")
                    ),
                    withDefault = false
                ),
                OwnPropertyMetadata(
                    isComputable = false,
                    isKey = false,
                    isOpen = false,
                    name = "nameB",
                    valueType = primitiveTypeStringNotNullable,
                    withDefault = false
                )
            ),
            extProperties = listOf(),
            isAbstract = false
        )
        addMetadata(typeMetadata)
    }

    override fun initializeMetadataHash() {
        addMetadataHash(typeFqn = "com.intellij.workspaceModel.test.api.EntityA", metadataHash = 420356742)
        addMetadataHash(typeFqn = "com.intellij.workspaceModel.test.api.EntityB", metadataHash = 1792764263)
    }
}
