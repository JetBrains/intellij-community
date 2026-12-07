from typing import Any, ClassVar

from django import forms
from django.contrib.flatpages.models import FlatPage
from django.forms.models import _Fields

class FlatpageForm(forms.ModelForm[FlatPage]):
    url: Any

    class Meta:
        model: ClassVar[type[FlatPage]]
        fields: ClassVar[_Fields]

    def clean_url(self) -> str: ...
