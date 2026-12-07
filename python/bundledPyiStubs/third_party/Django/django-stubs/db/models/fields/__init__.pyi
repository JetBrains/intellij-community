import decimal
import uuid
from collections.abc import Callable, Iterable, Mapping, Sequence
from datetime import date, time, timedelta
from datetime import datetime as real_datetime
from typing import Any, ClassVar, Generic, Literal, Protocol, Self, TypeAlias, overload, type_check_only

from django import forms
from django.core.checks import CheckMessage
from django.core.validators import _ValidatorCallable
from django.db.backends.base.base import BaseDatabaseWrapper
from django.db.models import Model
from django.db.models.expressions import Col, Combinable, Expression, Func
from django.db.models.fields.reverse_related import ForeignObjectRel
from django.db.models.query import _OrderByFieldName
from django.db.models.query_utils import Q, RegisterLookupMixin
from django.db.models.sql.compiler import SQLCompiler, _AsSqlType, _ParamsT
from django.forms.widgets import Widget
from django.utils.choices import BlankChoiceIterator, _Choice, _ChoiceNamedGroup, _ChoicesCallable, _ChoicesInput
from django.utils.datastructures import DictWrapper
from django.utils.functional import _Getter, _StrOrPromise, cached_property
from typing_extensions import TypedDict, TypeVar, Unpack, deprecated, override

class Empty: ...
class NOT_PROVIDED: ...

# RemovedInDjango70Warning
BLANK_CHOICE_DASH: list[tuple[str, str]]

BLANK_CHOICE_LABEL: _StrOrPromise

_ChoicesList: TypeAlias = Sequence[_Choice] | Sequence[_ChoiceNamedGroup]
_LimitChoicesTo: TypeAlias = Q | dict[str, Any]
_LimitChoicesToCallable: TypeAlias = Callable[[], _LimitChoicesTo]

_F_co = TypeVar("_F_co", bound=Field, covariant=True)

@type_check_only
class _FieldDescriptor(Protocol[_F_co]):
    """
    Accessing fields of a model class (not instance) returns an object conforming to this protocol.
    Depending on field type this could be DeferredAttribute, ForwardManyToOneDescriptor, FileDescriptor, etc.
    """

    @property
    def field(self) -> _F_co: ...

_AllLimitChoicesTo: TypeAlias = _LimitChoicesTo | _LimitChoicesToCallable | _ChoicesCallable  # ruff: ignore[unused-private-type-alias]
_ErrorMessagesMapping: TypeAlias = Mapping[str, _StrOrPromise]
_ErrorMessagesDict: TypeAlias = dict[str, _StrOrPromise]

_ST_contra = TypeVar("_ST_contra", contravariant=True, default=Any)
_GT_co = TypeVar("_GT_co", covariant=True, default=Any)

# Keyword arguments shared by every Field constructor, factored out so subclass constructors stay short.
# `primary_key`, `max_length` and `db_default` vary per field, so each constructor spells them out.
# Custom fields can reuse it; it only exists in the stubs.
# `closed=True` (PEP 728) makes ty reject unknown keys passed through `**kwargs`.
@type_check_only
class FieldInitKwargs(TypedDict, total=False, closed=True):
    unique: bool
    blank: bool
    db_index: bool
    default: Any
    editable: bool
    serialize: bool
    unique_for_date: str | None
    unique_for_month: str | None
    unique_for_year: str | None
    choices: _ChoicesInput | None
    help_text: _StrOrPromise
    db_column: str | None
    db_tablespace: str | None
    auto_created: bool
    validators: Iterable[_ValidatorCallable]
    error_messages: _ErrorMessagesMapping | None
    db_comment: str | None

