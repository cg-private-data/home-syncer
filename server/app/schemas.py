from typing import Literal

from pydantic import BaseModel, Field, StrictBool, field_validator

HASH_PATTERN = r"^[0-9a-f]{64}$"
MAX_CHUNK_SIZE = 8 * 1024 * 1024
DEFAULT_CHUNK_SIZE = 1024 * 1024


class RegisterRequest(BaseModel):
    name: str = Field(default="Android device", min_length=1, max_length=200)

    @field_validator("name")
    @classmethod
    def strip_name(cls, value: str) -> str:
        value = value.strip()
        if not value:
            raise ValueError("name is required")
        return value


class CheckRequest(BaseModel):
    device_id: int
    hash: str = Field(pattern=HASH_PATTERN)


class UploadInitRequest(BaseModel):
    device_id: int
    hash: str = Field(pattern=HASH_PATTERN)
    original_path: str = Field(min_length=1, max_length=4096)
    size: int = Field(ge=0)
    mime_type: str | None = Field(default=None, max_length=255)
    chunk_size: int = Field(
        default=DEFAULT_CHUNK_SIZE, ge=1, le=MAX_CHUNK_SIZE
    )

    @field_validator("original_path")
    @classmethod
    def check_path(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("original_path is required")
        return value


class SyncRulesUpdate(BaseModel):
    photo: StrictBool | None = None
    video: StrictBool | None = None
    audio: StrictBool | None = None


class CommandCreate(BaseModel):
    type: Literal["rescan", "pause", "resume", "unhide", "forget"]


class RemoteActionCreate(BaseModel):
    type: Literal["open_url", "launch_app", "share_text", "compose_message", "open_file"]
    payload: dict[str, object]


class RemoteActionStatusUpdate(BaseModel):
    status: Literal["blocked", "handed_off", "declined", "failed"]
    detail: str | None = Field(default=None, max_length=200)


class CheckinRequest(BaseModel):
    hidden_icon: StrictBool | None = None
    paused: StrictBool | None = None
