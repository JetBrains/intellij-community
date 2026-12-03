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

package com.intellij.refactoring.rename.naming;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class NameSuggesterTest {
  @Test
  public void testChanges1() {
    doChangesTest("NameSuggesterTest", "NameUnifierTest", "[<Suggester,Unifier>]");
  }

  @Test
  public void testChanges2() {
    doChangesTest("CompletionContext", "CompletionResult", "[<Context,Result>]");
  }

  @Test
  public void testChanges3() {
    doChangesTest("CodeCompletionContext", "CompletionResult", "[<Code,>, <Context,Result>]");
  }

  @Test
  public void testChanges4() {
    doChangesTest("A", "B", "[<A,B>]");
  }

  @Test
  public void testChanges5() {
    doChangesTest("PsiManager", "PsiManagerImpl", "[<,Impl>]");
  }

  @Test
  public void testChanges6() {
    doChangesTest("IBase", "IMain", "[<Base,Main>]");
  }

  @Test
  public void testChanges7() {
    doChangesTest("FooBarBazAbaCaba", "FooAbaBazBarCaba", "[<BarBaz,>, <,BazBar>]");
  }

  @Test
  public void testChanges8() {
    doChangesTest("FooBar", "BarFoo", "[<Foo,>, <,Foo>]");
  }

  @Test
  public void testSuggestions1() {
    doSuggestionTest("NameSuggesterTest", "NameUnifierTest", "suggester", "unifier");
  }

  @Test
  public void testSuggestions2() {
    doSuggestionTest("CompletionContext", "CompletionResult", "completionContext", "completionResult");
  }

  @Test
  public void testSuggestions3() {
    doSuggestionTest("CompletionContext", "CompletionResult", "context", "result");
  }


  @Test
  public void testSuggestions4() {
    doSuggestionTest("CompletionContext", "CompletionResult", "codeCompletionContext", "codeCompletionResult");
  }

  @Test
  public void testSuggestions5() {
    doSuggestionTest("CodeCompletionContext", "CompletionResult", "codeCompletionContext", "completionResult");
  }

  @Test
  public void testSuggestions6() {
    doSuggestionTest("CodeCompletionContext", "CompletionResult", "context", "result");
  }

  @Test
  public void testSuggestions7() {
    doSuggestionTest("CodeCompletionContext", "CompletionResult", "contextWithAdvances", "resultWithAdvances");
  }

  @Test
  public void testSuggestions8() {
    doSuggestionTest("CodeCompletionContext", "CompletionResult", "_context", "_result");
  }

  @Test
  public void testSuggestions9() {
    doSuggestionTest("CodeCompletionContext", "CompletionResult", "p_context", "p_result");
  }

  @Test
  public void testSuggestions10() {
    doSuggestionTest("IBase", "IMain", "base", "main");
  }

  @Test
  public void testSuggestions11() {
    doSuggestionTest("Descriptor", "BasicDescriptor", "descriptor", "basicDescriptor");
  }

  @Test
  public void testSuggestions12() {
    doSuggestionTest("Provider", "ObjectProvider", "provider", "objectProvider");
  }

  @Test
  public void testSuggestions13() {
    doSuggestionTest("SimpleModel", "Model", "simpleModel", "model");
  }


  @Test
  public void testSuggestions14() {
    doSuggestionTest("ConfigItem", "Config", "item", "item");
  }

  @Test
  public void testSuggestions15() {
    doSuggestionTest("Transaction", "TransactionPolicy", "transaction", "transactionPolicy");
  }

  @Test
  public void testSuggestions16() {
    doSuggestionTest("Transaction", "TransactionPolicyHandler", "transaction", "transactionPolicyHandler");
  }

  @Test
  public void testSuggestions17() {
    doSuggestionTest("Transaction", "StrictTransactionPolicyHandler", "transaction", "strictTransactionPolicyHandler");
  }

  @Test
  public void testSuggestions18() {
    doSuggestionTest("Foo", "FooTask", "fooImpl", "fooTaskImpl");
  }

  @Test
  public void testSuggestions19() {
    doSuggestionTest("Foo", "FooTask", "implFoo", "implFooTask");
  }

  @Test
  public void testSuggestions20() {
    doSuggestionTest("Foo", "TaskFoo", "fooImpl", "taskFooImpl");
  }

  @Test
  public void testSuggestions21() {
    doSuggestionTest("Foo", "TaskFoo", "implFoo", "implTaskFoo");
  }

  @Test
  public void testSuggestions22() {
    doSuggestionTest("Foo", "FooBar", "someFooAwesome", "someFooBarAwesome");
  }

  @Test
  public void testSuggestions23() {
    doSuggestionTest("Foo", "FooBarBaz", "someFooAwesome", "someFooBarBazAwesome");
  }

  @Test
  public void testSuggestions24() {
    doSuggestionTest("FooBar", "FooBarBaz", "someFooBarAwesome", "someFooBarBazAwesome");
  }

  @Test
  public void testSuggestions25() {
    doSuggestionTest("FooBar", "Foo", "someFooBarAwesome", "someFooAwesome");
  }

  @Test
  public void testSuggestions26() {
    doSuggestionTest("FooBarBaz", "FooBar", "someFooBarBazAwesome", "someFooBarAwesome");
  }

  @Test
  public void testSuggestions27() {
    doSuggestionTest("FooBarBaz", "AbaBarCaba", "someFooBarBazAwesome", "someAbaBarCabaAwesome");
  }

  @Test
  public void testSuggestions28() {
    doSuggestionTest("FooBarBaz", "Baz", "someFooBarBazAwesome", "someBazAwesome");
  }

  @Test
  public void testSuggestions29() {
    doSuggestionTest("FooBarBaz", "Bar", "someFooBarBazAwesome", "someBarAwesome");
  }

  @Test
  public void testSuggestions30() {
    doSuggestionTest("FooBarBaz", "FooAbaBaz", "someFooBarBazAwesome", "someFooAbaBazAwesome");
  }

  @Test
  public void testSuggestions31() {
    doSuggestionTest("Foo", "BarFoo", "someFooAwesome", "someBarFooAwesome");
  }

  @Test
  public void testSuggestions32() {
    doSuggestionTest("FooBar", "BazFooBar", "someFooBarAwesome", "someBazFooBarAwesome");
  }

  @Test
  public void testSuggestions33() {
    doSuggestionTest("FooBar", "BarFoo", "someFooBarAwesome", "someBarFooAwesome");
  }

  @Test
  public void testSuggestions34() {
    doSuggestionTest("FooBarBazAbaCaba", "FooAbaBazBarCaba", "someFooBarBazAbaCabaAwesome", "someFooAbaBazBarCabaAwesome");
  }

  @Test
  public void testSuggestions35() {
    doSuggestionTest("Foo", "Bar", "someFooAwesome", "someBarAwesome");
  }

  @Test
  public void testSuggestions36() {
    doSuggestionTest("FooBar", "FooBarBaz", "someBarAwesome", "someBarBazAwesome");
  }

  @Test
  public void testSuggestions37() {
    doSuggestionTest("BarBaz", "FooBarBaz", "someBarAwesome", "someFooBarAwesome");
  }

  @Test
  public void testSuggestions38() {
    doSuggestionTest("Bar", "FooBarBaz", "someBarAwesome", "someFooBarBazAwesome");
  }

  @Test
  public void testSingleLetterPrefix() {
    doSuggestionTest("ClassA", "QClassA", "classA","qClassA");
  }
  
  @Test
  public void testMultiLetterPrefix() {
    doSuggestionTest("Encoder", "URLEncoder", "encoder", "urlEncoder");
  }

  private static void doChangesTest(String oldClassName, String newClassName, String changes) {
    final NameSuggester suggester = new NameSuggester(oldClassName, newClassName);
    assertEquals(changes, suggester.getChanges().toString()
    );
  }

  private static void doSuggestionTest(String oldClassName, String newClassName, String variableName, String expectedSuggestion) {
    final NameSuggester suggester = new NameSuggester(oldClassName, newClassName);
    assertEquals(expectedSuggestion, suggester.suggestName(variableName));
  }
}
