// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.structuralsearch;

import com.intellij.openapi.util.JDOMUtil;
import org.jdom.Element;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * @author Bas Leijdekkers
 */
public class MatchVariableConstraintTest {

  @Test
  public void testConvertRegExpToTypeString() {
    assertEquals("char[]|int[]", MatchVariableConstraint.convertRegExpTypeToTypeString("char\\[]|int\\[\\]"),
                 "convert array types correctly");
    assertEquals("java.lang.String", MatchVariableConstraint.convertRegExpTypeToTypeString("java.lang.String"),
                 "consider dots without following meta chars a regular dot (common mistake)");
    assertEquals("", MatchVariableConstraint.convertRegExpTypeToTypeString("start.*"));
    assertEquals("int|long", MatchVariableConstraint.convertRegExpTypeToTypeString("(int|long)"), "parentheses");
    assertEquals("", MatchVariableConstraint.convertRegExpTypeToTypeString("\\w"));
  }

  @Test
  public void testConvertTypeStringToRegExp() {
    assertEquals("char\\[\\]|int\\[\\]", MatchVariableConstraint.convertTypeStringToRegExp("char[]|int[]"));
  }

  @Test
  public void testWriteExternal() {
    final MatchVariableConstraint constraint = new MatchVariableConstraint();
    constraint.setName("elephant");
    constraint.setNameOfExprType("String");
    constraint.setNameOfFormalArgType("String");
    final Element test = new Element("constraint");
    constraint.writeExternal(test);
    assertEquals("<constraint name=\"elephant\" nameOfExprType=\"String\" nameOfFormalType=\"String\" within=\"\" contains=\"\" />",
                 JDOMUtil.writeElement(test));
  }

  @Test
  public void testAdditionalConstraints() {
    final MatchVariableConstraint constraint = new MatchVariableConstraint();
    assertNull(constraint.getAdditionalConstraint("hypergolic"));
    try {
      constraint.putAdditionalConstraint("reférence", "test");
      fail();
    } catch (IllegalArgumentException ignored) {}
    try {
      constraint.putAdditionalConstraint("Capital", "test");
      fail();
    } catch (IllegalArgumentException ignored) {}
    try {
      constraint.putAdditionalConstraint("words with spaces", "test");
      fail();
    } catch (IllegalArgumentException ignored) {}

    constraint.putAdditionalConstraint("test", "test");
    assertFalse(constraint.equals(new MatchVariableConstraint()));

    final Element element = new Element("constraint");
    constraint.writeExternal(element);
    assertEquals("<constraint name=\"\" within=\"\" contains=\"\" _test=\"test\" />",
                 JDOMUtil.writeElement(element));
    final MatchVariableConstraint constraint2 = new MatchVariableConstraint();
    constraint2.readExternal(element);
    assertEquals("test", constraint2.getAdditionalConstraint("test"));
    final MatchVariableConstraint constraint3 = constraint2.copy();
    assertEquals("test", constraint3.getAdditionalConstraint("test"));
    assertEquals(1, constraint2.getAllAdditionalConstraints().size(), String.valueOf(constraint2.getAllAdditionalConstraints()));

    constraint.putAdditionalConstraint("test", null);
    assertEquals(new MatchVariableConstraint(), constraint);
  }

}