#!/usr/bin/env python3
"""
Room 마이그레이션 62→63 검증 하네스 (Android 없이 실제 SQLite로 실행).

대상: **주인의 색** — `character_color_overrides` · `novel_color_overrides` · `event_color_overrides`
(2026.12.05 사용자 요청, 설계 docs/color_owner_override_design_2026-12.md 3장).

가장 값어치가 큰 검사: **마이그레이션이 만드는 표가 Room이 내보낸 v63 스키마와 글자까지 같은가.**
다르면 앱을 열 때 Room 스키마 검증이 실패해 앱이 뜨지 않는다. 마이그레이션은 표 셋을 한 반복문으로
만들므로, 이 하네스는 소스의 문장 틀과 (표, 주인 열, 부모 표) 목록을 읽어 문장을 펼친 뒤 대조한다.

함께 보는 것:
 - 기존 표를 건드리지 않는다(DROP·ALTER·UPDATE 없음).
 - 주인을 지우면 짝이 함께 사라진다(주인 FK CASCADE) — 휴지통을 거치지 않는 삭제가 고아 짝을 남기지 않는다.
 - 필드를 지우면 짝이 함께 사라진다(필드 FK CASCADE).
 - (주인, 필드, 칸, 말 키)가 유일하다.
 - v62 스키마는 커밋된 스키마 JSON에서 세운다.
"""
import glob
import json
import os
import re
import sqlite3
import sys

REPO = os.environ.get("REPO") or os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APPDB = f"{REPO}/app/src/main/java/com/novelcharacter/app/data/database/AppDatabase.kt"
SCHEMAS = f"{REPO}/app/schemas/com.novelcharacter.app.data.database.AppDatabase"

EXPECTED = {
    "character_color_overrides": ("characterId", "characters"),
    "novel_color_overrides": ("novelId", "novels"),
    "event_color_overrides": ("eventId", "timeline_events"),
}

FAILS = []
CHECKS = 0


def check(cond, msg):
    global CHECKS
    CHECKS += 1
    if not cond:
        FAILS.append(msg)
        print(f"  ✗ {msg}")
    else:
        print(f"  ✓ {msg}")


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def schema(version):
    path = f"{SCHEMAS}/{version}.json"
    if not os.path.exists(path):
        found = glob.glob(f"{REPO}/app/schemas/*/{version}.json")
        if not found:
            return None
        path = found[0]
    return json.load(open(path, encoding="utf-8"))["database"]


def migration_block(src, name):
    start = src.index(f"private val {name} = object : Migration(")
    nxt = src.find("private val MIGRATION", start + 10)
    end = nxt if nxt != -1 else src.index("val ALL_MIGRATIONS", start)
    return src[start:end]


def expand_statements(block):
    """반복문 목록과 execSQL 틀을 읽어, 표마다 실제로 실행될 문장을 펼친다."""
    triples = re.findall(r'Triple\("([a-z_]+)",\s*"(\w+)",\s*"([a-z_]+)"\)', block)
    templates = []
    for m in re.finditer(r"execSQL\((.*?)\)\s*\n", block, re.S):
        pieces = re.findall(r'"((?:[^"\\]|\\.)*)"', m.group(1))
        templates.append("".join(pieces))
    out = {}
    for table, owner, parent in triples:
        stmts = []
        for t in templates:
            s = t.replace("${table}", table).replace("${owner}", owner)
            s = s.replace("$table", table).replace("$owner", owner).replace("$parent", parent)
            stmts.append(s)
        out[table] = (owner, parent, stmts)
    return out


