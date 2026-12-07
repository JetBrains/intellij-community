from collections.abc import Callable
from typing import Any, Literal, Protocol, Self, overload, type_check_only

from _typeshed import StrPath
from django.core.files.base import File
from django.core.files.images import ImageFile
from django.core.files.storage import Storage
from django.db.models.base import Model
from django.db.models.expressions import Expression
from django.db.models.fields import NOT_PROVIDED, Field, FieldInitKwargs, _ST_contra
from django.db.models.query_utils import DeferredAttribute
from django.db.models.utils import AltersData
from django.utils.functional import _StrOrPromise
from typing_extensions import TypeVar, Unpack, deprecated, override

class FieldFile(File[Any], AltersData):
    instance: Model
    field: FileField
    storage: Storage
    name: str | None
    def __init__(self, instance: Model, field: FileField, name: str | None) -> None: ...
    @override
    def __eq__(self, other: object) -> bool: ...
    @override
    def __hash__(self) -> int: ...
    file: Any
    @property
    def path(self) -> str: ...
    @property
    def url(self) -> str: ...
    @property
    @override
    def size(self) -> int: ...
    @override
    def open(self, mode: str = "rb") -> Self: ...  # type: ignore[override]
    def save(self, name: str, content: File[Any], save: bool = True) -> None: ...
    def delete(self, save: bool = True) -> None: ...
    @property
    @override
    def closed(self) -> bool: ...
    @override
    def __getstate__(self) -> dict[str, Any]: ...
    def __setstate__(self, state: dict[str, Any]) -> None: ...

class FileDescriptor(DeferredAttribute):
    field: FileField
    @override
    def __get__(self, instance: Model | None, cls: type[Model] | None = None) -> FieldFile | FileDescriptor: ...
    def __set__(self, instance: Model, value: Any | None) -> None: ...

_M_contra = TypeVar("_M_contra", bound=Model, contravariant=True)

@type_check_only
class _UploadToCallable(Protocol[_M_contra]):
    def __call__(self, instance: _M_contra, filename: str, /) -> StrPath: ...

# The stored name, as `values()` or an aggregate return it. Attribute access wraps it in `attr_class`.
_GT_File_co = TypeVar("_GT_File_co", covariant=True, default=str)

class FileField(Field[_ST_contra, _GT_File_co]):
    attr_class: type[FieldFile]
    descriptor_class: type[FileDescriptor]
    storage: Storage
    upload_to: StrPath | _UploadToCallable[Any]
    # `FileField()` or `FileField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        upload_to: StrPath | _UploadToCallable[Any] = "",
        storage: Storage | Callable[[], Storage] | None = None,
        *,
        null: Literal[False] = False,
        max_length: int | None = 100,
        db_default: type[NOT_PROVIDED] | Expression | str = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `FileField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: FileField[Any | None, str | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        upload_to: StrPath | _UploadToCallable[Any] = "",
        storage: Storage | Callable[[], Storage] | None = None,
        *,
        null: Literal[True],
        max_length: int | None = 100,
        db_default: type[NOT_PROVIDED] | Expression | str = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(FileField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        upload_to: StrPath | _UploadToCallable[Any] = "",
        storage: Storage | Callable[[], Storage] | None = None,
        *,
        null: Literal[True],
        max_length: int | None = 100,
        db_default: type[NOT_PROVIDED] | Expression | str = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `FileField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        upload_to: StrPath | _UploadToCallable[Any] = "",
        storage: Storage | Callable[[], Storage] | None = None,
        *,
        null: bool,
        max_length: int | None = 100,
        db_default: type[NOT_PROVIDED] | Expression | str = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # class access
    @overload
    @type_check_only
    @override
    def __get__(self, instance: None, owner: Any) -> FileDescriptor: ...
    # Model instance access: a NULL column reads as `FieldFile(name=None)`, so `null=True` adds no `| None`.
    @overload
    @type_check_only
    @override
    def __get__(self, instance: Model, owner: Any) -> FieldFile: ...
    # non-Model instances
    @overload
    @type_check_only
    @override
    def __get__(self, instance: Any, owner: Any) -> Self: ...
    @override
    def contribute_to_class(self, cls: type[Model], name: str, **kwargs: Any) -> None: ...  # type: ignore[override]
    def generate_filename(self, instance: Model, filename: StrPath) -> str: ...
    @override
    def save_form_data(self, instance: Model, data: File[Any] | str | bool | None) -> None: ...

class ImageFileDescriptor(FileDescriptor):
    field: ImageField
    @override
    def __set__(self, instance: Model, value: str | None) -> None: ...

class ImageFieldFile(ImageFile, FieldFile):
    field: ImageField
    @override
    def delete(self, save: bool = True) -> None: ...

class ImageField(FileField[_ST_contra, _GT_File_co]):
    attr_class: type[ImageFieldFile]
    descriptor_class: type[ImageFileDescriptor]
    # `ImageField()` or `ImageField(null=False)`: keeps the type var defaults.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        width_field: str | None = None,
        height_field: str | None = None,
        *,
        upload_to: StrPath | _UploadToCallable[Any] = "",
        storage: Storage | Callable[[], Storage] | None = None,
        null: Literal[False] = False,
        max_length: int | None = 100,
        db_default: type[NOT_PROVIDED] | Expression | str = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `ImageField(null=True)`: the `self` annotation gives the nullable type.
    @overload
    def __init__(
        self: ImageField[Any | None, str | None],
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        width_field: str | None = None,
        height_field: str | None = None,
        *,
        upload_to: StrPath | _UploadToCallable[Any] = "",
        storage: Storage | Callable[[], Storage] | None = None,
        null: Literal[True],
        max_length: int | None = 100,
        db_default: type[NOT_PROVIDED] | Expression | str = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `Sub(null=True)` for `class Sub(ImageField): ...`: its bound types can't match the overload above.
    @overload
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        width_field: str | None = None,
        height_field: str | None = None,
        *,
        upload_to: StrPath | _UploadToCallable[Any] = "",
        storage: Storage | Callable[[], Storage] | None = None,
        null: Literal[True],
        max_length: int | None = 100,
        db_default: type[NOT_PROVIDED] | Expression | str = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # `ImageField(null=flag)` with `flag: bool`. Stays last, as `bool` also matches `True`.
    @overload
    @deprecated("`null` must be a literal `True` or `False` for the field type to be inferred")
    def __init__(
        self,
        verbose_name: _StrOrPromise | None = None,
        name: str | None = None,
        width_field: str | None = None,
        height_field: str | None = None,
        *,
        upload_to: StrPath | _UploadToCallable[Any] = "",
        storage: Storage | Callable[[], Storage] | None = None,
        null: bool,
        max_length: int | None = 100,
        db_default: type[NOT_PROVIDED] | Expression | str = ...,
        **kwargs: Unpack[FieldInitKwargs],
    ) -> None: ...
    # class access
    @overload
    @type_check_only
    @override
    def __get__(self, instance: None, owner: Any) -> ImageFileDescriptor: ...
    # Model instance access — null=True does NOT add `| None` (see FileField)
    @overload
    @type_check_only
    @override
    def __get__(self, instance: Model, owner: Any) -> ImageFieldFile: ...
    # non-Model instances
    @overload
    @type_check_only
    @override
    def __get__(self, instance: Any, owner: Any) -> Self: ...
    def update_dimension_fields(self, instance: Model, force: bool = False, *args: Any, **kwargs: Any) -> None: ...
