"""Spustenie: python -m firn"""

import os

import uvicorn

from .api import create_app


def main() -> None:
    # Predvolene iba tento počítač. V Dockeri sa FIRN_HOST mení, port však ostáva na 127.0.0.1 hostiteľa.
    host = os.environ.get("FIRN_HOST", "127.0.0.1")
    uvicorn.run(create_app(), host=host, port=int(os.environ.get("FIRN_PORT", "8000")))


if __name__ == "__main__":
    main()
