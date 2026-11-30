// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.parsing;

import com.intellij.openapi.util.TextRange;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PyNewStyleStringFormatParser;
import com.jetbrains.python.PyNewStyleStringFormatParser.Field;
import com.jetbrains.python.PyNewStyleStringFormatParser.ParseResult;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static com.jetbrains.python.PyStringFormatParser.ConstantChunk;
import static com.jetbrains.python.PyStringFormatParser.FormatStringChunk;
import static com.jetbrains.python.PyStringFormatParser.NewStyleSubstitutionChunk;
import static com.jetbrains.python.PyStringFormatParser.PercentSubstitutionChunk;
import static com.jetbrains.python.PyStringFormatParser.SubstitutionChunk;
import static com.jetbrains.python.PyStringFormatParser.filterSubstitutions;
import static com.jetbrains.python.PyStringFormatParser.parseNewStyleFormat;
import static com.jetbrains.python.PyStringFormatParser.parsePercentFormat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Subsystems.Parsing
@Layers.Functional
public class PyStringFormatParserTest {
  @Test
  public void testSimple() {
    List<FormatStringChunk> chunks = parsePercentFormat("abc");
    assertEquals(1, chunks.size());
    assertConstant(chunks.get(0), 0, 3);
  }

  private static void assertConstant(FormatStringChunk aChunk, final int start, final int end) {
    ConstantChunk chunk = (ConstantChunk)aChunk;
    assertEquals(start, chunk.getStartIndex());
    assertEquals(end, chunk.getEndIndex());
  }

  @Test
  public void testDoublePercent() {
    List<FormatStringChunk> chunks = parsePercentFormat("abc%%def");
    assertEquals(1, chunks.size());
    assertConstant(chunks.get(0), 0, 8);
  }

  @Test
  public void testFormat() {
    List<FormatStringChunk> chunks = parsePercentFormat("%s");
    assertEquals(1, chunks.size());
    PercentSubstitutionChunk chunk = (PercentSubstitutionChunk)chunks.get(0);
    assertEquals(0, chunk.getStartIndex());
    assertEquals(2, chunk.getEndIndex());
    assertEquals('s', chunk.getConversionType());
  }

  @Test
  public void testSubstitutionAfterFormat() {
    List<FormatStringChunk> chunks = parsePercentFormat("Hello, %s");
    assertEquals(2, chunks.size());
    assertConstant(chunks.get(0), 0, 7);
  }

  @Test
  public void testMappingKey() {
    List<FormatStringChunk> chunks = parsePercentFormat("%(language)s");
    assertEquals(1, chunks.size());
    PercentSubstitutionChunk chunk = (PercentSubstitutionChunk)chunks.get(0);
    assertEquals("language", chunk.getMappingKey());
    assertEquals('s', chunk.getConversionType());
  }

  @Test
  public void testConversionFlags() {
    List<FormatStringChunk> chunks = parsePercentFormat("%#0d");
    assertEquals(1, chunks.size());
    PercentSubstitutionChunk chunk = (PercentSubstitutionChunk)chunks.get(0);
    assertEquals("#0", chunk.getConversionFlags());
  }

  @Test
  public void testWidth() {
    List<FormatStringChunk> chunks = parsePercentFormat("%345d");
    assertEquals(1, chunks.size());
    SubstitutionChunk chunk = (SubstitutionChunk)chunks.get(0);
    assertEquals("345", chunk.getWidth());
  }

  @Test
  public void testPrecision() {
    List<FormatStringChunk> chunks = parsePercentFormat("%.2d");
    assertEquals(1, chunks.size());
    SubstitutionChunk chunk = (SubstitutionChunk)chunks.get(0);
    assertEquals("2", chunk.getPrecision());
  }

  @Test
  public void testLengthModifier() {
    List<FormatStringChunk> chunks = parsePercentFormat("%ld");
    assertEquals(1, chunks.size());
    PercentSubstitutionChunk chunk = (PercentSubstitutionChunk)chunks.get(0);
    assertEquals('l', chunk.getLengthModifier());
  }

  @Test
  public void testDoubleAsterisk() {
    List<FormatStringChunk> chunks = parsePercentFormat("%**d");
    assertEquals(2, chunks.size());
    PercentSubstitutionChunk chunk = (PercentSubstitutionChunk)chunks.get(0);
    assertEquals(2, chunk.getEndIndex());
    assertEquals('\0', chunk.getConversionType());
  }

