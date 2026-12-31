# Run with: powershell -File data/src/test/sqlite/TrackIdentityTest.ps1
# Requires sqlite3 on PATH; executes the production SQL rather than a copy.
param([string]$SchemaPath = (Join-Path $PSScriptRoot '../../main/sqldelight/tachiyomi/data/manga_track.sq'))

$ErrorActionPreference = 'Stop'
$source = Get-Content -Raw $SchemaPath
$schema = [regex]::Match($source, '(?s)CREATE TABLE manga_track\(.*?\);').Value
# SQLDelight's Kotlin type adapter annotation is not part of SQLite SQL.
$schema = $schema -replace ' AS (Boolean|TrackDate)', ''
$insert = [regex]::Match($source, '(?s)\bupsert\s*\{(.*?)\}').Groups[1].Value
if (!$insert) {
    $insert = [regex]::Match($source, '(?s)\bupsert:\s*(.*?;)').Groups[1].Value
}
if (!$schema -or !$insert) { throw 'Production tracking schema or insert query was not found' }

function New-TrackWrite([int]$mangaId, [int]$trackerId, [int]$progress, [string]$libraryId, [int]$private, [int]$remoteId = 123) {
    $values = @{
        mangaId = "$mangaId"; trackerId = "$trackerId"; remoteId = "$remoteId"; libraryId = $libraryId
        title = "'Updated title'"; lastChapterRead = "$progress"; totalChapters = '50'; status = '2'
        score = '8.5'; remoteUrl = "'https://example.com/$remoteId'"; startDate = '100'; finishDate = '200'
        private = "$private"
    }
    return [regex]::Replace($insert, ':([A-Za-z]+)', {
        param($match)
        $values[$match.Groups[1].Value]
    })
}

$sql = @(
    '.bail on'
    'PRAGMA foreign_keys = ON;'
    'CREATE TABLE manga (id INTEGER PRIMARY KEY);'
    'INSERT INTO manga VALUES (1), (2);'
    $schema
    'CREATE TABLE pending_tracking (track_id INTEGER REFERENCES manga_track(id) ON DELETE CASCADE);'
    'BEGIN;'
    (New-TrackWrite 1 1 5 '99' 1)
    (New-TrackWrite 1 2 10 '88' 1)
    (New-TrackWrite 2 1 15 '77' 1)
    'INSERT INTO pending_tracking SELECT id FROM manga_track WHERE manga_id = 1 AND tracker_id = 1;'
    (New-TrackWrite 1 1 20 'NULL' 0)
    (New-TrackWrite 1 1 21 'NULL' 0)
    'COMMIT;'
    # The ID held by a queued update must still resolve to the refreshed record.
    'SELECT count(*) = 1 FROM pending_tracking JOIN manga_track ON track_id = id WHERE manga_id = 1 AND tracker_id = 1 AND last_chapter_read = 21;'
    # Full replacement semantics for mutable fields, including clearing nullable fields.
    "SELECT count(*) = 1 FROM manga_track WHERE manga_id = 1 AND tracker_id = 1 AND library_id IS NULL AND private = 0 AND title = 'Updated title' AND score = 8.5 AND status = 2 AND start_date = 100 AND finish_date = 200;"
    'SELECT count(*) = 3 FROM manga_track;'
    'SELECT count(*) = 1 FROM manga_track WHERE manga_id = 1 AND tracker_id = 2 AND last_chapter_read = 10 AND library_id = 88;'
    'SELECT count(*) = 1 FROM manga_track WHERE manga_id = 2 AND tracker_id = 1 AND last_chapter_read = 15 AND library_id = 77;'
    'CREATE TABLE queued_identity AS SELECT id, manga_id, tracker_id, remote_id, library_id, remote_url FROM manga_track WHERE manga_id = 1 AND tracker_id = 1;'
    (New-TrackWrite 1 1 0 '456' 0 456)
    # Rebinding keeps the local ID, so a replay must compare the captured remote identity as well.
    'SELECT count(*) = 1 FROM queued_identity q JOIN manga_track t USING (id) WHERE q.manga_id = t.manga_id AND q.tracker_id = t.tracker_id;'
    'SELECT count(*) = 0 FROM queued_identity q JOIN manga_track t USING (id) WHERE q.remote_id = t.remote_id AND q.library_id IS t.library_id AND q.remote_url = t.remote_url;'
    'SELECT count(*) = 1 FROM manga_track WHERE manga_id = 1 AND tracker_id = 1 AND remote_id = 456 AND library_id = 456 AND last_chapter_read = 0;'
) -join "`n"

$result = @($sql | & sqlite3 ':memory:')
if ($LASTEXITCODE -ne 0) { throw 'SQLite rejected the production tracking query' }
if ($result.Count -ne 8 -or @($result | Where-Object { $_ -ne '1' }).Count -ne 0) {
    throw "Tracking identity regression failed: $($result -join ', ')"
}
Write-Output 'PASS: 8 SQLite assertions (stable ID, nullable refresh, tracker/manga isolation and queued remote identity after rebinding)'