class Field(RegisterLookupMixin, Generic[_ST_contra, _GT_co]):
    """
    Typing model fields.

    How does this work?
    Let's take a look at the self-contained example
    (it is way easier than our django implementation, but has the same concept).

    To understand this example you need:
    1. Be familiar with descriptors: https://docs.python.org/3/howto/descriptor.html
    2. Follow our explanation below

    Let's start with defining our fake model class and fake integer field.

    .. code:: python

        from typing import Generic

        class Model(object):
            ...

        _SetType = int | float  # You can assign ints and floats
        _GetType = int  # access type is always `int`

        class IntField(object):
            def __get__(self, instance: Model, owner) -> _GetType:
                ...

            def __set__(self, instance, value: _SetType) -> None:
                ...

    Now, let's create our own example model,
    this would be something like ``User`` in your own apps:

    .. code:: python

        class Example(Model):
            count = IntField()

    And now, lets test that our reveal type works:

    .. code:: python

        example = Example()
        reveal_type(example.count)
        # Revealed type is "int"

        example.count = 1.5  # ok
        example.count = 'a'
        # Incompatible types in assignment
        # (expression has type "str", variable has type "int | float")

    Notice, that this is not magic. This is how descriptors work with ``mypy``.

    We also need ``_pyi_lookup_exact_type`` to help inside our plugin.
    It is required to enhance parts like ``filter`` queries.
    """

    _pyi_lookup_exact_type: Any

    help_text: _StrOrPromise
    attname: str
    auto_created: bool
    primary_key: bool
    remote_field: ForeignObjectRel | None
    is_relation: bool
    related_model: type[Model] | None
    generated: ClassVar[bool]
    one_to_many: bool | None
    one_to_one: bool | None
    many_to_many: bool | None
    many_to_one: bool | None
    max_length: int | None
    model: type[Model]
    name: str
    verbose_name: _StrOrPromise
    description: _StrOrPromise | _Getter[_StrOrPromise]
    blank: bool
    null: bool
    editable: bool
    empty_strings_allowed: bool
    choices: _ChoicesList | None
    db_column: str | None
    db_comment: str | None
    db_default: type[NOT_PROVIDED] | Expression | Any
    column: str | None
    concrete: bool
    default: Any
    empty_values: Sequence[Any]
    creation_counter: int
    auto_creation_counter: int
    default_validators: list[_ValidatorCallable]
    default_error_messages: ClassVar[_ErrorMessagesDict]
    hidden: bool
    system_check_removed_details: Any | None
    system_check_deprecated_details: Any | None
    non_db_attrs: tuple[str, ...]
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool = False,
        rel: ForeignObjectRel | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    @type_check_only
    def __set__(self, instance: Any, value: _ST_contra | Combinable) -> None: ...
    # class access
    @overload
    @type_check_only
    def __get__(self, instance: None, owner: Any) -> _FieldDescriptor[Self]: ...
    # Model instance access
    @overload
    @type_check_only
    def __get__(self, instance: Model, owner: Any) -> _GT_co: ...
    # non-Model instances
    @overload
    @type_check_only
    def __get__(self, instance: Any, owner: Any) -> Self: ...
    def check(self, **kwargs: Any) -> list[CheckMessage]: ...
    def get_col(self, alias: str, output_field: Field | None = None) -> Col: ...
    @cached_property
    def cached_col(self) -> Col: ...
    def select_format(self, compiler: SQLCompiler, sql: str, params: _ParamsT) -> _AsSqlType: ...
    def deconstruct(self) -> tuple[str, str, Sequence[Any], dict[str, Any]]: ...
    def clone(self) -> Self: ...
    def __lt__(self, other: Any) -> bool: ...
    def __le__(self, other: Any) -> bool: ...
    def __gt__(self, other: Any) -> bool: ...
    def __ge__(self, other: Any) -> bool: ...
    def __deepcopy__(self, memodict: dict[int, Any]) -> Self: ...
    def __copy__(self) -> Self: ...
    def get_pk_value_on_save(self, instance: Model) -> Any: ...
    def to_python(self, value: Any) -> Any: ...
    @cached_property
    def error_messages(self) -> _ErrorMessagesDict: ...
    @cached_property
    def validators(self) -> list[_ValidatorCallable]: ...
    def run_validators(self, value: Any) -> None: ...
    def validate(self, value: Any, model_instance: Model | None) -> None: ...
    def clean(self, value: Any, model_instance: Model | None) -> Any: ...
    def db_type_parameters(self, connection: BaseDatabaseWrapper) -> DictWrapper[Any]: ...
    def db_check(self, connection: BaseDatabaseWrapper) -> str | None: ...
    def db_type(self, connection: BaseDatabaseWrapper) -> str | None: ...
    def rel_db_type(self, connection: BaseDatabaseWrapper) -> str | None: ...
    def cast_db_type(self, connection: BaseDatabaseWrapper) -> str | None: ...
    def db_parameters(self, connection: BaseDatabaseWrapper) -> dict[str, str | None]: ...
    def db_type_suffix(self, connection: BaseDatabaseWrapper) -> str | None: ...
    def get_db_converters(self, connection: BaseDatabaseWrapper) -> list[Callable[..., Any]]: ...
    @cached_property
    def unique(self) -> bool: ...
    @property
    def db_tablespace(self) -> str: ...
    @property
    def db_returning(self) -> bool: ...
    descriptor_class: type
    def set_attributes_from_name(self, name: str) -> None: ...
    def contribute_to_class(self, cls: type[Model], name: str, private_only: bool = False) -> None: ...
    def get_filter_kwargs_for_object(self, obj: Model) -> dict[str, Any]: ...
    def get_attname(self) -> str: ...
    def get_attname_column(self) -> tuple[str, str | None]: ...
    def get_internal_type(self) -> str: ...
    def pre_save(self, model_instance: Model, add: bool) -> Any: ...
    def get_prep_value(self, value: Any) -> Any: ...
    def get_db_prep_value(self, value: Any, connection: BaseDatabaseWrapper, prepared: bool = False) -> Any: ...
    def get_db_prep_save(self, value: Any, connection: BaseDatabaseWrapper) -> Any: ...
    def has_default(self) -> bool: ...
    def has_db_default(self) -> bool: ...
    def get_default(self) -> Any: ...
    def get_choices(
        self,
        include_blank: bool = True,
        blank_choice: _ChoicesList | None = None,
        limit_choices_to: _LimitChoicesTo | None = None,
        ordering: Sequence[_OrderByFieldName] = (),
    ) -> BlankChoiceIterator | _ChoicesList: ...
    def value_to_string(self, obj: Model) -> str: ...
    @property
    def flatchoices(self) -> list[_Choice]: ...
    def save_form_data(self, instance: Model, data: Any) -> None: ...
    def formfield(
        self,
        *,
        form_class: type[forms.Field] | None = ...,
        choices_form_class: type[forms.ChoiceField] | None = ...,
        required: bool = ...,
        widget: Widget | type[Widget] | None = ...,
        label: _StrOrPromise | None = ...,
        initial: Any | None = ...,
        help_text: _StrOrPromise = ...,
        error_messages: _ErrorMessagesMapping | None = ...,
        show_hidden_initial: bool = ...,
        validators: Iterable[_ValidatorCallable] = ...,
        localize: bool = ...,
        disabled: bool = ...,
        label_suffix: str | None = ...,
        **kwargs: Any,
        # Subclasses are allowed to return None
    ) -> forms.Field | None: ...
    def value_from_object(self, obj: Model) -> _GT_co: ...
    def slice_expression(self, expression: Expression, start: int, length: int | None) -> Func: ...

