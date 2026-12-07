package eu.kanade.tachiyomi.data.track.suwayomi

import io.kotest.assertions.throwables.shouldThrow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.IOException

class SuwayomiGraphQLErrorTest {

    @ParameterizedTest
    @ValueSource(
        strings = [
            """{"errors":[{"message":"denied"}],"data":null}""",
            """{"errors":[{"message":"partial failure"}],"data":{"updateChapters":{"__typename":"ok"}}}""",
            """{"data":{"updateChapters":null}}""",
            """{"data":{}}""",
            """{}""",
        ],
    )
    fun `HTTP success cannot acknowledge failed or missing mutation data`(response: String) {
        shouldThrow<IOException> {
            Json.parseToJsonElement(response).jsonObject.requireGraphQLData("updateChapters")
        }
    }
}
