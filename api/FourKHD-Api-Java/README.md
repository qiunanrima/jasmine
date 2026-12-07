# fourkhd-api

独立的 Kotlin/JVM API 客户端，用于访问 4KHD 的 WordPress REST API。

```kotlin
val client = FourKhdClient(FourKhdConfig(baseUrl = "https://www.4khd.com"))
val page = client.getPosts(page = 1, orderBy = "date").getOrThrow()
val images = client.getPostImages(page.items.first().slug).getOrThrow()
```

项目不依赖 Android SDK，可通过 `includeBuild('../FourKHD-Api-Java')` 作为复合构建依赖。
