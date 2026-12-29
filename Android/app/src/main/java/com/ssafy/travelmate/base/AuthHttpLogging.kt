package com.ssafy.travelmate.base

import okhttp3.logging.HttpLoggingInterceptor

private val URL_QUERY = Regex("""(https?://[^\s?]+)\?\S*""")

internal fun authHttpLogging(
    debug: Boolean,
    logger: HttpLoggingInterceptor.Logger = HttpLoggingInterceptor.Logger.DEFAULT
): HttpLoggingInterceptor = HttpLoggingInterceptor { line ->
    logger.log(line.replace(URL_QUERY, "$1"))
}.setLevel(
    if (debug) HttpLoggingInterceptor.Level.BASIC else HttpLoggingInterceptor.Level.NONE
)