_ST_Int_contra = TypeVar("_ST_Int_contra", contravariant=True, default=float | int | str)
_GT_Int_co = TypeVar("_GT_Int_co", covariant=True, default=int)

class IntegerField(Field[_ST_Int_contra, _GT_Int_co]):
    _pyi_lookup_exact_type: str | int
    # `IntegerField()` or `IntegerField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `IntegerField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: IntegerField[float | int | str | None, int | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(IntegerField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `IntegerField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

class PositiveIntegerRelDbTypeMixin:
    def rel_db_type(self, connection: BaseDatabaseWrapper) -> str: ...

# mypy and pyright don't solve a subclass's type parameters from an inherited self-annotated overload,
# so subclasses repeat their parent's `__init__` overloads to keep `SmallIntegerField(null=True)` nullable.
# pyrefly and ty get it right from the inherited overloads alone.
# TODO: drop the repeated overloads once mypy and pyright support it,
# see https://github.com/python/mypy/issues/22395 and https://github.com/microsoft/pyright/issues/11989.
class SmallIntegerField(IntegerField[_ST_Int_contra, _GT_Int_co]):
    # `SmallIntegerField()` or `SmallIntegerField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `SmallIntegerField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: SmallIntegerField[float | int | str | None, int | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(SmallIntegerField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `SmallIntegerField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

