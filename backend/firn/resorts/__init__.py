"""Zoznam stredísk. Nové stredisko: napíš modul s RESORT a pridaj ho sem."""

from . import jasna, kalnica, kubinska, velka_raca
from .base import Resort

RESORTS: dict[str, Resort] = {m.RESORT.id: m.RESORT for m in (jasna, kubinska, velka_raca, kalnica)}