  @Test
  public void testUnclosedMapping() {
    List<FormatStringChunk> chunks = parsePercentFormat("%(name1s");
    PercentSubstitutionChunk chunk = (PercentSubstitutionChunk)chunks.get(0);
    assertEquals("name1s", chunk.getMappingKey());
    assertTrue(chunk.isUnclosedMapping());
  }

  // PY-8372
  @Test
  public void testNewStyleAutomaticNumbering() {
    final List<SubstitutionChunk> chunks = filterSubstitutions(parseNewStyleFormat("{}, {}"));
    assertEquals(2, chunks.size());
    assertEquals(TextRange.create(0, 2), chunks.get(0).getTextRange());
    assertEquals(TextRange.create(4, 6), chunks.get(1).getTextRange());
  }

  // PY-8372
  @Test
  public void testNewStylePositionalArgs() {
    final List<SubstitutionChunk> chunks = filterSubstitutions(parseNewStyleFormat("{1}, {0}"));
    assertEquals(2, chunks.size());
    assertEquals(TextRange.create(0, 3), chunks.get(0).getTextRange());
    assertEquals(TextRange.create(5, 8), chunks.get(1).getTextRange());
  }

  // PY-8372
  @Test
  public void testNewStyleKeywordArgs() {
    final List<SubstitutionChunk> chunks = filterSubstitutions(parseNewStyleFormat("a{foo}{bar}bc"));
    assertEquals(2, chunks.size());
    assertEquals(TextRange.create(1, 6), chunks.get(0).getTextRange());
    assertEquals(TextRange.create(6, 11), chunks.get(1).getTextRange());
  }

  // PY-8372
  @Test
  public void testBracesEscaping() {
    final List<SubstitutionChunk> chunks = filterSubstitutions(parseNewStyleFormat("\\{\\}, {{}}"));
    assertEquals(1, chunks.size());
    assertEquals(TextRange.create(1, 4), chunks.get(0).getTextRange());
  }

  @Test
  public void testAutoPosition() {
    final List<SubstitutionChunk> oldStyleChunks = filterSubstitutions(parsePercentFormat("%s %(foo)s %(bar)s %*.*d"));
    assertIterableEquals(Arrays.asList(0, null, null, 1), ContainerUtil.map(oldStyleChunks, SubstitutionChunk::getAutoPosition));

    final List<SubstitutionChunk> newStyleChunks = filterSubstitutions(parseNewStyleFormat("'{foo} {} {bar} {0} {}'"));
    assertIterableEquals(Arrays.asList(null, 0, null, null, 1), ContainerUtil.map(newStyleChunks, SubstitutionChunk::getAutoPosition));
  }

  @Test
  public void testNewStyleConstant() {
    List<FormatStringChunk> chunks = parseNewStyleFormat("a");
    assertEquals(1, chunks.size());
    assertConstant(chunks.get(0), 0, 1);
  }

  @Test
  public void testNewStyleUnbalanced() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{{{foo}}");
    assertEquals(2, chunks.size());
  }