class BigIntegerField(IntegerField[_ST_Int_contra, _GT_Int_co]):
    MAX_BIGINT: ClassVar[int]
    # `BigIntegerField()` or `BigIntegerField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `BigIntegerField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: BigIntegerField[float | int | str | None, int | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(BigIntegerField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `BigIntegerField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

class PositiveIntegerField(PositiveIntegerRelDbTypeMixin, IntegerField[_ST_Int_contra, _GT_Int_co]):
    integer_field_class: type[IntegerField[Any, Any]]
    # `PositiveIntegerField()` or `PositiveIntegerField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `PositiveIntegerField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: PositiveIntegerField[float | int | str | None, int | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(PositiveIntegerField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `PositiveIntegerField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

class PositiveSmallIntegerField(PositiveIntegerRelDbTypeMixin, SmallIntegerField[_ST_Int_contra, _GT_Int_co]):
    integer_field_class: type[SmallIntegerField[Any, Any]]
    # `PositiveSmallIntegerField()` or `PositiveSmallIntegerField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `PositiveSmallIntegerField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: PositiveSmallIntegerField[float | int | str | None, int | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(PositiveSmallIntegerField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `PositiveSmallIntegerField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

class PositiveBigIntegerField(PositiveIntegerRelDbTypeMixin, BigIntegerField[_ST_Int_contra, _GT_Int_co]):
    integer_field_class: type[BigIntegerField[Any, Any]]
    # `PositiveBigIntegerField()` or `PositiveBigIntegerField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `PositiveBigIntegerField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: PositiveBigIntegerField[float | int | str | None, int | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(PositiveBigIntegerField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `PositiveBigIntegerField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

_ST_Float_contra = TypeVar("_ST_Float_contra", contravariant=True, default=float | int | str)
_GT_Float_co = TypeVar("_GT_Float_co", covariant=True, default=float)

class FloatField(Field[_ST_Float_contra, _GT_Float_co]):
    _pyi_lookup_exact_type: float
    # `FloatField()` or `FloatField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `FloatField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: FloatField[float | int | str | None, float | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(FloatField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `FloatField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

_ST_Decimal_contra = TypeVar("_ST_Decimal_contra", contravariant=True, default=str | float | decimal.Decimal)
_GT_Decimal_co = TypeVar("_GT_Decimal_co", covariant=True, default=decimal.Decimal)

class DecimalField(Field[_ST_Decimal_contra, _GT_Decimal_co]):
    _pyi_lookup_exact_type: str | int | decimal.Decimal
    max_digits: int
    decimal_places: int
    # `DecimalField()` or `DecimalField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        max_digits: int | None = None,
        decimal_places: int | None = None,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `DecimalField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: DecimalField[str | float | decimal.Decimal | None, decimal.Decimal | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        max_digits: int | None = None,
        decimal_places: int | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(DecimalField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        max_digits: int | None = None,
        decimal_places: int | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `DecimalField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        max_digits: int | None = None,
        decimal_places: int | None = None,
        *,
        null: bool,
        primary_key: bool = False,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    @cached_property
    def context(self) -> decimal.Context: ...

_ST_Char_contra = TypeVar("_ST_Char_contra", contravariant=True, default=str | int)
_GT_Char_co = TypeVar("_GT_Char_co", covariant=True, default=str)

class CharField(Field[_ST_Char_contra, _GT_Char_co]):
    # objects are converted to string before comparison
    _pyi_lookup_exact_type: Any
    db_collation: str | None
    # `CharField()` or `CharField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `CharField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: CharField[str | int | None, str | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(CharField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `CharField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

class CommaSeparatedIntegerField(CharField[_ST_Char_contra, _GT_Char_co]):
    # `CommaSeparatedIntegerField()` or `CommaSeparatedIntegerField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `CommaSeparatedIntegerField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: CommaSeparatedIntegerField[str | int | None, str | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(CommaSeparatedIntegerField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `CommaSeparatedIntegerField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

