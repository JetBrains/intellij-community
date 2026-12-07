import datetime as dt
from typing import Any, ClassVar, Self

from django.contrib.sessions.backends.base import SessionBase
from django.db import models
from django.utils.functional import _StrOrPromise
from typing_extensions import TypeVar

_T = TypeVar("_T", bound=AbstractBaseSession)

class BaseSessionManager(models.Manager[_T]):
    def encode(self, session_dict: dict[str, Any]) -> str: ...
    def save(self, session_key: str, session_dict: dict[str, Any], expire_date: dt.datetime) -> _T: ...

class AbstractBaseSession(models.Model):
    session_key: models.CharField[str | int, str]
    session_data: models.TextField[str, str]
    expire_date: models.DateTimeField[str | dt.datetime | dt.date, dt.datetime]
    objects: ClassVar[BaseSessionManager[Self]]

    class Meta:
        abstract: ClassVar[bool]
        verbose_name: ClassVar[_StrOrPromise]
        verbose_name_plural: ClassVar[_StrOrPromise]

    @classmethod
    def get_session_store_class(cls) -> type[SessionBase] | None: ...
    def get_decoded(self) -> dict[str, Any]: ...
