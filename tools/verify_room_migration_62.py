#!/usr/bin/env python3
"""
Room 마이그레이션 61→62 검증 하네스 (Android 없이 실제 SQLite로 실행).

대상: **말에 색 짝짓기** — `field_value_entries.colorCode`
(2026.12.05 사용자 요청. `금발`·`물빛 푸른색` 같은 묘사를 글자 그대로 두고 사용자가 색을 짝지어 둔다).

가장 값어치가 큰 검사는 형제 하네스(61)와 같다 — **새 칸이 정말 nullable인가.** 엔티티가
`String? = null`인데 SQL에 `NOT NULL`·`DEFAULT`가 붙으면 Room이 시작 시 거부해 앱이 뜨지 않는다.
nullable이어야 하는 더 깊은 이유는 R-2다: 이 엔티티는 Gson 스냅샷(휴지통·월드패키지)에 실리고,
옛 스냅샷에는 이 키가 없다.

함께 보는 것:
 - **표를 재작성하지 않는가** — 유니크 인덱스 둘(`code` · 필드+값)이 왕복 정체성이다.
 - **기존 행이 살아남고 새 칸이 NULL인가** — NULL이 곧 *색을 정하지 않았다*이고, 백필은 없다
   (채우면 사용자가 정하지 않은 색을 앱이 지어낸다).
 - **v61 스키마는 커밋된 스키마 JSON에서 세운다.**
"""
import glob
import json
import os
import re
import sqlite3

REPO = os.environ.get("REPO") or os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APPDB = f"{REPO}/app/src/main/java/com/novelcharacter/app/data/database/AppDatabase.kt"
MODEL = f"{REPO}/app/src/main/java/com/novelcharacter/app/data/model/FieldValueEntry.kt"
SCHEMAS = f"{REPO}/app/schemas/com.novelcharacter.app.data.database.AppDatabase"

TABLE = "field_value_entries"
V61_COLUMNS = {
    "id", "fieldDefinitionId", "value", "displayLabel", "aliasesJson", "category", "description",
    "isHidden", "source", "usageCount", "code", "createdAt", "updatedAt",
}
NEW_COLUMNS = {"colorCode"}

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


def db_version_at_least(src, minimum):
    """버전은 '이상'으로 본다 — 못 박으면 다음 스키마 상향이 이 하네스를 상시 실패로 만든다."""
    m = re.search(r"version\s*=\s*(\d+)", src)
    return m is not None and int(m.group(1)) >= minimum


def extract_migration_sql(src, name):
    start = src.index(f"private val {name} = object : Migration(")
    nxt = src.find("private val MIGRATION", start + 10)
    end = nxt if nxt != -1 else src.index("val ALL_MIGRATIONS", start)
    block = src[start:end]
    out = []
    for m in re.finditer(r'execSQL\(\s*(?:"""(.*?)"""|"([^"\n]+)")', block, re.S):
        out.append((m.group(1) or m.group(2)).strip())
    return out


def v61_entity(table):
    path = f"{SCHEMAS}/61.json"
    if not os.path.exists(path):
        found = glob.glob(f"{REPO}/app/schemas/*/61.json")
        if not found:
            return None
        path = found[0]
    data = json.load(open(path, encoding="utf-8"))
    for ent in data["database"]["entities"]:
        if ent["tableName"] == table:
            return ent
    return None


def indices_of(con, table):
    return {r[0] for r in con.execute(
        "SELECT name FROM sqlite_master WHERE type='index' AND tbl_name=?", (table,))}