def main():
    src = read(APPDB)
    print("=" * 70)
    print("Room 마이그레이션 62→63 검증 — 주인의 색(표 셋)")
    print("=" * 70)

    print("\n[1] 등록 확인")
    m = re.search(r"version\s*=\s*(\d+)", src)
    check(m is not None and int(m.group(1)) >= 63, "@Database(version)이 63 이상이다")
    check(re.search(r"ALL_MIGRATIONS\b[^=]*=\s*arrayOf\([^)]*?MIGRATION_62_63\b", src, re.S) is not None
          and "addMigrations(*ALL_MIGRATIONS)" in src,
          "MIGRATION_62_63이 등록 목록(ALL_MIGRATIONS)에 있고 그 목록이 그대로 Room에 넘어간다")
    for cls in ("CharacterColorOverride", "NovelColorOverride", "EventColorOverride"):
        check(re.search(rf"\b{cls}::class", src) is not None, f"{cls}가 entities에 있다")

    print("\n[2] 마이그레이션 문장 = Room v63 스키마")
    block = migration_block(src, "MIGRATION_62_63")
    upper = block.upper()
    check("DROP TABLE" not in upper and "ALTER TABLE" not in upper and "UPDATE `" not in upper,
          "기존 표를 지우거나 고치지 않는다 — 새 표만 만든다")
    expanded = expand_statements(block)
    check(set(expanded) == set(EXPECTED), f"표 셋을 만든다 (실제: {sorted(expanded)})")
    v63 = schema(63)
    check(v63 is not None, "커밋된 v63 스키마 JSON이 있다")
    if v63 is None:
        sys.exit(1)
    ents = {e["tableName"]: e for e in v63["entities"]}
    for table, (owner, parent) in EXPECTED.items():
        if table not in expanded or table not in ents:
            check(False, f"{table}: 마이그레이션과 스키마 양쪽에 있다")
            continue
        got_owner, got_parent, stmts = expanded[table]
        check((got_owner, got_parent) == (owner, parent), f"{table}: 주인 열·부모 표가 {owner}→{parent}다")
        ent = ents[table]
        want = [ent["createSql"].replace("${TABLE_NAME}", table)]
        want += [i["createSql"].replace("${TABLE_NAME}", table) for i in ent.get("indices", [])]
        check(sorted(stmts) == sorted(want), f"{table}: 표·색인 문장이 Room 스키마와 글자까지 같다")
        if sorted(stmts) != sorted(want):
            for s in sorted(set(stmts) ^ set(want)):
                print(f"      차이: {s}")

    print("\n[3] v62 스키마를 세우고 마이그레이션을 돌린다")
    v62 = schema(62)
    check(v62 is not None, "커밋된 v62 스키마 JSON이 있다")
    if v62 is None:
        sys.exit(1)
    con = sqlite3.connect(":memory:")
    con.execute("PRAGMA foreign_keys = ON")
    for ent in v62["entities"]:
        con.execute(ent["createSql"].replace("${TABLE_NAME}", ent["tableName"]))
        for idx in ent.get("indices", []):
            con.execute(idx["createSql"].replace("${TABLE_NAME}", ent["tableName"]))
    before = {r[0] for r in con.execute("SELECT name FROM sqlite_master")}
    ran = True
    for table, (_, _, stmts) in expanded.items():
        for s in stmts:
            try:
                con.execute(s)
            except Exception as e:  # noqa: BLE001
                ran = False
                print(f"    실행 실패: {s[:70]} → {e}")
    check(ran, "펼친 문장이 v62 위에서 실제로 실행된다")
    after = {r[0] for r in con.execute("SELECT name FROM sqlite_master")}
    check(before <= after, "v62에 있던 표·색인이 하나도 사라지지 않는다")

    print("\n[4] 주인·필드 CASCADE와 유일성")

    def insert_min(table, **values):
        cols = {r[1]: r for r in con.execute(f"PRAGMA table_info(`{table}`)")}
        row = {}
        for name, info in cols.items():
            if name in values:
                row[name] = values[name]
            elif info[5]:  # PK
                continue
            elif info[3]:  # NOT NULL
                row[name] = 0 if "INT" in info[2].upper() else ""
        names = ", ".join(f"`{n}`" for n in row)
        marks = ", ".join("?" for _ in row)
        con.execute(f"INSERT INTO `{table}` ({names}) VALUES ({marks})", list(row.values()))

    insert_min("universes", id=1, name="U", code="U1")
    insert_min("field_definitions", id=10, universeId=1, key="hair", name="머리색", type="COLOR")
    insert_min("novels", id=2, universeId=1, title="N", code="N1")
    insert_min("characters", id=3, novelId=2, name="C", code="C1")
    insert_min("timeline_events", id=4, description="E", code="E1")
    owners = {"character_color_overrides": 3, "novel_color_overrides": 2, "event_color_overrides": 4}
    for table, (owner, _) in EXPECTED.items():
        con.execute(
            f"INSERT INTO `{table}` (`{owner}`, fieldDefinitionId, slot, wordKey, word, colorCode, updatedAt)"
            " VALUES (?, 10, '', '금발', '금발', '#F4E3A1', 1), (?, 10, '머리', '금발', '금발', '#B8322A', 1)",
            (owners[table], owners[table]))
        dup_blocked = False
        try:
            con.execute(
                f"INSERT INTO `{table}` (`{owner}`, fieldDefinitionId, slot, wordKey, word, colorCode, updatedAt)"
                " VALUES (?, 10, '', '금발', '금발', '#000000', 1)", (owners[table],))
        except sqlite3.IntegrityError:
            dup_blocked = True
        check(dup_blocked, f"{table}: 같은 (주인, 필드, 칸, 말 키)는 둘이 될 수 없다")
        con.execute(
            f"INSERT INTO `{table}` (`{owner}`, fieldDefinitionId, slot, wordKey, word, colorCode, updatedAt)"
            " VALUES (?, 10, '', 'gold', 'gold', '#000000', 1)", (owners[table],))
        check(con.execute(f"SELECT COUNT(*) FROM `{table}`").fetchone()[0] == 3,
              f"{table}: 칸이 다르거나 말 키가 다르면 따로 든다")

    con.execute("DELETE FROM characters WHERE id = 3")
    con.execute("DELETE FROM novels WHERE id = 2")
    con.execute("DELETE FROM timeline_events WHERE id = 4")
    for table in EXPECTED:
        check(con.execute(f"SELECT COUNT(*) FROM `{table}`").fetchone()[0] == 0,
              f"{table}: 주인을 지우면 짝도 사라진다(고아 짝 없음)")

    insert_min("characters", id=5, novelId=None, name="C2", code="C2")
    con.execute(
        "INSERT INTO character_color_overrides (characterId, fieldDefinitionId, slot, wordKey, word, colorCode, updatedAt)"
        " VALUES (5, 10, '', '금발', '금발', '#F4E3A1', 1)")
    con.execute("DELETE FROM field_definitions WHERE id = 10")
    check(con.execute("SELECT COUNT(*) FROM character_color_overrides").fetchone()[0] == 0,
          "필드를 지우면 그 필드의 짝도 사라진다")

    print("\n" + "=" * 70)
    if FAILS:
        print(f"실패 {len(FAILS)}건 / 검사 {CHECKS}건")
        for f in FAILS:
            print(f"  - {f}")
        sys.exit(1)
    print(f"통과 — 검사 {CHECKS}건")


if __name__ == "__main__":
    main()
