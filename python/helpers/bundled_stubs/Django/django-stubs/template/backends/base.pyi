from collections.abc import Iterator, Mapping
from typing import Any, Protocol, type_check_only

from _typeshed import StrPath
from django.core.checks.messages import CheckMessage
from django.http.request import HttpRequest
from django.utils.functional import cached_property

class BaseEngine:
    name: str
    dirs: list[StrPath]
    app_dirs: bool
    def __init__(self, params: Mapping[str, Any]) -> None: ...
    def check(self, **kwargs: Any) -> list[CheckMessage]: ...
    @property
    def app_dirname(self) -> str: ...
    def from_string(self, template_code: str) -> _EngineTemplate: ...
    def get_template(self, template_name: str) -> _EngineTemplate: ...
    @cached_property
    def template_dirs(self) -> tuple[StrPath, ...]: ...
    def iter_template_filenames(self, template_name: str) -> Iterator[str]: ...

@type_check_only
class _EngineTemplate(Protocol):
    def render(
        self,
        context: dict[str, Any] | None = ...,
        request: HttpRequest | None = ...,
    ) -> str: ...
