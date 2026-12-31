# Executes the production conditional UPDATE in real SQLite, including NULL identity matching.
param([string]$SchemaPath = (Join-Path $PSScriptRoot '../../main/sqldelight/tachiyomi/data/manga_track.sq'))

$ErrorActionPreference = 'Stop'
$source = Get-Content -Raw $SchemaPath
$schema = [regex]::Match($source, '(?s)CREATE TABLE manga_track\(.*?\);').Value -replace ' AS (Boolean|TrackDate)', ''
$update = [regex]::Match($source, '(?s)\bupdateIfTargetUnchanged:\s*(.*?;)').Groups[1].Value
$changes = [regex]::Match($source, '(?s)\bgetTrackUpdateCount:\s*(.*?;)').Groups[1].Value
if (!$schema -or !$update -or !$changes) { throw 'Production conditional tracking queries were not found' }

function New-ConditionalWrite([string]$expectedLibraryId = 'NULL') {
    $values = @{
        remoteId = '3'; libraryId = '77'; title = "'Response'"; lastChapterRead = '20'; totalChapters = '30'
        status = '3'; score = '8'; remoteUrl = "'https://example.test/3'"; startDate = '100'; finishDate = '200'; private = '1'
        expectedId = '1'; expectedMangaId = '1'; expectedTrackerId = '2'; expectedRemoteId = '3'
        expectedLibraryId = $expectedLibraryId; expectedRemoteUrl = "'https://example.test/3'"
    }
    [regex]::Replace($update, ':([A-Za-z]+)', { param($match) $values[$match.Groups[1].Value] })
}

$seed = "INSERT INTO manga_track VALUES (1,1,2,3,'https://example.test/3',NULL,'Original',5,30,1,0,NULL,NULL,0);"
$lines = [Collections.Generic.List[string]]::new()
$lines.Add('.bail on')
$lines.Add('PRAGMA foreign_keys = ON;')
$lines.Add('CREATE TABLE manga (id INTEGER PRIMARY KEY);')
$lines.Add('INSERT INTO manga VALUES (1),(2);')
$lines.Add($schema)
$lines.Add($seed)
$lines.Add('BEGIN;')
$lines.Add((New-ConditionalWrite))
$lines.Add($changes.Replace('changes()', 'changes() = 1'))
$lines.Add('COMMIT;')
$lines.Add("SELECT count(*) = 1 FROM manga_track WHERE id = 1 AND remote_id = 3 AND library_id = 77 AND last_chapter_read = 20 AND status = 3 AND start_date = 100 AND finish_date = 200 AND private = 1;")
$assertions = 2
# Matching non-null library IDs must work as well.
$lines.Add((New-ConditionalWrite '77'))
$lines.Add($changes.Replace('changes()', 'changes() = 1'))
$assertions++

foreach ($mutation in @('id = 9', 'manga_id = 2', 'tracker_id = 9', 'remote_id = 4', 'library_id = 88', "remote_url = 'https://example.test/4'")) {
    $lines.Add('DELETE FROM manga_track;')
    $lines.Add($seed)
    $lines.Add("UPDATE manga_track SET $mutation;")
    $lines.Add('CREATE TEMP TABLE before_write AS SELECT * FROM manga_track;')
    $lines.Add('BEGIN;')
    $lines.Add((New-ConditionalWrite))
    $lines.Add($changes.Replace('changes()', 'changes() = 0'))
    $lines.Add('COMMIT;')
    $lines.Add('SELECT NOT EXISTS (SELECT * FROM manga_track EXCEPT SELECT * FROM before_write) AND NOT EXISTS (SELECT * FROM before_write EXCEPT SELECT * FROM manga_track);')
    $lines.Add('DROP TABLE before_write;')
    $assertions += 2
}
# A late response after a full rebind must not restore the old target or its progress.
$lines.Add('DELETE FROM manga_track;')
$lines.Add($seed)
$lines.Add("UPDATE manga_track SET remote_id = 4, library_id = 88, remote_url = 'https://example.test/4', last_chapter_read = 8;")
$lines.Add('BEGIN;')
$lines.Add((New-ConditionalWrite))
$lines.Add($changes.Replace('changes()', 'changes() = 0'))
$lines.Add('COMMIT;')
$lines.Add("SELECT count(*) = 1 FROM manga_track WHERE id = 1 AND remote_id = 4 AND library_id = 88 AND remote_url = 'https://example.test/4' AND last_chapter_read = 8;")
$assertions += 2
# Unbinding must not be undone by a late response either.
$lines.Add('DELETE FROM manga_track;')
$lines.Add((New-ConditionalWrite))
$lines.Add($changes.Replace('changes()', 'changes() = 0'))
$lines.Add('SELECT count(*) = 0 FROM manga_track;')
$assertions += 2

$result = @(($lines -join "`n") | & sqlite3 ':memory:')
if ($LASTEXITCODE -ne 0) { throw 'SQLite rejected the production conditional tracking query' }
if ($result.Count -ne $assertions -or @($result | Where-Object { $_ -ne '1' }).Count -ne 0) {
    throw "Conditional tracking update failed: $($result -join ', ')"
}
Write-Output "PASS: $assertions SQLite conditional-write assertions (all target fields, NULL and non-NULL library IDs, full rebind, deletion and returned state)"
