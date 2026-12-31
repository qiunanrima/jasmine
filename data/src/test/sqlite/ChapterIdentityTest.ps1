# Run offline: powershell -File data/src/test/sqlite/ChapterIdentityTest.ps1
# Requires sqlite3 on PATH. Reads production schema, history merge query and migration.
$ErrorActionPreference = 'Stop'
$sqlRoot = Join-Path $PSScriptRoot '../../main/sqldelight/tachiyomi'
$chaptersSource = Get-Content -Raw (Join-Path $sqlRoot 'data/chapter.sq')
$historySource = Get-Content -Raw (Join-Path $sqlRoot 'data/history.sq')
$migration = Get-Content -Raw (Join-Path $sqlRoot 'migrations/15.sqm')

function ConvertTo-SqliteStatement([string]$source) {
    $source = $source -replace '(?m)^import .*;\s*', ''
    return $source -replace '\b(INTEGER|TEXT|REAL|BLOB) AS [A-Z][a-zA-Z<>?,. ]*?(?= NOT NULL| DEFAULT|,?\r?\n|\);)', '$1'
}

$legacy = Get-Content -Raw (Join-Path $PSScriptRoot 'JasmineV16.sql')
$oldSchema = $legacy -replace 'PRIMARY KEY AUTOINCREMENT', 'PRIMARY KEY'
$schema = (Get-ChildItem (Join-Path $sqlRoot 'data/*.sq') | ForEach-Object {
    $schemaSource = [regex]::Split((Get-Content -Raw $_.FullName), '(?m)^\w+\s*[:{]')[0]
    ConvertTo-SqliteStatement $schemaSource
}) -join "`n"
$upgrade = (Get-ChildItem (Join-Path $sqlRoot 'migrations/*.sqm') |
    Where-Object { [int]$_.BaseName -ge 16 } |
    Sort-Object { [int]$_.BaseName } |
    ForEach-Object { ConvertTo-SqliteStatement (Get-Content -Raw $_.FullName) }) -join "`n"
$merge = [regex]::Match($historySource, '(?s)mergeChapterHistory:\s*(.*?;)').Groups[1].Value
if (!$merge -or !$chaptersSource.Contains('PRIMARY KEY AUTOINCREMENT')) { throw 'Production SQL missing' }

function Assert-Sql([string]$name, [string[]]$parts, [int]$assertions) {
    $sql = @('.bail on') + $parts
    $result = @(($sql -join "`n") | & sqlite3 ':memory:')
    if ($LASTEXITCODE -ne 0) { throw "SQLite rejected $name" }
    if ($result.Count -ne $assertions -or @($result | Where-Object { $_ -ne '1' }).Count -ne 0) {
        throw "${name}: expected $assertions successful assertions, got $($result -join ', ')"
    }
    Write-Output "PASS: $name ($assertions assertions)"
}

$manga = @"
INSERT INTO mangas(_id,source,url,title,status,favorite,initialized,viewer,
    chapter_flags,cover_last_modified,date_added)
VALUES(1,1,'/manga','Manga',0,1,1,0,0,0,0);
"@
$seed = @"
INSERT INTO chapters(_id,manga_id,url,name,scanlator,read,bookmark,last_page_read,
    chapter_number,source_order,date_fetch,date_upload,last_modified_at,version,is_syncing,memo)
VALUES(8,1,'/old','Old','Group',1,1,17,3,2,100,200,123,7,0,X'7B7D'),
      (42,1,'/max','Max',NULL,0,0,9,4,1,300,400,456,8,1,X'7B7D');
INSERT INTO history(_id,chapter_id,last_read,time_read) VALUES(5,8,1000,50),(9,42,NULL,25);
CREATE TABLE expected_chapters AS SELECT * FROM chapters;
CREATE TABLE expected_history AS SELECT * FROM history;
"@
$preserved = @(
    'SELECT NOT EXISTS(SELECT * FROM chapters EXCEPT SELECT * FROM expected_chapters) AND NOT EXISTS(SELECT * FROM expected_chapters EXCEPT SELECT * FROM chapters);'
    'SELECT NOT EXISTS(SELECT * FROM history EXCEPT SELECT * FROM expected_history) AND NOT EXISTS(SELECT * FROM expected_history EXCEPT SELECT * FROM history);'
    "SELECT count(*) = 3 FROM sqlite_master WHERE type = 'index' AND name IN ('chapters_manga_id_index','chapters_unread_by_manga_index','idx_chapters_url');"
    "SELECT count(*) = 2 FROM sqlite_master WHERE type = 'trigger' AND tbl_name = 'chapters';"
    'SELECT count(*) = 0 FROM pragma_foreign_key_check;'
    'SELECT count(*) = 1 FROM libraryView;'
    'SELECT count(*) = 2 FROM historyView;'
    'SELECT count(*) >= 0 FROM updatesView;'
)

