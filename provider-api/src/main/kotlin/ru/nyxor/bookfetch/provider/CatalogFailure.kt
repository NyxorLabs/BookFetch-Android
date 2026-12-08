package ru.nyxor.bookfetch.provider

import java.io.IOException

class CatalogFailure(val code: String) : IOException(code)
