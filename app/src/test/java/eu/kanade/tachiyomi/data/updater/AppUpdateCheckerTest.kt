package eu.kanade.tachiyomi.data.updater

import eu.kanade.tachiyomi.BuildConfig
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.release.interactor.GetApplicationRelease

class AppUpdateCheckerTest {

    @Test
    fun `automatic and manual checks use the Jasmine repository`() = runTest {
        BuildConfig.UPDATE_REPOSITORY shouldBe "qiunanrima/jasmine"
        val releases = mockk<GetApplicationRelease>()
        coEvery { releases.await(any()) } returns GetApplicationRelease.Result.NoNewUpdate
        val checker = AppUpdateChecker(releases)

        val _ = checker.checkForUpdate()
        val _ = checker.checkForUpdate(forceCheck = true)

        coVerify(exactly = 1) {
            val _ = releases.await(match { it.repository == "qiunanrima/jasmine" && !it.forceCheck })
        }
        coVerify(exactly = 1) {
            val _ = releases.await(match { it.repository == "qiunanrima/jasmine" && it.forceCheck })
        }
    }
}
