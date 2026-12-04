# Reproducible API fixes

CI checks out the four upstream commits in `manifest.json`, then applies these
reviewable Git patches. Each patch includes the production fixes and offline
regressions. SHA-256 checks protect patch contents, and the expected Git tree ID
checks the entire resulting source tree, including additions and deletions.
No published API release or credentials are needed to consume the fixes.

The E-Hentai overlay includes the local committed changes after its older CI
baseline as well as the current fixes. All original attribution and license
files remain in the upstream checkout. No build outputs, machine configuration,
credentials, or dependency caches are copied into the overlays.

To refresh after reviewing changes to the sibling repositories:

```sh
python api/patches/manage.py export ..
```

Export uses a temporary Git index and leaves each developer index untouched.
The explicit `paths` list limits exported changes. If a fix changes a build file,
add that path to the manifest before exporting. Review the generated diffs and
hashes together. The base commits must match `.github/actions/checkout-apis`.

To apply in fresh checkouts under `_api`:

```sh
python api/patches/manage.py apply _api
```

Apply intentionally rejects modified checkouts and is not a command to run
against active developer repositories. CI runs the API offline tests through
`gradle/api-regression.init.gradle`; online probes and diagnostics are excluded.
The build workflow also runs the E-Hentai Python tests in a virtual environment
using the exact versions in `eh-test-requirements.txt`.
JM's overlay includes its core build script: Android consumers select a JAR
without the desktop AWT processor or WebP ImageIO runtime; default JVM consumers
retain both. `:JMComic-Api-Java:jmcomic-core:checkAndroidImageBoundary` verifies
both artifacts and dependency graphs in CI.
`python -m unittest discover -s api/patches -p 'test_*.py' -v` checks the overlay
tool against temporary Git repositories, including binary files, deletions,
developer index preservation, and rejection of invalid or modified checkouts.

For local verification before publishing any commit, materialize the current
reviewed App source and fresh API base checkouts into a new external directory:

```sh
python api/patches/verify-clean.py /path/to/new-checkout --api-sources ..
```

This uses a temporary index for the App snapshot, includes nonignored additions,
and copies no project build outputs, Gradle state, or `local.properties`. Local
API repositories provide Git objects only, never working files. The verification
directory gets its own local snapshot commit; source branches/indexes are untouched.
Set `JAVA_HOME` to JDK 21 or newer and `ANDROID_HOME` to the Android SDK, and use
`-PapiSourcesDir=_api` for Gradle commands in that directory. Install JDK 17 as
well for the API toolchains, as configured in both workflows. Local JDK/proxy
overrides belong in user Gradle properties or environment variables.
Global dependency/toolchain caches can be reused; `--no-build-cache` ensures classes
are rebuilt from the new source tree.
