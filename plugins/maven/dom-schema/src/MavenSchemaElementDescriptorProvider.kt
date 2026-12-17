// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.maven.dom.schema

import com.intellij.psi.impl.source.xml.XmlElementDescriptorProvider
import com.intellij.psi.xml.XmlTag
import com.intellij.xml.XmlElementDescriptor

/**
 * Gives a tag of a Maven XML file the descriptor of the bundled Maven schema.
 * The schema comes from the kind of the file, see [MavenSchemaElementDescriptorHolder].
 */
internal class MavenSchemaElementDescriptorProvider : XmlElementDescriptorProvider {
  override fun getDescriptor(tag: XmlTag): XmlElementDescriptor? {
    return MavenSchemaElementDescriptorHolder.getInstance(tag.project).getDescriptor(tag)
  }
}
