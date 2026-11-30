#!/usr/bin/env python3
"""
Room 마이그레이션 60→61 검증 하네스 (Android 없이 실제 SQLite로 실행).

대상: **양방향 관계 호칭** — `character_relationships.labelFrom1` · `labelFrom2`
(2026.11.29 사용자 요청. 사촌 사이에서 한쪽은 `외사촌`, 다른 쪽은 `고종사촌`이라 부르는 그 둘).

**이 판에서 값어치가 가장 큰 검사는 "두 칸이 정말 nullable인가"다.** 엔티티가
`String? = null`로 선언했는데 SQL에 `NOT NULL`이나 `DEFAULT ''`가 붙으면 Room은 시작할 때
기대 스키마와 어긋났다고 보고 **앱이 뜨지 않는다** — 사용자 쪽에 되돌릴 길이 없다.
nullable이어야 하는 더 깊은 이유는 R-2다: 이 엔티티는 Gson 스냅샷(휴지통·월드패키지)에
그대로 실리고, 옛 스냅샷에 이 키가 없어 non-null 선언이면 null이 주입된다.

함께 보는 것:
 - **표를 재작성하지 않는가.** 재작성하면 유니크 인덱스 둘(`code` · 쌍+유형)과 FK 셋을 다시
   세워야 하고, 그 하나를 빠뜨리면 왕복 정체성이 통째로 무너진다.
 - **인덱스가 그대로 남는가.** ADD COLUMN은 재작성이 아니므로 남아야 한다 — 남는다는 것을
   말로 적는 대신 실제로 세워 보고 센다.
 - **값 둘이 서로 독립인가.** 한쪽만 적은 행이 허용돼야 한다(한쪽만 부르는 호칭이 있다).
 - **기존 행이 살아남고 새 칸이 NULL인가.** NULL이 곧 *호칭이 없다*는 뜻이고, 그래서 이
   마이그레이션에는 백필이 **없다** — 백필을 넣으면 적지 않은 호칭을 앱이 지어내는 것이 된다.
 - **v60 스키마는 커밋된 스키마 JSON에서 세운다.** 손으로 적으면 이 하네스가 검증하려는
   그 표와 다른 표를 검증하게 된다(형제 하네스들이 옛 마이그레이션 문장에서 세우는 것과
   같은 목적이고, 여기서는 JSON이 그 시점의 정본이다).
"""
import glob
import json
import os
import re
import sqlite3

REPO = os.environ.get("REPO") or os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APPDB = f"{REPO}/app/src/main/java/com/novelcharacter/app/data/database/AppDatabase.kt"
MODEL = f"{REPO}/app/src/main/java/com/novelcharacter/app/data/model/CharacterRelationship.kt"
SCHEMAS = f"{REPO}/app/schemas/com.novelcharacter.app.data.database.AppDatabase"

TABLE = "character_relationships"
V60_COLUMNS = {
    "id", "characterId1", "characterId2", "relationshipType", "description",
    "intensity", "isBidirectional", "displayOrder", "code", "createdAt", "factionId",
}
NEW_COLUMNS = {"labelFrom1", "labelFrom2"}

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
    """`private val <name> = object : Migration(` 블록의 execSQL 인자를 적힌 순서대로 뽑는다."""
    start = src.index(f"private val {name} = object : Migration(")
    nxt = src.find("private val MIGRATION", start + 10)
    end = nxt if nxt != -1 else src.index("val ALL_MIGRATIONS", start)
    block = src[start:end]
    out = []
    for m in re.finditer(r'execSQL\(\s*(?:"""(.*?)"""|"([^"\n]+)")', block, re.S):
        out.append((m.group(1) or m.group(2)).strip())
    return out


