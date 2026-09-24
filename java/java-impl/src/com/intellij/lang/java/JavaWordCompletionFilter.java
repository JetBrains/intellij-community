/*
 * Copyright 2000-2009 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

/*
 * @author max
 */
package com.intellij.lang.java;

import com.intellij.lang.DefaultWordCompletionFilter;
import com.intellij.psi.JavaDocTokenType;
import com.intellij.psi.impl.source.tree.JavaDocElementType;
import com.intellij.psi.tree.IElementType;
import org.jetbrains.annotations.NotNull;

public final class JavaWordCompletionFilter extends DefaultWordCompletionFilter {
  @Override
  public boolean isWordCompletionEnabledIn(@NotNull IElementType element) {
    if (JavaDocElementType.DOC_COMMENT_TOKENS.contains(element)) return false;
    if (JavaDocTokenType.ALL_JAVADOC_TOKENS.contains(element)) return element != JavaDocTokenType.DOC_TAG_NAME;
    return super.isWordCompletionEnabledIn(element);
  }

  @Override
  public boolean isWordCompletionInDumbModeEnabled() {
    return false;
  }
}