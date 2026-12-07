package ru.nyxor.bookfetch

import java.security.MessageDigest

/** Existing Yandex cache keys, preserved byte-for-byte across modularization. */
internal object YandexAudioCacheIdentity {
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun hash(vararg fields: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fields.forEach {
            val bytes = it.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
            digest.update(bytes)
        }
        return hex(digest.digest())
    }

    fun owner(uid: String, token: String): String = hash("audio-cache-v1", uid, token)

    fun legacyIdentity(owner: String, chapter: AudioChapter, name: String): String =
        hash("audio-chapter-v1", owner, chapter.number.toString(), chapter.title,
            chapter.url.toString(), name, chapter.extension)

    // Match server/resume_cache.py's narrowly recognized Bookmate CDN layout.
    // Normalize cache identities only, never the URL actually used for requests.
    fun identity(owner: String, chapter: AudioChapter, name: String): String {
        val url = chapter.url
        val volatile = setOf("sig","sign","signature","expires","expiration","exp","token",
            "access_token","auth_token","auth-token","policy","key-pair-id","hdnea","hdnts","timestamp")
        val query = (0 until url.querySize).map { url.queryParameterName(it) to url.queryParameterValue(it) }
            .filter { (key,_) ->
                val lower = key.lowercase(java.util.Locale.ROOT)
                lower !in volatile && !lower.startsWith("x-amz-") && !lower.startsWith("x-goog-")
            }.sortedWith(compareBy<Pair<String,String?>> { it.first }.thenBy { it.second })
        val parts = url.encodedPath.split("/").toMutableList()
        if (url.isHttps && url.host == "audio.bookmate.ru" && url.port == 443 &&
            parts.size == 8 && listOf(0,1,2,3,4,6,7).map { parts[it].length } ==
                listOf(0,2,5,1,12,12,8) && parts[5].length in 128..512 &&
            parts.last().lowercase(java.util.Locale.ROOT).let { it.endsWith(".m4a") || it.endsWith(".mp3") } &&
            chapter.variant in setOf("export","direct","max_bit_rate","min_bit_rate")) {
            parts[5] = "<renewed-path-component>"
        }
        // Length-prefixed hash inputs prevent ambiguities between query values.
        val queryFields = query.flatMap { (key,value) -> listOf(key, if (value == null) "null" else "value", value.orEmpty()) }
        return hash("audio-chapter-v2", owner, chapter.number.toString(), chapter.title, chapter.variant,
            name, chapter.extension, url.scheme, url.host, url.port.toString(), parts.joinToString("/"),
            *queryFields.toTypedArray())
    }
}

internal fun AudioChapterCache.prepare(id: String, uid: String, token: String, count: Int): String =
    prepare(id, YandexAudioCacheIdentity.owner(uid, token), count)

internal fun AudioChapterCache.identity(owner: String, chapter: AudioChapter, name: String): String =
    YandexAudioCacheIdentity.identity(owner, chapter, name)

internal fun AudioChapterCache.legacyIdentity(owner: String, chapter: AudioChapter, name: String): String =
    YandexAudioCacheIdentity.legacyIdentity(owner, chapter, name)