def main():
    src = read(APPDB)
    model_src = read(MODEL)

    print("=" * 70)
    print("Room 마이그레이션 61→62 검증 — 말에 색 짝짓기(field_value_entries.colorCode)")
    print("=" * 70)

    print("\n[1] 등록 확인")
    check(db_version_at_least(src, 62), "@Database(version)이 62 이상이다")
    check(re.search(r"ALL_MIGRATIONS\b[^=]*=\s*arrayOf\([^)]*?MIGRATION_61_62\b", src, re.S) is not None
          and "addMigrations(*ALL_MIGRATIONS)" in src,
          "MIGRATION_61_62가 등록 목록(ALL_MIGRATIONS)에 있고 그 목록이 그대로 Room에 넘어간다")
    check(re.search(r"val colorCode:\s*String\?\s*=\s*null", model_src) is not None,
          "엔티티가 colorCode를 **nullable**로, 기본값 null로 선언한다 (R-2 — Gson 스냅샷)")

    print("\n[2] 마이그레이션 문장 자체")
    stmts = extract_migration_sql(src, "MIGRATION_61_62")
    joined = " ".join(stmts).upper()
    check(len(stmts) == 1, f"문장이 하나다 — 칸 하나를 더하는 것이 전부다 (실제 {len(stmts)}문)")
    check("ALTER TABLE `FIELD_VALUE_ENTRIES` ADD COLUMN `COLORCODE` TEXT" in joined,
          "colorCode를 nullable TEXT로 더한다")
    check("NOT NULL" not in joined, "NOT NULL을 걸지 않는다 — 엔티티가 nullable이다")
    check("DEFAULT" not in joined, "DEFAULT를 주지 않는다 — 엔티티의 기대 스키마와 어긋난다")
    check("DROP TABLE" not in joined and "CREATE TABLE" not in joined,
          "표를 재작성하지 않는 순수 추가다")
    check("UPDATE" not in joined, "백필이 **없다** — NULL이 곧 '색을 정하지 않았다'이다")
    check("INDEX" not in joined, "인덱스를 만들지 않는다 — 자연키도 참조도 아니다")

    print("\n[3] v61 스키마를 실제로 세우고 마이그레이션을 돌린다")
    ent = v61_entity(TABLE)
    check(ent is not None, "커밋된 v61 스키마 JSON에서 field_value_entries를 찾았다")
    if ent is None:
        raise SystemExit(1)
    v61_cols = {f["columnName"] for f in ent["fields"]}
    check(v61_cols == V61_COLUMNS, f"v61 컬럼이 이 하네스가 아는 그 집합이다 (실제: {sorted(v61_cols)})")

    con = sqlite3.connect(":memory:")
    con.execute("CREATE TABLE `field_definitions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL)")
    con.execute(ent["createSql"].replace("${TABLE_NAME}", TABLE))
    for idx in ent.get("indices", []):
        con.execute(idx["createSql"].replace("${TABLE_NAME}", TABLE))
    con.execute("INSERT INTO field_definitions(id, name) VALUES (1, '머리색')")
    con.execute(
        f"INSERT INTO {TABLE}"
        "(id, fieldDefinitionId, value, displayLabel, aliasesJson, category, description,"
        " isHidden, source, usageCount, code, createdAt, updatedAt)"
        " VALUES (1, 1, '금발', '', '[]', '', '', 0, 'AUTO', 3, 'CODE1', 100, 100),"
        "        (2, 1, '#C0C0C0', '은빛', '[]', '', '', 0, 'MANUAL', 0, 'CODE2', 200, 200)")

    before = indices_of(con, TABLE)
    ran = True
    for s in stmts:
        try:
            con.execute(s)
        except Exception as e:  # noqa: BLE001
            ran = False
            print(f"    실행 실패: {s[:60]} → {e}")
    check(ran, "추출한 마이그레이션 문장이 실제 SQLite에서 실행된다")

    print("\n[4] 스키마가 Room 기대와 일치하는가")
    cols = {r[1]: r for r in con.execute(f"PRAGMA table_info(`{TABLE}`)")}
    check(set(cols) == V61_COLUMNS | NEW_COLUMNS, f"컬럼이 v61 + colorCode다 (실제: {sorted(cols)})")
    check(cols["colorCode"][3] == 0, "colorCode가 **nullable**이다")
    check(cols["colorCode"][2].upper() == "TEXT", "colorCode가 TEXT다")
    check(cols["colorCode"][4] is None, "colorCode에 기본값이 없다")

    print("\n[5] 기존 행과 인덱스")
    rows = list(con.execute(f"SELECT id, value, displayLabel, code, colorCode FROM {TABLE} ORDER BY id"))
    check(len(rows) == 2 and rows[0][1] == "금발" and rows[1][2] == "은빛",
          "마이그레이션 전에 있던 값 둘과 표시명이 그대로다")
    check(all(r[3] is not None for r in rows), "기존 코드가 그대로 남는다 (왕복 정체성)")
    check(all(r[4] is None for r in rows), "새 칸이 NULL이다 — 정하지 않은 색을 지어내지 않는다")
    after = indices_of(con, TABLE)
    check(before == after, "v61이 세운 인덱스가 하나도 늘지도 줄지도 않는다")

    con.execute(f"UPDATE {TABLE} SET colorCode = '#E6C35C' WHERE id = 1")
    check(con.execute(f"SELECT colorCode FROM {TABLE} WHERE id = 1").fetchone() == ("#E6C35C",),
          "새 칸에 색 코드를 적을 수 있다")

    print("\n" + "=" * 70)
    if FAILS:
        print(f"실패 {len(FAILS)}건 / 검사 {CHECKS}건")
        for f in FAILS:
            print(f"  - {f}")
        raise SystemExit(1)
    print(f"통과 — 검사 {CHECKS}건")


if __name__ == "__main__":
    main()
