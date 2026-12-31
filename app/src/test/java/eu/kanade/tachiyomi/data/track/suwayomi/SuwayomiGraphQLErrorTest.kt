package eu.kanade.tachiyomi.data.track.suwayomi

import com.apollographql.apollo.api.ApolloResponse
import com.apollographql.apollo.api.Error
import io.kotest.assertions.throwables.shouldThrow
import mihon.graphql.suwayomi.SuwayomiMarkChaptersReadMutation
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.io.IOException
import java.util.UUID

class SuwayomiGraphQLErrorTest {
    @ParameterizedTest
    @CsvSource("true, false", "true, true", "false, false")
    fun `HTTP success cannot acknowledge failed or missing mutation data`(errors: Boolean, data: Boolean) {
        val response = response(errors, data)
        shouldThrow<IOException> { response.requireMutationData { it.updateChapters != null } }
    }

    @Test
    fun `null mutation field cannot confirm progress`() {
        val response = response(false, true, updated = false)
        shouldThrow<IOException> { response.requireMutationData { it.updateChapters != null } }
    }

    @Test
    fun `confirmed mutation passes`() {
        response(false, true).requireMutationData { it.updateChapters != null }
    }

    private fun response(
        hasErrors: Boolean,
        hasData: Boolean,
        updated: Boolean = true,
    ): ApolloResponse<SuwayomiMarkChaptersReadMutation.Data> {
        val field = if (updated) SuwayomiMarkChaptersReadMutation.UpdateChapters("UpdateChaptersPayload") else null
        return ApolloResponse.Builder(SuwayomiMarkChaptersReadMutation(listOf(1)), UUID.randomUUID())
            .data(if (hasData) SuwayomiMarkChaptersReadMutation.Data(field) else null)
            .errors(if (hasErrors) listOf(Error.Builder("denied").build()) else null)
            .build()
    }
}
