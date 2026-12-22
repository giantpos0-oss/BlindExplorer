"""
Reads OpenStreetMap opening_hours values, the common forms only, the same way the app does
(app/src/main/java/com/willwalsh/treker/data/Hours.kt). Anything it can't read with certainty is left
out of the map, so BlindExplorer never says a place is open when it might not be.

Understood: 24/7; rules separated by ";" (a later rule replaces earlier ones for its days), or by ","
before a new set of days; days like Mo-Fr, Sa,Su; times like 08:00-17:00, several separated by ",",
past midnight like 22:00-02:00; "off" or "closed"; days with no time (open all day). Public holiday
rules (PH, SH) are skipped. Months, dates, week numbers, sunrise, comments and open ends are not.
"""
import re

DAYS = ["Mo", "Tu", "We", "Th", "Fr", "Sa", "Su"]
_DAY = r"(?:Mo|Tu|We|Th|Fr|Sa|Su|PH|SH)"
_DAYS_RE = re.compile(rf"^({_DAY}(?:\s*-\s*{_DAY})?(?:\s*,\s*{_DAY}(?:\s*-\s*{_DAY})?)*)(?:\s+|$|(?=\d))(.*)$")
_EXCEPTION_RE = re.compile(r"^(?:(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\b[^;]*|(?:Mo|Tu|We|Th|Fr|Sa|Su)\[[\d,\-]+\])\s+(?:off|closed)$", re.I)
_TIME_RE = re.compile(r"^(\d{1,2}):(\d{2})\s*-\s*(\d{1,2}):(\d{2})$")


def _days(spec):
    """The weekdays (0 = Monday) in a day list, and whether it named holidays."""
    out, holiday = [], False
    for part in spec.replace(" ", "").split(","):
        if "-" in part:
            a, b = part.split("-")
            if a not in DAYS or b not in DAYS:
                return None, True
            i, j = DAYS.index(a), DAYS.index(b)
            k = i
            while True:
                out.append(k)
                if k == j:
                    break
                k = (k + 1) % 7
        elif part in DAYS:
            out.append(DAYS.index(part))
        else:
            holiday = True
    return out, holiday


def _times(spec):
    spec = spec.strip().lower()
    if spec in ("off", "closed"):
        return []
    if spec in ("", "open"):
        return [(0, 1440)]
    out = []
    for t in spec.split(","):
        m = _TIME_RE.match(t.strip())
        if not m:
            return None
        h1, m1, h2, m2 = map(int, m.groups())
        if h1 > 24 or h2 > 48 or m1 > 59 or m2 > 59:
            return None
        s, e = h1 * 60 + m1, h2 * 60 + m2
        if s >= 1440:
            return None
        if e <= s:
            e += 1440  # past midnight
        if e - s > 1440:
            return None
        out.append((s, e))
    return out


def parse(value):
    """A week: 7 lists of (start, end) minutes from midnight (end past 1440 runs into the next day), or None."""
    if not value:
        return None
    v = value.strip().replace("–", "-").replace("—", "-").replace("\u00a0", " ")
    v = re.sub(r"\s+", " ", v)
    if v in ("24/7", "Mo-Su 00:00-24:00", "00:00-24:00"):
        return [[(0, 1440)] for _ in range(7)]
    if "||" in v or '"' in v or "+" in v:
        return None
    week = [[] for _ in range(7)]
    seen = False
    rules = []
    for rule in v.split(";"):
        # "Mo-Fr 08:00-12:00, Sa 09:00-12:00": a comma before new days starts another rule.
        rules += re.split(rf"(?:(?<=\d)|(?<=off)|(?<=closed)),\s*(?={_DAY}\b)", rule)
    for rule in rules:
        rule = rule.strip()
        if not rule:
            continue
        # Exceptions on particular dates or weeks of the month ("Jan 1 off", "We[3] off") are skipped,
        # like public holidays: the normal week is still right.
        if _EXCEPTION_RE.match(rule):
            continue
        m = _DAYS_RE.match(rule)
        if m:
            days, holiday = _days(m.group(1))
            if days is None:
                return None
            rest = m.group(2)
            if not days:
                if holiday:
                    continue  # holidays only: not part of a normal week
                return None
        else:
            if re.match(r"^\d{1,2}:\d{2}", rule) or rule.lower() in ("off", "closed"):
                days, rest = list(range(7)), rule
            else:
                return None  # months, dates, weeks, sunrise and the like
        times = _times(rest)
        if times is None:
            return None
        for d in days:
            week[d] = list(times)
        seen = True
    if not seen or not any(week):
        return None
    return week


def valid(value):
    return parse(value) is not None


if __name__ == "__main__":
    tests = {
        "24/7": True, "Mo-Fr 08:00-17:00; Sa 09:00-12:00": True, "Mo-Fr 08:00-17:00, Sa 09:00-12:00": True,
        "Mo-Su 11:30-22:00": True, "Sa,Su 09:00-18:00": True, "Mo-Th 11:00-22:00; Fr,Sa 11:00-23:00; Su off": True,
        "Mo-Fr 07:00-12:00,13:00-17:00": True, "Fr-Sa 22:00-02:00": True, "Mo-Fr 09:00-17:00; PH off": True,
        "Jan-Mar Mo-Fr 09:00-17:00": False, "Mo-Fr 09:00+": False, "sunrise-sunset": False, "": False,
        "Mo-Fr 09:00-17:00 \"call ahead\"": False, "08:00-20:00": True, "Mo-Sa": True, "Mo[1] 10:00-12:00": False, "Mo-Su 09:00-21:00; Jan 1 off": True, "Mo-Su 10:00-19:00; We[2,3] off": True,
        "Mo-Fr 09:00-17:00; Sa-Su closed; Aug 12-17 off; Dec 29-Jan 4 off": True, "Jan-Mar Mo 08:00-10:00": False,
    }
    bad = [(k, e) for k, e in tests.items() if valid(k) != e]
    print("ok" if not bad else f"FAILED {bad}")
    assert parse("Mo-Fr 08:00-21:00; Sa,Su 09:00-18:00")[5] == [(540, 1080)]
    assert parse("Mo-Fr 08:00-17:00, Sa 09:00-12:00")[5] == [(540, 720)]
    print(parse("Fr-Sa 22:00-02:00"))
