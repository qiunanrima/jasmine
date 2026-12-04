package com.fourkhd

data class FourKhdPage<T>(
    val items: List<T>,
    val currentPage: Int,
    val totalPages: Int,
) {
    val hasNextPage: Boolean get() = currentPage < totalPages
}

data class FourKhdPost(
    val id: Int,
    val slug: String,
    val link: String,
    val date: String,
    val title: String,
    val contentHtml: String,
    val thumbnailUrl: String? = null,
    val categories: List<String> = emptyList(),
)
