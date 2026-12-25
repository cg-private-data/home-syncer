from collections.abc import Iterator
from pathlib import Path

from fastapi import Request
from sqlalchemy.orm import Session


def get_db(request: Request) -> Iterator[Session]:
    session = request.app.state.SessionLocal()
    try:
        yield session
    finally:
        session.close()


def get_data_dir(request: Request) -> Path:
    return request.app.state.data_dir