def v60_entity(table):
    """커밋된 v60 스키마 JSON에서 그 표의 createSql과 인덱스를 꺼낸다."""
    path = f"{SCHEMAS}/60.json"
    if not os.path.exists(path):
        # 스키마 디렉터리 이름이 바뀌었을 때도 멈추지 않는다 — 가장 높은 60.json을 찾는다.
        found = glob.glob(f"{REPO}/app/schemas/*/60.json")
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
    print("Room 마이그레이션 60→61 검증 — 양방향 관계 호칭(labelFrom1 · labelFrom2)")
    print("=" * 70)

    print("\n[1] 등록 확인")
    check(db_version_at_least(src, 61), "@Database(version)이 61 이상이다")
    check(re.search(r"ALL_MIGRATIONS\b[^=]*=\s*arrayOf\([^)]*?MIGRATION_60_61\b", src, re.S) is not None
          and "addMigrations(*ALL_MIGRATIONS)" in src,
          "MIGRATION_60_61이 등록 목록(ALL_MIGRATIONS)에 있고 그 목록이 그대로 Room에 넘어간다")
    check(re.search(r"val labelFrom1:\s*String\?\s*=\s*null", model_src) is not None,
          "엔티티가 labelFrom1을 **nullable**로, 기본값 null로 선언한다 (R-2 — Gson 스냅샷)")
    check(re.search(r"val labelFrom2:\s*String\?\s*=\s*null", model_src) is not None,
          "엔티티가 labelFrom2도 같은 모양으로 선언한다")

    print("\n[2] 마이그레이션 문장 자체")
    stmts = extract_migration_sql(src, "MIGRATION_60_61")
    joined = " ".join(stmts).upper()
    check(len(stmts) == 2, f"문장이 둘이다 — 칸 둘을 더하는 것이 전부다 (실제 {len(stmts)}문)")
    for col in ("LABELFROM1", "LABELFROM2"):
        check(f"ALTER TABLE `CHARACTER_RELATIONSHIPS` ADD COLUMN `{col}` TEXT" in joined,
              f"{col.lower()}을 nullable TEXT로 더한다")
    check("NOT NULL" not in joined,
          "NOT NULL을 걸지 않는다 — 엔티티가 nullable이라 걸면 Room이 시작 시 거부한다")
    check("DEFAULT" not in joined,
          "DEFAULT를 주지 않는다 — 빈 글자를 기본값으로 박으면 엔티티의 기대 스키마와 어긋난다")
    check("DROP TABLE" not in joined and "CREATE TABLE" not in joined,
          "표를 재작성하지 않는 순수 추가다 (재작성하면 유니크 인덱스 둘과 FK 셋을 다시 세워야 한다)")
    check("UPDATE" not in joined,
          "백필이 **없다** — NULL이 곧 '호칭이 없다'이고, 채우면 앱이 적지 않은 호칭을 지어낸다")
    check("INDEX" not in joined,
          "인덱스를 만들지 않는다 — 이 두 칸은 자연키도 참조도 아니다")

    print("\n[3] v60 스키마를 실제로 세우고 마이그레이션을 돌린다")
    ent = v60_entity(TABLE)
    check(ent is not None, "커밋된 v60 스키마 JSON에서 character_relationships를 찾았다")
    if ent is None:
        print("  (v60 스키마를 못 찾아 이후 검사를 세울 수 없다)")
        raise SystemExit(1)
    v60_cols = {f["columnName"] for f in ent["fields"]}
    check(v60_cols == V60_COLUMNS,
          f"v60 컬럼이 이 하네스가 아는 그 집합이다 (실제: {sorted(v60_cols)})")

    con = sqlite3.connect(":memory:")
    # FK 대상 표 — v60 createSql이 characters·factions를 가리킨다. 이름과 id만 있으면 족하다.
    con.execute("CREATE TABLE `characters` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL)")
    con.execute("CREATE TABLE `factions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL)")
    con.execute(ent["createSql"].replace("${TABLE_NAME}", TABLE))
    for idx in ent.get("indices", []):
        con.execute(idx["createSql"].replace("${TABLE_NAME}", TABLE))
    con.execute("INSERT INTO characters(id, name) VALUES (1, '가온'), (2, '세린')")
    con.execute(
        f"INSERT INTO {TABLE}"
        "(id, characterId1, characterId2, relationshipType, description, intensity,"
        " isBidirectional, displayOrder, code, createdAt, factionId)"
        " VALUES (1, 1, 2, '사촌', '설명', 5, 1, 0, 'CODE1', 100, NULL),"
        "        (2, 2, 1, '친구', '', 7, 0, 1, 'CODE2', 200, NULL)")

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
    check(set(cols) == V60_COLUMNS | NEW_COLUMNS,
          f"컬럼이 v60 + 호칭 둘이다 (실제: {sorted(cols)})")
    for col in sorted(NEW_COLUMNS):
        check(cols[col][3] == 0, f"{col}이 **nullable**이다")
        check(cols[col][2].upper() == "TEXT", f"{col}이 TEXT다")
        check(cols[col][4] is None, f"{col}에 기본값이 없다")

    print("\n[5] 기존 행과 인덱스")
    rows = list(con.execute(
        f"SELECT id, relationshipType, description, code, labelFrom1, labelFrom2 FROM {TABLE} ORDER BY id"))
    check(len(rows) == 2 and rows[0][1] == "사촌" and rows[1][1] == "친구",
          "마이그레이션 전에 있던 관계 둘이 그대로다")
    check(all(r[3] is not None for r in rows), "기존 코드가 그대로 남는다 (왕복 정체성)")
    check(all(r[4] is None and r[5] is None for r in rows),
          "새 칸이 NULL이다 — 적지 않은 호칭을 지어내지 않는다")

    after = indices_of(con, TABLE)
    check(before == after, "v60이 세운 인덱스가 하나도 늘지도 줄지도 않는다")
    check(any("code" in n for n in after), "code 유니크 인덱스가 그대로 있다")

    print("\n[6] 두 칸이 서로 독립인가")
    con.execute(f"UPDATE {TABLE} SET labelFrom1 = '외사촌', labelFrom2 = '고종사촌' WHERE id = 1")
    pair = con.execute(f"SELECT labelFrom1, labelFrom2 FROM {TABLE} WHERE id = 1").fetchone()
    check(pair == ("외사촌", "고종사촌"), "양쪽 호칭이 한 행에 각자 담긴다")
    one_side = True
    try:
        con.execute(f"UPDATE {TABLE} SET labelFrom1 = '친구', labelFrom2 = NULL WHERE id = 2")
    except sqlite3.IntegrityError:
        one_side = False
    check(one_side, "한쪽만 적은 행도 허용된다 — 한쪽만 부르는 호칭이 있다")
    same = True
    try:
        con.execute(f"UPDATE {TABLE} SET labelFrom1 = '친구', labelFrom2 = '친구' WHERE id = 1")
    except sqlite3.IntegrityError:
        same = False
    check(same, "양쪽이 같은 호칭이어도 된다 — 서로를 같은 말로 부르는 관계가 흔하다")

    print("\n" + "=" * 70)
    if FAILS:
        print(f"실패 {len(FAILS)}건 / 검사 {CHECKS}건")
        for f in FAILS:
            print(f"  - {f}")
        raise SystemExit(1)
    print(f"통과 — 검사 {CHECKS}건")


if __name__ == "__main__":
    main()
