package tachiyomi.domain.release.interactor

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import tachiyomi.domain.release.model.Release
import tachiyomi.domain.release.service.ReleaseService

class GetApplicationReleaseTest {

    private lateinit var getApplicationRelease: GetApplicationRelease
    private lateinit var releaseService: ReleaseService

    @BeforeEach
    fun beforeEach() {
        releaseService = mockk()

        getApplicationRelease = GetApplicationRelease(releaseService)
    }

    @Test
    fun `When has update but is nightly expect new update`() = runTest {
        val release = Release(
            "r2000",
            "info",
            "http://example.com/release_link",
            "http://example.com/release_link.apk",
        )

        coEvery { releaseService.latest(any()) } returns release

        val result = getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isNightly = true,
                commitCount = 1000,
                versionName = "",
                repository = "test",
            ),
        )

        (result as GetApplicationRelease.Result.NewUpdate).release shouldBe GetApplicationRelease.Result.NewUpdate(
            release,
        ).release
    }

    @Test
    fun `When has update expect new update`() = runTest {
        val release = Release(
            "v2.0.0",
            "info",
            "http://example.com/release_link",
            "http://example.com/release_link.apk",
        )

        coEvery { releaseService.latest(any()) } returns release

        val result = getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isNightly = false,
                commitCount = 0,
                versionName = "v1.0.0",
                repository = "test",
            ),
        )

        (result as GetApplicationRelease.Result.NewUpdate).release shouldBe GetApplicationRelease.Result.NewUpdate(
            release,
        ).release
    }

    @Test
    fun `When has no update expect no new update`() = runTest {
        val release = Release(
            "v1.0.0",
            "info",
            "http://example.com/release_link",
            "http://example.com/release_link.apk",
        )

        coEvery { releaseService.latest(any()) } returns release

        val result = getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isNightly = false,
                commitCount = 0,
                versionName = "v2.0.0",
                repository = "test",
            ),
        )

        result shouldBe GetApplicationRelease.Result.NoNewUpdate
    }

    @ParameterizedTest
    @CsvSource(
        "0.20.4, v0.19.5, false",
        "1.0.0, v0.99.99, false",
        "0.19.99, v0.20.0, true",
        "0.20.4, v0.20.5, true",
        "0.20.4, v0.20, false",
        "0.20, v0.20.0, false",
        "0.20, v0.20.1, true",
        "1, v2, true",
        "2.0.1, v2, false",
        "0.20.4, v0.20.4, false",
    )
    fun `release comparison uses first differing component and pads missing components`(
        current: String,
        available: String,
        hasUpdate: Boolean,
    ) = runTest {
        val release = Release(available, "info", "http://example.com/release", "http://example.com/release.apk")
        coEvery { releaseService.latest(any()) } returns release

        val result = getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isNightly = false,
                commitCount = 0,
                versionName = current,
                repository = "test",
            ),
        )

        result shouldBe if (hasUpdate) {
            GetApplicationRelease.Result.NewUpdate(release)
        } else {
            GetApplicationRelease.Result.NoNewUpdate
        }
    }

    @ParameterizedTest
    @CsvSource(
        "r2000, true, true",
        "v0.20.5, true, false",
        "r2000, false, false",
        "r999999999999999999999, true, false",
    )
    fun `a shared repository does not mix release channels`(
        available: String,
        nightly: Boolean,
        hasUpdate: Boolean,
    ) = runTest {
        val release = Release(available, "info", "http://example.com/release", "http://example.com/release.apk")
        coEvery { releaseService.latest(any()) } returns release

        val result = getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isNightly = nightly,
                commitCount = 1000,
                versionName = "0.20.4",
                repository = "qiunanrima/jasmine",
            ),
        )

        result shouldBe if (hasUpdate) {
            GetApplicationRelease.Result.NewUpdate(release)
        } else {
            GetApplicationRelease.Result.NoNewUpdate
        }
    }
}
