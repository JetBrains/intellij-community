// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.stubindex

import com.intellij.psi.stubs.StringStubIndexExtension
import com.intellij.psi.stubs.StubIndexKey
import org.jetbrains.kotlin.psi.KtClassLikeDeclaration

/**
 * Indexes a top level class, object and type alias by fully qualified name.
 *
 * The index holds the top level part of [KotlinFullClassNameIndex] and
 * [KotlinFullTypeAliasNameIndex]. A caller that accepts every classifier kind needs one lookup
 * here instead of two. Unlike [KotlinFullClassNameIndex], the index holds no nested declaration
 * and no local declaration.
 */
class KotlinTopLevelClassLikeDeclarationFqNameIndex internal constructor() : StringStubIndexExtension<KtClassLikeDeclaration>() {
    companion object Helper : KotlinStringStubIndexHelper<KtClassLikeDeclaration>(KtClassLikeDeclaration::class.java) {
        override val indexKey: StubIndexKey<String, KtClassLikeDeclaration> =
            StubIndexKey.createIndexKey(KotlinTopLevelClassLikeDeclarationFqNameIndex::class.java.name)
    }

    override fun getKey(): StubIndexKey<String, KtClassLikeDeclaration> = indexKey

    override fun getVersion(): Int = super.getVersion() + 1
}
