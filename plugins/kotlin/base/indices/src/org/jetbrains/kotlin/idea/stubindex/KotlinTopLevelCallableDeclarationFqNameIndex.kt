// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.stubindex

import com.intellij.psi.stubs.StringStubIndexExtension
import com.intellij.psi.stubs.StubIndexKey
import org.jetbrains.kotlin.psi.KtCallableDeclaration

/**
 * Indexes a top level function and a top level property by fully qualified name.
 *
 * The index holds the union of [KotlinTopLevelFunctionFqnNameIndex] and
 * [KotlinTopLevelPropertyFqnNameIndex]. A caller that accepts both kinds needs one lookup here
 * instead of two.
 */
class KotlinTopLevelCallableDeclarationFqNameIndex internal constructor() : StringStubIndexExtension<KtCallableDeclaration>() {
    companion object Helper : KotlinStringStubIndexHelper<KtCallableDeclaration>(KtCallableDeclaration::class.java) {
        override val indexKey: StubIndexKey<String, KtCallableDeclaration> =
            StubIndexKey.createIndexKey(KotlinTopLevelCallableDeclarationFqNameIndex::class.java.name)
    }

    override fun getKey(): StubIndexKey<String, KtCallableDeclaration> = indexKey

    override fun getVersion(): Int = super.getVersion() + 1
}