class SlugField(CharField[_ST_Char_contra, _GT_Char_co]):
    # `SlugField()` or `SlugField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        allow_unicode: bool = False,
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = 50,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `SlugField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: SlugField[str | int | None, str | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        allow_unicode: bool = False,
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = 50,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(SlugField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        allow_unicode: bool = False,
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = 50,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `SlugField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        allow_unicode: bool = False,
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = 50,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

_ST_Email_contra = TypeVar("_ST_Email_contra", contravariant=True, default=str)

class EmailField(CharField[_ST_Email_contra, _GT_Char_co]):
    # `EmailField()` or `EmailField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `EmailField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: EmailField[str | None, str | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(EmailField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `EmailField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

class URLField(CharField[_ST_Char_contra, _GT_Char_co]):
    # `URLField()` or `URLField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = 200,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `URLField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: URLField[str | int | None, str | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = 200,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(URLField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = 200,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `URLField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = 200,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

_ST_Text_contra = TypeVar("_ST_Text_contra", contravariant=True, default=str)
_GT_Text_co = TypeVar("_GT_Text_co", covariant=True, default=str)

class TextField(Field[_ST_Text_contra, _GT_Text_co]):
    # objects are converted to string before comparison
    _pyi_lookup_exact_type: Any
    db_collation: str | None
    # `TextField()` or `TextField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `TextField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: TextField[str | None, str | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(TextField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `TextField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        db_collation: str | None = None,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

_ST_Bool_contra = TypeVar("_ST_Bool_contra", contravariant=True, default=bool)
_GT_Bool_co = TypeVar("_GT_Bool_co", covariant=True, default=bool)

class BooleanField(Field[_ST_Bool_contra, _GT_Bool_co]):
    _pyi_lookup_exact_type: bool
    # `BooleanField()` or `BooleanField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `BooleanField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: BooleanField[bool | None, bool | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(BooleanField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `BooleanField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

_ST_NBool_contra = TypeVar("_ST_NBool_contra", contravariant=True, default=bool | None)
_GT_NBool_co = TypeVar("_GT_NBool_co", covariant=True, default=bool | None)

class NullBooleanField(BooleanField[_ST_NBool_contra, _GT_NBool_co]):
    _pyi_lookup_exact_type: bool | None  # type: ignore[assignment]

_ST_IP_contra = TypeVar("_ST_IP_contra", contravariant=True, default=str)
_GT_IP_co = TypeVar("_GT_IP_co", covariant=True, default=str)

class IPAddressField(Field[_ST_IP_contra, _GT_IP_co]):
    # `IPAddressField()` or `IPAddressField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `IPAddressField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: IPAddressField[str | None, str | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(IPAddressField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `IPAddressField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

_ST_GenIP_contra = TypeVar("_ST_GenIP_contra", contravariant=True, default=str | int | Callable[..., Any])

class GenericIPAddressField(Field[_ST_GenIP_contra, _GT_IP_co]):
    default_error_messages: ClassVar[_ErrorMessagesDict]
    unpack_ipv4: bool
    protocol: str
    # `GenericIPAddressField()` or `GenericIPAddressField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        protocol: str = "both",
        unpack_ipv4: bool = False,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `GenericIPAddressField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: GenericIPAddressField[str | int | Callable[..., Any] | None, str | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        protocol: str = "both",
        unpack_ipv4: bool = False,
        *,
        null: Literal[True],
        primary_key: bool = False,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(GenericIPAddressField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        protocol: str = "both",
        unpack_ipv4: bool = False,
        *,
        null: Literal[True],
        primary_key: bool = False,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `GenericIPAddressField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        protocol: str = "both",
        unpack_ipv4: bool = False,
        *,
        null: bool,
        primary_key: bool = False,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

class DateTimeCheckMixin:
    def check(self, **kwargs: Any) -> list[CheckMessage]: ...

_ST_Date_contra = TypeVar("_ST_Date_contra", contravariant=True, default=str | date)
_GT_Date_co = TypeVar("_GT_Date_co", covariant=True, default=date)

