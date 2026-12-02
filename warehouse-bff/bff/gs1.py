from __future__ import annotations

from calendar import monthrange
from dataclasses import dataclass
from datetime import date

GS = "\u001D"


@dataclass(frozen=True)
class ParsedBarcode:
    raw: str
    is_gs1: bool
    gtin: str | None = None
    serial_or_cis: str | None = None
    batch_number: str | None = None
    expiry_date_iso: str | None = None

    @property
    def lookup_candidates(self) -> list[str]:
        candidates: list[str] = []

        def add(v: str) -> None:
            if v and v not in candidates:
                candidates.append(v)

        if self.gtin:
            add(self.gtin)
            if len(self.gtin) == 14 and self.gtin.startswith("0"):
                add(self.gtin[1:])
            if len(self.gtin) == 14 and self.gtin.startswith("00"):
                add(self.gtin[2:])
        add(self.raw)
        if self.raw.isdigit():
            if len(self.raw) == 12:
                add("0" + self.raw)
                add("00" + self.raw)
            elif len(self.raw) == 13:
                if self.raw.startswith("0"):
                    add(self.raw[1:])
                add("0" + self.raw)
            elif len(self.raw) == 14:
                if self.raw.startswith("0"):
                    add(self.raw[1:])
                if self.raw.startswith("00"):
                    add(self.raw[2:])
        return candidates


def parse_gs1(raw_input: str) -> ParsedBarcode:
    trimmed = raw_input.strip()
    if not trimmed:
        return ParsedBarcode(raw="", is_gs1=False)

    without_aim = trimmed
    if trimmed.startswith(("]d2", "]C1", "]Q3")):
        without_aim = trimmed[3:]
    without_aim = without_aim.lstrip(GS)

    had_aim_or_gs = (without_aim != trimmed) or (GS in trimmed)
    looks_gs1 = had_aim_or_gs or (
        len(without_aim) >= 18 and without_aim.startswith("01") and without_aim[2:16].isdigit()
    )
    if not looks_gs1:
        return ParsedBarcode(raw=trimmed, is_gs1=False)

    idx = 0
    gtin = None
    expiry = None
    batch = None
    serial = None

    while idx < len(without_aim):
        if without_aim[idx] == GS:
            idx += 1
            continue
        if idx + 2 > len(without_aim):
            break
        ai = without_aim[idx : idx + 2]
        if ai == "01" and idx + 16 <= len(without_aim):
            gtin = without_aim[idx + 2 : idx + 16]
            idx += 16
        elif ai == "17" and idx + 8 <= len(without_aim):
            yymmdd = without_aim[idx + 2 : idx + 8]
            if yymmdd.isdigit():
                year, month, day = 2000 + int(yymmdd[:2]), int(yymmdd[2:4]), int(yymmdd[4:])
                try:
                    expiry = date(year, month, day or monthrange(year, month)[1]).isoformat()
                except ValueError:
                    expiry = None
            idx += 8
        elif ai == "10":
            end = without_aim.find(GS, idx + 2)
            end = len(without_aim) if end < 0 else end
            batch = without_aim[idx + 2 : end]
            idx = end + 1
        elif ai == "21":
            end = without_aim.find(GS, idx + 2)
            end = len(without_aim) if end < 0 else end
            serial = without_aim[idx + 2 : end]
            idx = end + 1
        else:
            next_gs = without_aim.find(GS, idx + 2)
            if next_gs < 0:
                break
            idx = next_gs + 1

    return ParsedBarcode(
        raw=trimmed,
        is_gs1=gtin is not None,
        gtin=gtin,
        serial_or_cis=serial,
        batch_number=batch,
        expiry_date_iso=expiry,
    )