  @Test
  public void testNewStyleEscapingAndValue() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{{{foo}}}");
    assertEquals(3, chunks.size());
    assertEquals(TextRange.create(0, 2), chunks.get(0).getTextRange());
    assertEquals(TextRange.create(2, 7), chunks.get(1).getTextRange());
    assertEquals(TextRange.create(7, 9), chunks.get(2).getTextRange());
  }

  @Test
  public void testNewStyleSign() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{:+}");
    assertEquals(1, chunks.size());
    assertEquals(TextRange.create(0, 4), chunks.get(0).getTextRange());
    assertTrue(((NewStyleSubstitutionChunk)chunks.get(0)).hasSignOption());
  }

  @Test
  public void testNewStyleAlternateForm() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{:#}");
    assertEquals(1, chunks.size());
    assertEquals(TextRange.create(0, 4), chunks.get(0).getTextRange());
    assertTrue(((NewStyleSubstitutionChunk)chunks.get(0)).useAlternateForm());
  }

  @Test
  public void testNewStyleZeroPadded() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{:0}");
    assertEquals(1, chunks.size());
    assertEquals(TextRange.create(0, 4), chunks.get(0).getTextRange());
    assertTrue(((NewStyleSubstitutionChunk)chunks.get(0)).hasZeroPadding());
  }

  @Test
  public void testNewStyleWidth() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{:10}");
    assertEquals(1, chunks.size());
    assertEquals(TextRange.create(0, 5), chunks.get(0).getTextRange());
    assertEquals("10", ((NewStyleSubstitutionChunk)chunks.get(0)).getWidth());
  }

  @Test
  public void testNewStyleZeroPaddingWidth() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{:010}");
    assertEquals(1, chunks.size());
    assertEquals(TextRange.create(0, 6), chunks.get(0).getTextRange());
    assertTrue(((NewStyleSubstitutionChunk)chunks.get(0)).hasZeroPadding());
    assertEquals("10", ((NewStyleSubstitutionChunk)chunks.get(0)).getWidth());
  }

  @Test
  public void testNewStyleThousandSeparator() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{:,}");
    assertEquals(1, chunks.size());
    assertEquals(TextRange.create(0, 4), chunks.get(0).getTextRange());
    assertTrue(((NewStyleSubstitutionChunk)chunks.get(0)).hasThousandsSeparator());
  }

  @Test
  public void testNewStylePrecision() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{:.2}");
    assertEquals(1, chunks.size());
    assertEquals(TextRange.create(0, 5), chunks.get(0).getTextRange());
    assertEquals("2", ((NewStyleSubstitutionChunk)chunks.get(0)).getPrecision());
  }

  @Test
  public void testNewStyleConversionType() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{:d}");
    assertEquals(1, chunks.size());
    assertEquals(TextRange.create(0, 4), chunks.get(0).getTextRange());
    assertEquals('d', ((NewStyleSubstitutionChunk)chunks.get(0)).getConversionType());
  }

  @Test
  public void testNewStyleConversion() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{!s}");
    assertEquals(1, chunks.size());
    assertEquals(TextRange.create(0, 4), chunks.get(0).getTextRange());
    assertEquals("s", ((NewStyleSubstitutionChunk)chunks.get(0)).getConversion());
  }

  @Test
  public void testNewStyleUnicodeEscaping() {
    List<SubstitutionChunk> chunks = filterSubstitutions(parseNewStyleFormat("u\"\\N{LATIN SMALL LETTER B}{:s}\\N{NUMBER SIGN}\\\n" +
                                                                             "        {:s}\\N{LATIN SMALL LETTER B}\""));
    assertEquals(2, chunks.size());
    assertEquals('s', chunks.get(0).getConversionType());
    assertEquals('s', chunks.get(1).getConversionType());
  }

  @Test
  public void testNewStyleNestedFields() {
    final Field field = doParseAndGetFirstField("u'{foo:{bar} {baz}}'");
    assertEquals("foo", field.getFirstName());
    final List<Field> nestedFields = field.getNestedFields();
    assertEquals(2, nestedFields.size());
    assertEquals("bar", nestedFields.get(0).getFirstName());
    assertEquals("baz", nestedFields.get(1).getFirstName());
  }

  @Test
  public void testNewStyleTooNestedFields() {
    final ParseResult result = PyNewStyleStringFormatParser.parse("'{:{:{:{}}}} {}'");
    final List<Field> topLevelFields = result.getFields();
    assertEquals(2, topLevelFields.size());
    assertEquals(5, result.getAllFields().size());
    assertIterableEquals(List.of(1, 2, 3, 4, 1), result.getAllFields().stream().map(Field::getDepth).toList());
    assertIterableEquals(List.of(0, 1, 2, 3, 4), result.getAllFields().stream().map(SubstitutionChunk::getAutoPosition).toList());
  }

  @Test
  public void testNewStyleAttrAndLookups() {
    Field field;

    field = doParseAndGetFirstField("u'{foo'");
    assertEquals("foo", field.getFirstName());
    assertThat(field.getAttributesAndLookups()).isEmpty();

    field = doParseAndGetFirstField("u'{foo}'");
    assertEquals("foo", field.getFirstName());
    assertThat(field.getAttributesAndLookups()).isEmpty();

    field = doParseAndGetFirstField("u'{foo.bar.baz}'");
    assertEquals("foo", field.getFirstName());
    assertIterableEquals(List.of(".bar", ".baz"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("u'{foo[bar][baz]}'");
    assertEquals("foo", field.getFirstName());
    assertIterableEquals(List.of("[bar]", "[baz]"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("u'{foo.bar[baz]}'");
    assertEquals("foo", field.getFirstName());
    assertIterableEquals(List.of(".bar", "[baz]"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("u'{foo.bar[baz}'");
    assertEquals("foo", field.getFirstName());
    assertIterableEquals(List.of(".bar"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("u'{foo[{bar[baz]}'");
    assertEquals("foo", field.getFirstName());
    assertIterableEquals(List.of("[{bar[baz]"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("u'{foo[{} {0} {bar.baz}]'");
    assertEquals("foo", field.getFirstName());
    assertIterableEquals(List.of("[{} {0} {bar.baz}]"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("u'{foo[bar]baz'");
    assertEquals("foo", field.getFirstName());
    assertIterableEquals(List.of("[bar]"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0[foo][.!:][}]}'");
    assertEquals("0", field.getFirstName());
    assertIterableEquals(List.of("[foo]", "[.!:]", "[}]"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{.foo.bar}'");
    assertThat(field.getFirstName()).isEmpty();
    assertEquals(TextRange.create(2, 2), field.getFirstNameRange());
    assertIterableEquals(List.of(".foo", ".bar"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{}'");
    assertThat(field.getFirstName()).isEmpty();
    assertEquals(TextRange.create(2, 2), field.getFirstNameRange());

    field = doParseAndGetFirstField("'{:foo}'");
    assertThat(field.getFirstName()).isEmpty();
    assertEquals(TextRange.create(2, 2), field.getFirstNameRange());

    field = doParseAndGetFirstField("'{!r:foo}'");
    assertThat(field.getFirstName()).isEmpty();
    assertEquals(TextRange.create(2, 2), field.getFirstNameRange());
  }

  @Test
  public void testNewStyleIncompleteAttrAndLookups() {

    Field field;

    field = doParseAndGetFirstField("'{foo}'");
    assertEquals("foo", field.getFirstName());
    assertThat(field.getAttributesAndLookups()).isEmpty();

    // recover the first name
    field = doParseAndGetFirstField("'{foo'");
    assertEquals("foo", field.getFirstName());
    assertThat(field.getAttributesAndLookups()).isEmpty();

    field = doParseAndGetFirstField("'{foo");
    assertEquals("foo", field.getFirstName());
    assertThat(field.getAttributesAndLookups()).isEmpty();

    field = doParseAndGetFirstField("'{0[foo].bar[baz]}'");
    assertIterableEquals(List.of("[foo]", ".bar", "[baz]"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0[foo].bar[baz]'");
    assertIterableEquals(List.of("[foo]", ".bar", "[baz]"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0[foo].bar[baz]");
    assertIterableEquals(List.of("[foo]", ".bar", "[baz]"), field.getAttributesAndLookups());

    // do not recover unfinished lookups
    field = doParseAndGetFirstField("'{0[foo].bar[ba}'");
    assertIterableEquals(List.of("[foo]", ".bar"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0[foo].bar[ba!}'");
    assertIterableEquals(List.of("[foo]", ".bar"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0[foo].bar[ba:}'");
    assertIterableEquals(List.of("[foo]", ".bar"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0[foo].bar[ba'");
    assertIterableEquals(List.of("[foo]", ".bar"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0[foo].bar[ba");
    assertIterableEquals(List.of("[foo]", ".bar"), field.getAttributesAndLookups());

    // do not recover illegal attributes
    field = doParseAndGetFirstField("'{0[foo].bar[baz]quux}'");
    assertIterableEquals(List.of("[foo]", ".bar", "[baz]"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0[foo].bar[baz]quux!}'");
    assertIterableEquals(List.of("[foo]", ".bar", "[baz]"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0[foo].bar[baz]quux:}'");
    assertIterableEquals(List.of("[foo]", ".bar", "[baz]"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0[foo].bar[baz]quux'");
    assertIterableEquals(List.of("[foo]", ".bar", "[baz]"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0[foo].bar[baz]quux");
    assertIterableEquals(List.of("[foo]", ".bar", "[baz]"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0..}'");
    assertEquals("0", field.getFirstName());
    assertIterableEquals(List.of(".", "."), field.getAttributesAndLookups());

    // recover attributes
    field = doParseAndGetFirstField("'{0[foo].}'");
    assertIterableEquals(List.of("[foo]", "."), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0[foo].'");
    assertIterableEquals(List.of("[foo]", "."), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0[foo].");
    assertIterableEquals(List.of("[foo]", "."), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0[foo].bar}'");
    assertIterableEquals(List.of("[foo]", ".bar"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0[foo].bar'");
    assertIterableEquals(List.of("[foo]", ".bar"), field.getAttributesAndLookups());

    field = doParseAndGetFirstField("'{0[foo].bar");
    assertIterableEquals(List.of("[foo]", ".bar"), field.getAttributesAndLookups());
  }

  @Test
  public void testNewStyleAutoPosition() {
    final ParseResult result = PyNewStyleStringFormatParser.parse("'{foo} {} {bar} {0} {}'");
    final List<Field> topLevelFields = result.getFields();
    assertEquals(5, topLevelFields.size());

    assertEquals("foo", topLevelFields.get(0).getMappingKey());
    assertNull(topLevelFields.get(0).getManualPosition());
    assertNull(topLevelFields.get(0).getAutoPosition());

    assertNull(topLevelFields.get(1).getMappingKey());
    assertNull(topLevelFields.get(1).getManualPosition());
    assertEquals(0, (int)topLevelFields.get(1).getAutoPosition());

    assertEquals("bar", topLevelFields.get(2).getMappingKey());
    assertNull(topLevelFields.get(2).getManualPosition());
    assertNull(topLevelFields.get(2).getAutoPosition());

    assertNull(topLevelFields.get(3).getMappingKey());
    assertEquals(0, (int)topLevelFields.get(3).getManualPosition());
    assertNull(topLevelFields.get(3).getAutoPosition());

    assertNull(topLevelFields.get(4).getMappingKey());
    assertNull(topLevelFields.get(4).getManualPosition());
    assertEquals(1, (int)topLevelFields.get(4).getAutoPosition());
  }

  @Test
  public void testNewStyleNamedUnicodeEscapes() {
    final List<Field> fields = doParseAndGetTopLevelFields("u\"\\N{LATIN SMALL LETTER B}{:s}\\N{NUMBER SIGN}\\\n" +
                                                           "        {:s}\\N{LATIN SMALL LETTER B}\"");
    assertEquals(2, fields.size());
    assertEquals(":s", fields.get(0).getFormatSpec());
    assertEquals(":s", fields.get(1).getFormatSpec());
  }

  @Test
  public void testNewStyleNamedUnicodeEscapeInLookup() {
    final Field field = doParseAndGetFirstField("'{foo[\\N{ESCAPE WITH ]}]}'");
    assertIterableEquals(List.of("[\\N{ESCAPE WITH ]}]"), field.getAttributesAndLookups());
  }

  @Test
  public void testNewStyleNamedUnicodeEscapeInAttribute() {
    final Field field = doParseAndGetFirstField("'{foo.b\\N{ESCAPE WITH [}.b\\N{ESCAPE WITH .}}'");
    assertIterableEquals(List.of(".b\\N{ESCAPE WITH [}", ".b\\N{ESCAPE WITH .}"), field.getAttributesAndLookups());
  }

  @Test
  public void testNewStyleUnclosedLookupEndsWithRightBrace() {
    final Field field = doParseAndGetFirstField("u'{0[}'");
    assertEquals(-1, field.getRightBraceOffset());
    assertEquals(6, field.getFieldEnd());
    assertThat(field.getAttributesAndLookups()).isEmpty();
  }

  @NotNull
  private static List<Field> doParseAndGetTopLevelFields(@NotNull String nodeText) {
    final ParseResult result = PyNewStyleStringFormatParser.parse(nodeText);
    return result.getFields();
  }

  @NotNull
  private static Field doParseAndGetFirstField(@NotNull String nodeText) {
    final ParseResult result = PyNewStyleStringFormatParser.parse(nodeText);
    final List<Field> topLevelFields = result.getFields();
    assertEquals(1, topLevelFields.size());
    return topLevelFields.get(0);
  }

  @Test
  public void testNewStyleMappingKeyFormatSpec() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{a:d}");
    assertEquals(1, chunks.size());
    assertEquals(TextRange.create(0, 5), chunks.get(0).getTextRange());
    assertEquals("a", ((NewStyleSubstitutionChunk)chunks.get(0)).getMappingKey());
    assertEquals('d', ((NewStyleSubstitutionChunk)chunks.get(0)).getConversionType());
  }

  @Test
  public void testNewStyleMappingKeyConversionFormatSpec() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{a!s:.2d}");
    assertEquals(1, chunks.size());
    assertEquals(TextRange.create(0, 9), chunks.get(0).getTextRange());
    assertEquals("a", ((NewStyleSubstitutionChunk)chunks.get(0)).getMappingKey());
    assertEquals("s", ((NewStyleSubstitutionChunk)chunks.get(0)).getConversion());
    assertEquals("2", ((NewStyleSubstitutionChunk)chunks.get(0)).getPrecision());
    assertEquals('d', ((NewStyleSubstitutionChunk)chunks.get(0)).getConversionType());
  }

  @Test
  public void testSkipAlign() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{a:*^d}");
    assertEquals(1, chunks.size());
    assertEquals(TextRange.create(0, 7), chunks.get(0).getTextRange());
    assertEquals("a", ((NewStyleSubstitutionChunk)chunks.get(0)).getMappingKey());
    assertEquals('d', ((NewStyleSubstitutionChunk)chunks.get(0)).getConversionType());
  }

  @Test
  public void testNewStyleAllPossibleSpecs() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{a!s:#010,.2d}");
    assertEquals(1, chunks.size());
    assertEquals(TextRange.create(0, 14), chunks.get(0).getTextRange());
    assertEquals("a", ((NewStyleSubstitutionChunk)chunks.get(0)).getMappingKey());
    assertEquals("s", ((NewStyleSubstitutionChunk)chunks.get(0)).getConversion());
    assertEquals("2", ((NewStyleSubstitutionChunk)chunks.get(0)).getPrecision());
    assertEquals('d', ((NewStyleSubstitutionChunk)chunks.get(0)).getConversionType());
  }
  
  @Test
  public void testNewStyleFiledNameWithAttribute() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{foo.a}");
    assertEquals(1, chunks.size());
    final NewStyleSubstitutionChunk chunk = (NewStyleSubstitutionChunk)chunks.get(0);
    assertEquals(TextRange.create(0, 7), chunk.getTextRange());
    assertEquals("foo", chunk.getMappingKey());
    assertNotNull(chunk.getMappingKeyAttributeName());
    assertEquals("a", chunk.getMappingKeyAttributeName());
  }
  
  @Test
  public void testNewStyleFiledNameWithElementIndex() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{foo[a]}");
    assertEquals(1, chunks.size());
    final NewStyleSubstitutionChunk chunk = (NewStyleSubstitutionChunk)chunks.get(0);
    assertEquals(TextRange.create(0, 8), chunk.getTextRange());
    assertEquals("foo", chunk.getMappingKey());
    assertNotNull(chunk.getMappingKeyElementIndex());
    assertEquals("a", chunk.getMappingKeyElementIndex());
  }

  @Test
  public void testNewStyleFiledNameWithAttributeWithFormatSpec() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{foo.a:d}");
    assertEquals(1, chunks.size());
    final NewStyleSubstitutionChunk chunk = (NewStyleSubstitutionChunk)chunks.get(0);
    assertEquals(TextRange.create(0, 9), chunk.getTextRange());
    assertEquals("foo", chunk.getMappingKey());
    assertNotNull(chunk.getMappingKeyAttributeName());
    assertEquals("a", chunk.getMappingKeyAttributeName());
    assertEquals('d', chunk.getConversionType());
  }

  @Test
  public void testNewStyleFiledNameWithElementIndexWithFormatSpec() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{foo[a]:d}");
    assertEquals(1, chunks.size());
    final NewStyleSubstitutionChunk chunk = (NewStyleSubstitutionChunk)chunks.get(0);
    assertEquals(TextRange.create(0, 10), chunk.getTextRange());
    assertEquals("foo", chunk.getMappingKey());
    assertNotNull(chunk.getMappingKeyElementIndex());
    assertEquals("a", chunk.getMappingKeyElementIndex());
    assertEquals('d', chunk.getConversionType());
  } 
  
  @Test
  public void testNewStyleFieldNameWithNestedElementIndex() {
    final List<FormatStringChunk> chunks = parseNewStyleFormat("{foo[a][1].a[1]:d}");
    assertEquals(1, chunks.size());
    final NewStyleSubstitutionChunk chunk = (NewStyleSubstitutionChunk)chunks.get(0);
    assertEquals(TextRange.create(0, 18), chunk.getTextRange());
    assertEquals("foo", chunk.getMappingKey());
    assertNotNull(chunk.getMappingKeyElementIndex());
    assertEquals("a", chunk.getMappingKeyElementIndex());
    assertEquals('d', chunk.getConversionType());
  }
  
  @Test
  public void testAsciiFormatSpecifierOldStyleFormat() {
    final List<FormatStringChunk> chunks = parsePercentFormat("%a");
    assertEquals(1, chunks.size());
    final PercentSubstitutionChunk chunk = (PercentSubstitutionChunk)chunks.get(0);
    assertEquals('a', chunk.getConversionType());
  }
}
