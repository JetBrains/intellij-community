import sys
from _typeshed import Incomplete
from builtins import property as _builtins_property
from collections.abc import Callable, MutableMapping
from enum import Enum as _StdlibEnum, EnumMeta as _StdlibEnumMeta, Flag as _StdlibFlag, auto as auto
from typing import Any, Final, Generic, TypeVar, overload, type_check_only
from typing_extensions import Self

__all__ = [
    "NamedConstant",
    "Constant",
    "constant",
    "skip",
    "nonmember",
    "member",
    "no_arg",
    "Member",
    "NonMember",
    "bin",
    "Enum",
    "IntEnum",
    "AutoNumberEnum",
    "OrderedEnum",
    "UniqueEnum",
    "StrEnum",
    "UpperStrEnum",
    "LowerStrEnum",
    "ReprEnum",
    "Flag",
    "IntFlag",
    "enum_property",
    "AddValue",
    "MagicValue",
    "MultiValue",
    "NoAlias",
    "Unique",
    "AddValueEnum",
    "MultiValueEnum",
    "NoAliasEnum",
    "enum",
    "extend_enum",
    "unique",
    "property",
    "NamedTuple",
    "SqliteEnum",
    "_reduce_ex_by_name",
    "FlagBoundary",
    "STRICT",
    "CONFORM",
    "EJECT",
    "KEEP",
    "add_stdlib_integration",
    "remove_stdlib_integration",
    "getargspec",
    "raise_with_traceback",
    "raise_from_none",
    "AutoEnum",
]

_T = TypeVar("_T")
_EnumMemberT = TypeVar("_EnumMemberT", bound=_StdlibEnum)
_EnumerationT = TypeVar("_EnumerationT", bound=type[_StdlibEnum])

def __getattr__(name: str) -> Incomplete: ...

class EnumType(_StdlibEnumMeta): ...

EnumMeta = EnumType

class Enum(_StdlibEnum, metaclass=EnumType):
    @_builtins_property
    def values(self) -> tuple[Any, ...]: ...

if sys.version_info >= (3, 11):
    from enum import ReprEnum as _StdlibReprEnum

    class ReprEnum(Enum, _StdlibReprEnum): ...

else:
    class ReprEnum(Enum): ...

class IntEnum(int, ReprEnum):
    _value_: int

class StrEnum(str, ReprEnum):
    _value_: str
    @staticmethod
    def _generate_next_value_(name: str, start: int, count: int, last_values: list[str]) -> str: ...

class LowerStrEnum(StrEnum): ...
class UpperStrEnum(StrEnum): ...

class Flag(Enum, _StdlibFlag): ...

class IntFlag(int, ReprEnum, Flag):
    def __or__(self, other: int) -> Self: ...
    def __and__(self, other: int) -> Self: ...
    def __xor__(self, other: int) -> Self: ...
    def __invert__(self) -> Self: ...
    __ror__ = __or__
    __rand__ = __and__
    __rxor__ = __xor__

class AutoEnum(Enum): ...

class AutoNumberEnum(Enum):
    def __new__(cls, *args: Any, **kwds: Any) -> Self: ...

class AddValueEnum(Enum): ...
class MultiValueEnum(Enum): ...
class NoAliasEnum(Enum): ...
class UniqueEnum(Enum): ...

class OrderedEnum(Enum):
    def __ge__(self, other: Self) -> bool: ...
    def __gt__(self, other: Self) -> bool: ...
    def __le__(self, other: Self) -> bool: ...
    def __lt__(self, other: Self) -> bool: ...

class SqliteEnum(Enum):
    def __conform__(self, protocol: object) -> str | None: ...

if sys.version_info >= (3, 11):
    from enum import (
        CONFORM as CONFORM,
        EJECT as EJECT,
        KEEP as KEEP,
        STRICT as STRICT,
        FlagBoundary as FlagBoundary,
        member as member,
        nonmember as nonmember,
        property as property,
    )

else:
    from types import DynamicClassAttribute as property

    class FlagBoundary(StrEnum):
        STRICT = "strict"
        CONFORM = "conform"
        EJECT = "eject"
        KEEP = "keep"

    STRICT: Final = FlagBoundary.STRICT
    CONFORM: Final = FlagBoundary.CONFORM
    EJECT: Final = FlagBoundary.EJECT
    KEEP: Final = FlagBoundary.KEEP

    class member(Generic[_T]):
        value: _T
        def __init__(self, value: _T) -> None: ...

    class nonmember(Generic[_T]):
        value: _T
        def __init__(self, value: _T) -> None: ...
        def __get__(self, instance: object, owner: type | None = None) -> _T: ...

skip = nonmember
Member = member
NonMember = nonmember
enum_property = property

@type_check_only
class _EnumConstant: ...

AddValue: Final[_EnumConstant]
MagicValue: Final[_EnumConstant]
MultiValue: Final[_EnumConstant]
NoAlias: Final[_EnumConstant]
Unique: Final[_EnumConstant]

class enum:
    name: str | None
    def __init__(self, *args: Any, **kwds: Any) -> None: ...
    @_builtins_property
    def args(self) -> tuple[Any, ...]: ...
    @_builtins_property
    def kwds(self) -> dict[str, Any]: ...

def unique(enumeration: _EnumerationT) -> _EnumerationT: ...
def extend_enum(enumeration: type[_EnumMemberT], name: str, *args: Any, **kwds: Any) -> _EnumMemberT: ...
@overload
def export(collection: _T, namespace: MutableMapping[str, Any]) -> _T: ...
@overload
def export(collection: MutableMapping[str, Any], namespace: None = None) -> Callable[[_T], _T]: ...
def bin(value: int, max_bits: int | None = None, invert: bool = False) -> str: ...
def _reduce_ex_by_name(self: _StdlibEnum, proto: int) -> str: ...
def add_stdlib_integration() -> None: ...
def remove_stdlib_integration() -> None: ...

NamedConstant: Incomplete
Constant: Incomplete
constant: Incomplete
NamedTuple: Incomplete
no_arg: Incomplete
getargspec: Incomplete
raise_with_traceback: Incomplete
raise_from_none: Incomplete
