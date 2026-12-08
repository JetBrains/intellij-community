@file:OptIn(EntityStorageInstrumentationApi::class)
package com.intellij.workspaceModel.test.api.impl

import com.intellij.platform.workspace.storage.ConnectionId
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.GeneratedCodeApiVersion
import com.intellij.platform.workspace.storage.GeneratedCodeImplVersion
import com.intellij.platform.workspace.storage.SymbolicEntityId
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.WorkspaceEntityBuilder
import com.intellij.platform.workspace.storage.WorkspaceEntityInternalApi
import com.intellij.platform.workspace.storage.WorkspaceEntityWithSymbolicId
import com.intellij.platform.workspace.storage.annotations.Parent
import com.intellij.platform.workspace.storage.impl.ModifiableWorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.SoftLinkable
import com.intellij.platform.workspace.storage.impl.WithDependentSymbolicId
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityData
import com.intellij.platform.workspace.storage.impl.indices.WorkspaceMutableIndex
import com.intellij.platform.workspace.storage.instrumentation.EntityStorageInstrumentationApi
import com.intellij.platform.workspace.storage.metadata.model.EntityMetadata
import com.intellij.workspaceModel.test.api.ChildEntity
import com.intellij.workspaceModel.test.api.ChildEntityBuilder
import com.intellij.workspaceModel.test.api.ChildId
import com.intellij.workspaceModel.test.api.ParentEntity
import com.intellij.workspaceModel.test.api.ParentEntityBuilder
import com.intellij.workspaceModel.test.api.ParentId

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class ChildEntityImpl(private val dataSource: ChildEntityData): ChildEntity, WorkspaceEntityBase(dataSource){
internal companion object{
internal val PARENTENTITY_CONNECTION_ID: ConnectionId = ConnectionId.create(ParentEntity::class.java, ChildEntity::class.java, ConnectionId.ConnectionType.ONE_TO_ONE, false)
private val connections = listOf<ConnectionId>(PARENTENTITY_CONNECTION_ID)
internal val CONNECTIONS_IN_SYMBOLIC_ID: Set<ConnectionId> = setOf(PARENTENTITY_CONNECTION_ID)
}
override val symbolicId: ChildId = ChildId(dataSource.name, dataSource.parentEntitySymbolicId_Synthetic)
override val name: String
get(){
readField("name")
return dataSource.name
}
override val parentEntity: ParentEntity
get() = getParent(PARENTENTITY_CONNECTION_ID) ?: error("Parent parentEntity not found for ChildEntity")
override val entitySource: EntitySource
get(){
readField("entitySource")
return dataSource.entitySource
}
override fun connectionIdList(): List<ConnectionId>{
return connections
}
internal class Builder(result: ChildEntityData?): ModifiableWorkspaceEntityBase<ChildEntity, ChildEntityData>(result), ChildEntityBuilder{
internal constructor(): this(ChildEntityData())
override fun checkInitialization(){
if (!getEntityData().isEntitySourceInitialized()){
error("Field WorkspaceEntity#entitySource should be initialized")
}
if (!getEntityData().isNameInitialized()){
error("Field ChildEntity#name should be initialized")
}
if (getParent(PARENTENTITY_CONNECTION_ID) == null){
error("Field ChildEntity#parentEntity should be initialized")
}
if (!getEntityData().isParentEntitySymbolicId_SyntheticInitialized()){
error("Field ChildEntity#parentEntity should be initialized")
}
}
override fun connectionIdList(): List<ConnectionId>{
return connections
}
override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?){
dataSource as ChildEntity
if (this.entitySource != dataSource.entitySource) this.entitySource = dataSource.entitySource
if (this.name != dataSource.name) this.name = dataSource.name
updateChildToParentReferences(parents)
}
override var name: String
get() = getEntityData().name
set(value){
checkModificationAllowed()
getEntityData(true).name = value
propertyChanged()
}
override var parentEntity: ParentEntityBuilder
get() = getParent(PARENTENTITY_CONNECTION_ID) as? ParentEntityBuilder ?: error("parentEntity is null for ChildEntity")
set(value){
changeParent(value, PARENTENTITY_CONNECTION_ID)
propertyChanged()
}
override fun getEntityClass(): Class<ChildEntity> = ChildEntity::class.java
override fun calculateSymbolicId(){
val _parentEntityAsBase = parentEntity as ModifiableWorkspaceEntityBase<*,*>
_parentEntityAsBase.calculateSymbolicId()
getEntityData(true).parentEntitySymbolicId_Synthetic = parentEntity.symbolicId
}
}
}
@OptIn(WorkspaceEntityInternalApi::class)
internal class ChildEntityData : WorkspaceEntityData<ChildEntity>(), SoftLinkable, WithDependentSymbolicId{
lateinit var name: String
lateinit var parentEntitySymbolicId_Synthetic: ParentId
internal fun isNameInitialized(): Boolean = ::name.isInitialized
internal fun isParentEntitySymbolicId_SyntheticInitialized(): Boolean = ::parentEntitySymbolicId_Synthetic.isInitialized
override fun updateParentSymbolicId(connectionId: ConnectionId, parentId: SymbolicEntityId<*>): Boolean{
if (connectionId != ChildEntityImpl.PARENTENTITY_CONNECTION_ID || parentEntitySymbolicId_Synthetic == parentId){
return false
}
parentEntitySymbolicId_Synthetic = parentId as ParentId
return true
}
override fun connectionsInSymbolicId(): Set<ConnectionId>{
return ChildEntityImpl.CONNECTIONS_IN_SYMBOLIC_ID
}
override fun getLinks(): Set<SymbolicEntityId<*>>{
val result = HashSet<SymbolicEntityId<*>>()
result.add(parentEntitySymbolicId_Synthetic)
return result
}
override fun index(index: WorkspaceMutableIndex<SymbolicEntityId<*>>){
index.index(this, parentEntitySymbolicId_Synthetic)
}
override fun updateLinksIndex(prev: Set<SymbolicEntityId<*>>, index: WorkspaceMutableIndex<SymbolicEntityId<*>>){
val mutablePreviousSet = HashSet(prev)
val removedItem_parentEntitySymbolicId_Synthetic = mutablePreviousSet.remove(parentEntitySymbolicId_Synthetic)
if (!removedItem_parentEntitySymbolicId_Synthetic){
index.index(this, parentEntitySymbolicId_Synthetic)
}
for (removed in mutablePreviousSet){
index.remove(this, removed)
}
}
override fun updateLink(oldLink: SymbolicEntityId<*>, newLink: SymbolicEntityId<*>): Boolean{
var changed = false
val parentEntitySymbolicId_Synthetic_data = if (parentEntitySymbolicId_Synthetic == oldLink){
changed = true
newLink as ParentId
}
else{
null
}
if (parentEntitySymbolicId_Synthetic_data != null){
parentEntitySymbolicId_Synthetic = parentEntitySymbolicId_Synthetic_data
}
return changed
}
override fun newInstance(): ChildEntity = ChildEntityImpl(this)
override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<ChildEntity, *> = ChildEntityImpl.Builder(null)
override fun getMetadata(): EntityMetadata{
return MetadataStorageImpl.getMetadataByTypeFqn("com.intellij.workspaceModel.test.api.ChildEntity") as EntityMetadata
}
override fun getEntityInterface(): Class<out WorkspaceEntity>{
return ChildEntity::class.java
}
override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*>{
return ChildEntity(name, entitySource){
parents.filterIsInstance<ParentEntityBuilder>().singleOrNull()?.let { this.parentEntity = it }
}
}
override fun getRequiredParents(): List<Class<out WorkspaceEntity>>{
val res = mutableListOf<Class<out WorkspaceEntity>>()
res.add(ParentEntity::class.java)
return res
}
override fun equals(other: Any?): Boolean{
if (other == null) return false
if (this.javaClass != other.javaClass) return false
other as ChildEntityData
if (this.entitySource != other.entitySource) return false
if (this.name != other.name) return false
if (this.parentEntitySymbolicId_Synthetic != other.parentEntitySymbolicId_Synthetic) return false
return true
}
override fun equalsIgnoringEntitySource(other: Any?): Boolean{
if (other == null) return false
if (this.javaClass != other.javaClass) return false
other as ChildEntityData
if (this.name != other.name) return false
if (this.parentEntitySymbolicId_Synthetic != other.parentEntitySymbolicId_Synthetic) return false
return true
}
override fun hashCode(): Int{
var result = entitySource.hashCode()
result = 31 * result + name.hashCode()
return result
}
override fun hashCodeIgnoringEntitySource(): Int{
var result = javaClass.hashCode()
result = 31 * result + name.hashCode()
return result
}
}