foreach ($foreignKeys in @(0, 1)) {
    Assert-Sql "migration preserves rows, history, views and triggers with foreign_keys=$foreignKeys" (@(
        "PRAGMA foreign_keys=$foreignKeys;", $oldSchema, $manga, $seed,
        'BEGIN;', $migration, 'COMMIT;'
    ) + $preserved + @(
        'DELETE FROM chapters WHERE _id=42;'
        "INSERT INTO chapters(manga_id,url,name,read,bookmark,last_page_read,chapter_number,source_order,date_fetch,date_upload) VALUES(1,'/new','New',0,0,0,-1,0,0,0);"
        "SELECT _id > 42 FROM chapters WHERE url='/new';"
        "UPDATE chapters SET read=1,last_page_read=18 WHERE _id=42;"
        "SELECT read=0 AND last_page_read=0 FROM chapters WHERE url='/new';"
        'UPDATE chapters SET last_page_read=18 WHERE _id=8;'
        'SELECT version=8 AND last_modified_at>123 FROM chapters WHERE _id=8;'
        'SELECT version=1 FROM mangas WHERE _id=1;'
    )) 12
}

Assert-Sql 'migration rolls back schema and all cascaded history' (@(
    'PRAGMA foreign_keys=ON;', $oldSchema, $manga, $seed,
    'BEGIN;', $migration, 'ROLLBACK;'
) + $preserved + @(
    "SELECT instr(sql,'AUTOINCREMENT')=0 FROM sqlite_master WHERE name='chapters';"
    "SELECT count(*)=0 FROM sqlite_master WHERE name IN ('chapters_id_migration','history_id_migration');"
)) 10

# AndroidxSqliteDriver temporarily disables foreign keys during a schema migration.
$upgraded = @(
    'PRAGMA foreign_keys=OFF;', $legacy, $manga, $seed,
    'BEGIN;', $upgrade, 'COMMIT;', 'PRAGMA foreign_keys=ON;'
)
Assert-Sql 'Jasmine upgrade retains chapter identities, progress, history and cascading references' ($upgraded + @(
    'SELECT count(*)=1 FROM manga WHERE id=1 AND remote_url=''/manga'';'
    'SELECT count(*)=1 FROM chapter WHERE id=8 AND user_read AND user_bookmark AND user_last_page_read=17;'
    'SELECT count(*)=1 FROM chapter WHERE id=42 AND NOT user_read AND user_last_page_read=9;'
    'SELECT count(*)=1 FROM history WHERE manga_id=1 AND chapter_id=8 AND read_at=1000 AND read_duration=50;'
    'SELECT count(*)=1 FROM history WHERE manga_id=1 AND chapter_id=42 AND read_at IS NULL AND read_duration=25;'
    'SELECT count(*)=0 FROM pragma_foreign_key_check;'
    'SELECT count(*)=1 FROM libraryView;'
    'SELECT count(*)>=0 FROM updatesView;'
    'SELECT count(*)>=0 FROM historyView;'
    'SELECT instr(sql,''AUTOINCREMENT'')>0 FROM sqlite_master WHERE name=''chapter'';'
    'DELETE FROM manga WHERE id=1;'
    'SELECT count(*)=0 FROM chapter;'
    'SELECT count(*)=0 FROM history;'
)) 12

$insertChapter = @"
INSERT INTO chapter(manga_id,remote_url,remote_name,remote_scanlators,remote_order,remote_memo,
    remote_content_access,remote_stats,remote_has_music,user_read,user_bookmark,user_last_page_read,state_date_fetch)
VALUES(1,'/new','New','[]',0,X'7B7D',0,'{}',0,0,0,0,500);
"@
foreach ($deleted in @('_id=42', '1=1')) {
    Assert-Sql "upgrade preserves deleted chapter IDs ($deleted)" @(
        'PRAGMA foreign_keys=OFF;', $legacy, $manga, $seed,
        "DELETE FROM chapters WHERE $deleted;"
        'BEGIN;', $upgrade, 'COMMIT;', 'PRAGMA foreign_keys=ON;',
        $insertChapter
        "SELECT id>42 FROM chapter WHERE remote_url='/new';"
        'SELECT count(*)=0 FROM pragma_foreign_key_check;'
    ) 2
}

$mergeNew = $merge.Replace(':mangaId', '1').Replace(':chapterId', '43').Replace(':previousChapterIds', '(8,42)')
Assert-Sql 'history merge preserves duration and latest date then cascades on actual deletion' ($upgraded + @(
    $insertChapter
    'INSERT INTO history(manga_id,chapter_id,read_at,read_duration) VALUES(1,43,2000,10);'
    'BEGIN;', $mergeNew, 'DELETE FROM chapter WHERE id IN (8,42);', 'COMMIT;'
    'SELECT read_at=2000 AND read_duration=85 FROM history WHERE chapter_id=43;'
    'SELECT sum(read_duration)=85 AND count(*)=1 FROM history;'
    'SELECT count(*)=0 FROM pragma_foreign_key_check;'
    'DELETE FROM chapter WHERE id=43;'
    'SELECT count(*)=0 FROM history;'
)) 4

Assert-Sql 'fresh database never reuses a deleted maximum ID' @(
    $schema
    $insertChapter
    'DELETE FROM chapter;'
    $insertChapter
    "SELECT id>1 FROM chapter WHERE remote_url='/new';"
) 1
