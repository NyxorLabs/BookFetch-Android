package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class PublicationRollbackTest {
    @Test fun allKnownMembersAreAttemptedEvenWhenDeletionFails() {
        for(mode in listOf("false","exception")) {
            val attempted=mutableListOf<Int>()
            val error=runCatching {
                rollbackPublication(listOf(1,2,3)) {
                    attempted.add(it)
                    if(it==3 && mode=="exception") throw java.io.IOException()
                    it!=3
                }
            }.exceptionOrNull() as EpubFailure
            assertEquals("publication_uncertain",error.code)
            assertEquals(listOf(3,2,1),attempted)
        }
    }

    @Test fun successfulRollbackAndNoMutationRemainRetryable() {
        rollbackPublication(listOf(1,2)) { true }
        rollbackPublication(emptyList<Int>()) { error("nothing to remove") }
        assertFalse(publicationCreate { false })
        assertEquals("ref",publicationCreate { "ref" })
    }

    @Test fun lostCreationResponseIsUncertain() {
        for(create in listOf<() -> String?>({ null },{ throw java.io.IOException() })) {
            val error=runCatching { publicationCreate(create) }.exceptionOrNull() as EpubFailure
            assertEquals("publication_uncertain",error.code)
        }
    }
}
