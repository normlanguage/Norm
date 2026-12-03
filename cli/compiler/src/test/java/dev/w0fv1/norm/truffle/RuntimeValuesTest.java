package dev.w0fv1.norm.truffle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.w0fv1.norm.core.BuiltinTypeId;
import dev.w0fv1.norm.core.CoreNullability;
import dev.w0fv1.norm.core.CoreType;
import dev.w0fv1.norm.core.CoreTypeConstructor;
import dev.w0fv1.norm.core.CoreValueCategory;
import dev.w0fv1.norm.core.DefinitionHasher;
import dev.w0fv1.norm.core.DefinitionId;
import dev.w0fv1.norm.core.DefinitionOccurrenceId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class RuntimeValuesTest {
  @Test
  void isolatesCollectionConstructorBackings() {
    CoreType type = listType(CoreType.INTEGER);
    var input = new ArrayList<Object>(List.of(1, 2));
    var array = new RuntimeValues.ArrayValue(arrayType(CoreType.INTEGER), input);
    var list = new RuntimeValues.ListValue(type, input);

    input.set(0, 3);
    assertEquals(List.of(1, 2), array.values);
    assertEquals(List.of(1, 2), list.values);

    array.values.set(0, 4);
    list.values.add(5);
    assertEquals(List.of(3, 2), input);
    assertEquals(List.of(4, 2), array.values);
    assertEquals(List.of(1, 2, 5), list.values);
  }

  @Test
  void copiesNestedArrayAndListValuesIntoIndependentStorage() {
    CoreType type = listType(CoreType.INTEGER);
    var inner = new RuntimeValues.ListValue(type, List.of(1));
    var array = new RuntimeValues.ArrayValue(arrayType(type), List.of(inner));
    var outer = new RuntimeValues.ListValue(listType(array.type), List.of(array));

    var outerCopy = (RuntimeValues.ListValue) RuntimeValues.copy(outer);
    var arrayCopy = (RuntimeValues.ArrayValue) outerCopy.values.getFirst();
    var innerCopy = (RuntimeValues.ListValue) arrayCopy.values.getFirst();
    assertTrue(RuntimeValues.equal(outer, outerCopy));

    inner.values.add(2);
    innerCopy.values.add(3);
    assertEquals(List.of(1, 2), inner.values);
    assertEquals(List.of(1, 3), innerCopy.values);

    outer.values.clear();
    arrayCopy.values.set(0, null);
    assertEquals(1, outerCopy.values.size());
    assertSame(inner, array.values.getFirst());
  }

  @Test
  void comparesEnumValuesByDefinitionTypeVariantAndPayload() {
    DefinitionId first = new DefinitionId(DefinitionHasher.hashGroup(new byte[] {1}), 0);
    DefinitionId second = new DefinitionId(DefinitionHasher.hashGroup(new byte[] {2}), 0);
    CoreType integerResult = resultType(CoreType.INTEGER);
    CoreType stringResult = resultType(CoreType.STRING);

    assertTrue(
        RuntimeValues.equal(
            new RuntimeValues.EnumValue(first, integerResult, "Result", "Ok", List.of(1), null),
            new RuntimeValues.EnumValue(first, integerResult, "Renamed", "Ok", List.of(1), null)));
    assertFalse(
        RuntimeValues.equal(
            new RuntimeValues.EnumValue(first, integerResult, "Result", "Ok", List.of(1), null),
            new RuntimeValues.EnumValue(second, integerResult, "Result", "Ok", List.of(1), null)));
    assertFalse(
        RuntimeValues.equal(
            new RuntimeValues.EnumValue(first, integerResult, "Result", "Ok", List.of(1), null),
            new RuntimeValues.EnumValue(first, stringResult, "Result", "Ok", List.of(1), null)));
    assertFalse(
        RuntimeValues.equal(
            new RuntimeValues.EnumValue(first, integerResult, "Result", "Ok", List.of(1), null),
            new RuntimeValues.EnumValue(
                first, integerResult, "Result", "Error", List.of(1), null)));
    assertFalse(
        RuntimeValues.equal(
            new RuntimeValues.EnumValue(first, integerResult, "Result", "Ok", List.of(1), null),
            new RuntimeValues.EnumValue(first, integerResult, "Result", "Ok", List.of(2), null)));
  }

  @Test
  void copiesEnumPayloadAndFormatsTheConstructedValue() {
    DefinitionId definition = new DefinitionId(DefinitionHasher.hashGroup(new byte[] {1}), 0);
    RuntimeValues.ListValue payload = new RuntimeValues.ListValue(CoreType.INTEGER);
    payload.values.add(1);
    RuntimeValues.EnumValue value =
        new RuntimeValues.EnumValue(
            definition, resultType(CoreType.INTEGER), "Result", "Ok", List.of(payload), null);

    RuntimeValues.EnumValue copied = (RuntimeValues.EnumValue) RuntimeValues.copy(value);
    payload.values.add(2);

    assertNotSame(value, copied);
    assertEquals(1, ((RuntimeValues.ListValue) value.field(0)).values.size());
    assertEquals(1, ((RuntimeValues.ListValue) copied.field(0)).values.size());
    assertEquals(
        "Result.Ok(1)",
        new RuntimeValues.EnumValue(
                definition, resultType(CoreType.INTEGER), "Result", "Ok", List.of(1), null)
            .toString());
  }

  @Test
  void givesEqualCompositeValuesTheSameLanguageHash() {
    RuntimeValues.ListValue first = new RuntimeValues.ListValue(listType(CoreType.INTEGER));
    first.values.addAll(List.of(1, 2));
    RuntimeValues.ListValue second = new RuntimeValues.ListValue(listType(CoreType.INTEGER));
    second.values.addAll(List.of(1, 2));

    assertTrue(RuntimeValues.equal(first, second));
    assertEquals(RuntimeValues.hash(first), RuntimeValues.hash(second));
  }

  @Test
  void storesResolvedRuntimeTypesForRangeAndStringBuilderValues() {
    CoreType rangeType = declaredType("Range", CoreValueCategory.VALUE);
    CoreType builderType = declaredType("StringBuilder", CoreValueCategory.VALUE);

    assertEquals(
        rangeType, RuntimeValues.runtimeType(new RuntimeValues.RangeValue(rangeType, 0, 2, 1)));
    assertEquals(
        builderType,
        RuntimeValues.runtimeType(new RuntimeValues.BuilderValue(builderType, "Norm")));
  }

  @Test
  void preservesReferenceLocationIdentityAcrossCopiesEqualityAndHashing() {
    DefinitionId definition = new DefinitionId(DefinitionHasher.hashGroup(new byte[] {3}), 0);
    CoreType type = declaredType("Box", CoreValueCategory.IDENTITY);
    DefinitionOccurrenceId occurrence = new DefinitionOccurrenceId(definition, 0);
    RuntimeValues.AggregateInfo info =
        new RuntimeValues.AggregateInfo(
            definition,
            "Box",
            2,
            List.of(
                new RuntimeValues.FieldPlan(
                    occurrence,
                    "first",
                    0,
                    true,
                    List.of(),
                    CoreType.INTEGER,
                    java.util.Optional.empty()),
                new RuntimeValues.FieldPlan(
                    occurrence,
                    "second",
                    1,
                    true,
                    List.of(),
                    CoreType.INTEGER,
                    java.util.Optional.empty())),
            Map.of(),
            java.util.Set.of(definition),
            null);
    RuntimeValues.ObjectValue receiver = new RuntimeValues.ObjectValue(info, type);
    RuntimeValues.ObjectValue otherReceiver = new RuntimeValues.ObjectValue(info, type);
    RuntimeValues.FieldReference first =
        new RuntimeValues.FieldReference(receiver, info.fields().get(0).key());
    RuntimeValues.FieldReference same =
        new RuntimeValues.FieldReference(receiver, info.fields().get(0).key());
    RuntimeValues.FieldReference otherField =
        new RuntimeValues.FieldReference(receiver, info.fields().get(1).key());
    RuntimeValues.FieldReference otherObject =
        new RuntimeValues.FieldReference(otherReceiver, info.fields().get(0).key());

    receiver.writeRawField(info.fields().get(0).key(), 7);

    assertEquals(7, same.read());
    assertEquals(first, RuntimeValues.copy(first));
    assertTrue(RuntimeValues.equal(first, same));
    assertEquals(RuntimeValues.hash(first), RuntimeValues.hash(same));
    assertFalse(RuntimeValues.equal(first, otherField));
    assertFalse(RuntimeValues.equal(first, otherObject));
  }

  @Test
  void copiesOpaqueValuesButSharesOpaqueResourceIdentity() {
    CoreType valueType = declaredType("OpaqueValue", CoreValueCategory.VALUE);
    CoreType resourceType = declaredType("OpaqueResource", CoreValueCategory.IDENTITY);
    RuntimeValues.OpaqueValue value =
        new RuntimeValues.OpaqueValue(valueType, "payload", "OpaqueValue");
    ManagedResource handle = new ResourceScope().register("resource", () -> {});
    RuntimeValues.OpaqueResource resource =
        new RuntimeValues.OpaqueResource(resourceType, handle, "OpaqueResource");

    Object valueCopy = RuntimeValues.copy(value);
    Object resourceCopy = RuntimeValues.copy(resource);

    assertNotSame(value, valueCopy);
    assertTrue(RuntimeValues.equal(value, valueCopy));
    assertEquals(RuntimeValues.hash(value), RuntimeValues.hash(valueCopy));
    assertSame(resource, resourceCopy);
  }

  private static CoreType resultType(CoreType argument) {
    return new CoreType.Declared(
        new CoreTypeConstructor.Builtin(new BuiltinTypeId("std.core.List")),
        List.of(argument),
        CoreValueCategory.VALUE,
        CoreNullability.NON_NULL);
  }

  private static CoreType arrayType(CoreType argument) {
    return new CoreType.Declared(
        new CoreTypeConstructor.Builtin(new BuiltinTypeId("std.core.Array")),
        List.of(argument),
        CoreValueCategory.VALUE,
        CoreNullability.NON_NULL);
  }

  private static CoreType listType(CoreType argument) {
    return new CoreType.Declared(
        new CoreTypeConstructor.Builtin(new BuiltinTypeId("std.core.List")),
        List.of(argument),
        CoreValueCategory.VALUE,
        CoreNullability.NON_NULL);
  }

  private static CoreType declaredType(String name, CoreValueCategory category) {
    return new CoreType.Declared(
        new CoreTypeConstructor.Builtin(new BuiltinTypeId("std.core." + name)),
        List.of(),
        category,
        CoreNullability.NON_NULL);
  }
}