class DateField(DateTimeCheckMixin, Field[_ST_Date_contra, _GT_Date_co]):
    _pyi_lookup_exact_type: str | date
    auto_now: bool
    auto_now_add: bool
    # `DateField()` or `DateField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        auto_now: bool = False,
        auto_now_add: bool = False,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `DateField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: DateField[str | date | None, date | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        auto_now: bool = False,
        auto_now_add: bool = False,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(DateField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        auto_now: bool = False,
        auto_now_add: bool = False,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `DateField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        auto_now: bool = False,
        auto_now_add: bool = False,
        *,
        null: bool,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    @override
    def contribute_to_class(self, cls: type[Model], name: str, **kwargs: Any) -> None: ...  # type: ignore[override]

_ST_Time_contra = TypeVar("_ST_Time_contra", contravariant=True, default=str | time | real_datetime)
_GT_Time_co = TypeVar("_GT_Time_co", covariant=True, default=time)

class TimeField(DateTimeCheckMixin, Field[_ST_Time_contra, _GT_Time_co]):
    auto_now: bool
    auto_now_add: bool
    # `TimeField()` or `TimeField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        auto_now: bool = False,
        auto_now_add: bool = False,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `TimeField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: TimeField[str | time | real_datetime | None, time | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        auto_now: bool = False,
        auto_now_add: bool = False,
        *,
        null: Literal[True],
        primary_key: bool = False,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(TimeField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        auto_now: bool = False,
        auto_now_add: bool = False,
        *,
        null: Literal[True],
        primary_key: bool = False,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `TimeField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        auto_now: bool = False,
        auto_now_add: bool = False,
        *,
        null: bool,
        primary_key: bool = False,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

_ST_DateTime_contra = TypeVar("_ST_DateTime_contra", contravariant=True, default=str | real_datetime | date)
_GT_DateTime_co = TypeVar("_GT_DateTime_co", covariant=True, default=real_datetime)

class DateTimeField(DateField[_ST_DateTime_contra, _GT_DateTime_co]):
    _pyi_lookup_exact_type: str | real_datetime
    # `DateTimeField()` or `DateTimeField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        auto_now: bool = False,
        auto_now_add: bool = False,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `DateTimeField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: DateTimeField[str | real_datetime | date | None, real_datetime | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        auto_now: bool = False,
        auto_now_add: bool = False,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(DateTimeField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        auto_now: bool = False,
        auto_now_add: bool = False,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `DateTimeField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        auto_now: bool = False,
        auto_now_add: bool = False,
        *,
        null: bool,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

_ST_UUID_contra = TypeVar("_ST_UUID_contra", contravariant=True, default=str | uuid.UUID)
_GT_UUID_co = TypeVar("_GT_UUID_co", covariant=True, default=uuid.UUID)

class UUIDField(Field[_ST_UUID_contra, _GT_UUID_co]):
    _pyi_lookup_exact_type: uuid.UUID | str
    # `UUIDField()` or `UUIDField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        *,
        name: str | None = None,  # unlike other fields, keyword-only at runtime
        null: Literal[False] = False,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `UUIDField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: UUIDField[str | uuid.UUID | None, uuid.UUID | None],
        verbose_name: _StrOrPromise | None = None,
        *,
        name: str | None = None,  # unlike other fields, keyword-only at runtime
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(UUIDField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        *,
        name: str | None = None,  # unlike other fields, keyword-only at runtime
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `UUIDField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        *,
        name: str | None = None,  # unlike other fields, keyword-only at runtime
        null: bool,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

_ST_FilePath_contra = TypeVar("_ST_FilePath_contra", contravariant=True, default=str)
_GT_FilePath_co = TypeVar("_GT_FilePath_co", covariant=True, default=str)

class FilePathField(Field[_ST_FilePath_contra, _GT_FilePath_co]):
    path: str | Callable[..., str]
    match: str | None
    recursive: bool
    allow_files: bool
    allow_folders: bool
    # `FilePathField()` or `FilePathField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        path: str | Callable[..., str] = "",
        match: str | None = None,
        recursive: bool = False,
        allow_files: bool = True,
        allow_folders: bool = False,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        max_length: int = 100,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `FilePathField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: FilePathField[str | None, str | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        path: str | Callable[..., str] = "",
        match: str | None = None,
        recursive: bool = False,
        allow_files: bool = True,
        allow_folders: bool = False,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int = 100,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(FilePathField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        path: str | Callable[..., str] = "",
        match: str | None = None,
        recursive: bool = False,
        allow_files: bool = True,
        allow_folders: bool = False,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int = 100,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `FilePathField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        path: str | Callable[..., str] = "",
        match: str | None = None,
        recursive: bool = False,
        allow_files: bool = True,
        allow_folders: bool = False,
        *,
        null: bool,
        primary_key: bool = False,
        max_length: int = 100,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

