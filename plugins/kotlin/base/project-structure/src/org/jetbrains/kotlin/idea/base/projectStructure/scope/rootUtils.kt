// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.projectStructure.scope

import it.unimi.dsi.fastutil.objects.Object2IntMap
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap

/**
 * Creates a map from objects [T] to their index in the given [LinkedHashSet]. This allows retrieving the index where the element had been
 * at in the original linked hash set, for example to compare the precedence between two objects.
 */
internal fun <T : Any> LinkedHashSet<T>.toObject2IndexMap(): Object2IntMap<T> {
    var i = 1
    val map = Object2IntOpenHashMap<T>(this.size)
    for (element in this) {
        map.put(element, i++)
    }
    return map
}
