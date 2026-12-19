/*
 * Copyright 2001-2012 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jetbrains.java.generate.element;

import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import org.jetbrains.annotations.ApiStatus;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Element utilities.
 */
public final class ElementUtils {

    private ElementUtils() {}

    /**
     * Gets the list of members to be put in the VelocityContext.
     *
     * @param members a list of {@link PsiMember} objects.
     * @return a filtered list of only the fields as {@link FieldElement} objects.
     */
    public static List<FieldElement> getOnlyAsFieldElements(Collection<? extends PsiMember> members,
                                                            Collection<? extends PsiMember> selectedNotNullMembers,
                                                            boolean useAccessors) {
        return getOnlyAsFieldElements(members, selectedNotNullMembers, useAccessors, false);
    }

    /**
     * {@link #getOnlyAsFieldElements(Collection, Collection, boolean)} for a caller that reads the elements at once.
     *
     * @param typeOnDemand true to compute the properties that need the resolve of the type on their first read.
     *                     The caller must then read the elements while the PSI of the members is the PSI of this call.
     */
    @ApiStatus.Internal
    public static List<FieldElement> getOnlyAsFieldElements(Collection<? extends PsiMember> members,
                                                            Collection<? extends PsiMember> selectedNotNullMembers,
                                                            boolean useAccessors,
                                                            boolean typeOnDemand) {
        List<FieldElement> fieldElementList = new ArrayList<>();

        for (PsiMember member : members) {
            if (member instanceof PsiField field) {
              FieldElement fe = newFieldElement(field, useAccessors, typeOnDemand);
                if (selectedNotNullMembers.contains(member)) {
                    fe.setNotNull(true);
                }
                fieldElementList.add(fe);
            }
        }

        return fieldElementList;
    }

    /**
     * Gets the list of members to be put in the VelocityContext.
     *
     * @param members a list of {@link PsiMember} objects.
     * @return a filtered list of only the methods as a {@link MethodElement} objects.
     */
    public static List<MethodElement> getOnlyAsMethodElements(Collection<? extends PsiMember> members) {
        return getOnlyAsMethodElements(members, false);
    }

    /**
     * {@link #getOnlyAsMethodElements(Collection)} for a caller that reads the elements at once.
     *
     * @param typeOnDemand see {@link #getOnlyAsFieldElements(Collection, Collection, boolean, boolean)}
     */
    @ApiStatus.Internal
    public static List<MethodElement> getOnlyAsMethodElements(Collection<? extends PsiMember> members, boolean typeOnDemand) {
        List<MethodElement> methodElementList = new ArrayList<>();

        for (PsiMember member : members) {
            if (member instanceof PsiMethod method) {
              MethodElement me = newMethodElement(method, typeOnDemand);
                methodElementList.add(me);
            }
        }

        return methodElementList;
    }

    /**
     * Gets the list of members to be put in the VelocityContext.
     *
     * @param members                  a list of {@link PsiMember} objects.
     * @param selectedNotNullMembers  a list of @NotNull objects
     * @return a filtered list of only the methods as a {@link FieldElement} or {@link MethodElement} objects.
     */
    public static List<Element> getOnlyAsFieldAndMethodElements(Collection<? extends PsiMember> members,
                                                                Collection<? extends PsiMember> selectedNotNullMembers,
                                                                boolean useAccessors) {
        return getOnlyAsFieldAndMethodElements(members, selectedNotNullMembers, useAccessors, false);
    }

    /**
     * {@link #getOnlyAsFieldAndMethodElements(Collection, Collection, boolean)} for a caller that reads the elements at once.
     *
     * @param typeOnDemand see {@link #getOnlyAsFieldElements(Collection, Collection, boolean, boolean)}
     */
    @ApiStatus.Internal
    public static List<Element> getOnlyAsFieldAndMethodElements(Collection<? extends PsiMember> members,
                                                                Collection<? extends PsiMember> selectedNotNullMembers,
                                                                boolean useAccessors,
                                                                boolean typeOnDemand) {
        List<Element> elementList = new ArrayList<>();

        for (PsiMember member : members) {
            AbstractElement element = null;
            if (member instanceof PsiField field) {
              element = newFieldElement(field, useAccessors, typeOnDemand);
            } else if (member instanceof PsiMethod method) {
              element = newMethodElement(method, typeOnDemand);
            }

            if (element != null) {
              if (selectedNotNullMembers.contains(member)) {
                element.setNotNull(true);
              }
              elementList.add(element);
            }
        }
        return elementList;
    }

    private static FieldElement newFieldElement(PsiField field, boolean useAccessors, boolean typeOnDemand) {
        return typeOnDemand ? ElementFactory.newFieldElementWithTypeOnDemand(field, useAccessors)
                            : ElementFactory.newFieldElement(field, useAccessors);
    }

    private static MethodElement newMethodElement(PsiMethod method, boolean typeOnDemand) {
        return typeOnDemand ? ElementFactory.newMethodElementWithTypeOnDemand(method) : ElementFactory.newMethodElement(method);
    }
}
