"""Android bridge: run the vendored evaconnect client and return redacted telemetry."""
from __future__ import annotations
import json
from evaconnect.auth import TokenStore
from evaconnect.client import EvoluteClient
import re


from telemetry_redaction import (
    redact_api_value as _redact_api_value,
    redact_error_message as _redact_error_text,
)


def _redact_error_message(exc):
    return _redact_error_text(exc)