_ST_Binary_contra = TypeVar("_ST_Binary_contra", contravariant=True, default=bytes | bytearray | memoryview)
_GT_Binary_co = TypeVar("_GT_Binary_co", covariant=True, default=bytes | memoryview)

class BinaryField(Field[_ST_Binary_contra, _GT_Binary_co]):
    # `BinaryField()` or `BinaryField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `BinaryField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: BinaryField[bytes | bytearray | memoryview | None, bytes | memoryview | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(BinaryField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `BinaryField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    def get_placeholder_sql(self, value: Any, compiler: SQLCompiler, connection: BaseDatabaseWrapper) -> _AsSqlType: ...

_ST_Duration_contra = TypeVar("_ST_Duration_contra", contravariant=True, default=str | timedelta)
_GT_Duration_co = TypeVar("_GT_Duration_co", covariant=True, default=timedelta)

class DurationField(Field[_ST_Duration_contra, _GT_Duration_co]):
    # `DurationField()` or `DurationField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[False] = False,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `DurationField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: DurationField[str | timedelta | None, timedelta | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(DurationField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: Literal[True],
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `DurationField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        *,
        null: bool,
        primary_key: bool = False,
        max_length: int | None = None,
        db_default: type[NOT_PROVIDED] | Expression | Any = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...

class AutoFieldMixin:
    db_returning: bool
    def __init__(self, *args: Any, **kwargs: Any) -> None: ...
    def check(self, **kwargs: Any) -> list[CheckMessage]: ...
    def deconstruct(self) -> tuple[str, str, Sequence[Any], dict[str, Any]]: ...
    def validate(self, value: Any, model_instance: Model | None) -> None: ...
    def get_db_prep_value(self, value: Any, connection: BaseDatabaseWrapper, prepared: bool = False) -> Any: ...
    def get_db_prep_save(self, value: Any, connection: BaseDatabaseWrapper) -> Any: ...
    def contribute_to_class(self, cls: type[Model], name: str, **kwargs: Any) -> None: ...
    def formfield(self, **kwargs: Any) -> None: ...

class AutoFieldMeta(type): ...

_ST_Auto_contra = TypeVar("_ST_Auto_contra", contravariant=True, default=int | str | None)
_GT_Auto_co = TypeVar("_GT_Auto_co", covariant=True, default=int)

class AutoField(AutoFieldMixin, IntegerField[_ST_Auto_contra, _GT_Auto_co], metaclass=AutoFieldMeta):  # type: ignore[misc]
    _pyi_lookup_exact_type: str | int
    # pyrefly types the implicit `id` from these, not from the type parameters. TODO: drop once it does.
    _pyi_private_set_type: int | str | None
    _pyi_private_get_type: int

class BigAutoField(AutoFieldMixin, BigIntegerField[_ST_Auto_contra, _GT_Auto_co]): ...  # type: ignore[misc]
class SmallAutoField(AutoFieldMixin, SmallIntegerField[_ST_Auto_contra, _GT_Auto_co]): ...  # type: ignore[misc]

__all__ = [
    "BLANK_CHOICE_DASH",
    "BLANK_CHOICE_LABEL",
    "NOT_PROVIDED",
    "AutoField",
    "BigAutoField",
    "BigIntegerField",
    "BinaryField",
    "BooleanField",
    "CharField",
    "CommaSeparatedIntegerField",
    "DateField",
    "DateTimeField",
    "DecimalField",
    "DurationField",
    "EmailField",
    "Empty",
    "Field",
    "FilePathField",
    "FloatField",
    "GenericIPAddressField",
    "IPAddressField",
    "IntegerField",
    "NullBooleanField",
    "PositiveBigIntegerField",
    "PositiveIntegerField",
    "PositiveSmallIntegerField",
    "SlugField",
    "SmallAutoField",
    "SmallIntegerField",
    "TextField",
    "TimeField",
    "URLField",
    "UUIDField",
]
