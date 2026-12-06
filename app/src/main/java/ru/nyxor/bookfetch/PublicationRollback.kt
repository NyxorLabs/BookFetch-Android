package ru.nyxor.bookfetch

/** A mutating provider call may have taken effect even when the response is
 * lost or null. Do not retry publication when no exact reference was returned.
 * A local createNewFile false is not an exception: it means the name exists. */
internal fun <T : Any> publicationCreate(create: () -> T?): T {
    return try { create() ?: throw EpubFailure("publication_uncertain") }
    catch (_: Exception) { throw EpubFailure("publication_uncertain") }
}

/** Attempt every known member, even if a previous delete failed. A false,
 * zero (converted by caller) or exceptional response never proves rollback.
 * An uncertain outcome takes priority over the original write exception. */
internal fun <T> rollbackPublication(entries: List<T>, remove: (T) -> Boolean) {
    var confirmed = true
    for (entry in entries.asReversed()) {
        val removed = try { remove(entry) } catch (_: Exception) { false }
        if (!removed) confirmed = false
    }
    if (!confirmed) throw EpubFailure("publication_uncertain")
}
