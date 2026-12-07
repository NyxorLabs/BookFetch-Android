package ru.nyxor.bookfetch

const val MAX_PARALLEL_DOWNLOADS = 4
fun normalizeParallelism(value: Int): Int = value.coerceIn(1, MAX_PARALLEL_DOWNLOADS)
