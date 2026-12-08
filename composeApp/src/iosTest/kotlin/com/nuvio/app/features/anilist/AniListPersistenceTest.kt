package com.nuvio.app.features.anilist

import com.nuvio.app.features.mdblist.PlatformMdbListAuthPersistence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AniListPersistenceTest {
    @Test
    fun credentialsAreIsolatedByProviderAndProfile() {
        val first = 1_901_001
        val second = 1_901_002
        val originalFirst = AniListAuthPersistence.read(first)
        val originalSecond = AniListAuthPersistence.read(second)
        val originalMdbList = PlatformMdbListAuthPersistence.read(first)
        try {
            AniListAuthPersistence.write(first, "first AniList fixture")
            AniListAuthPersistence.write(second, "second AniList fixture")
            PlatformMdbListAuthPersistence.write(first, "MDBList fixture")

            assertEquals("first AniList fixture", AniListAuthPersistence.read(first))
            AniListAuthPersistence.write(first, null)
            assertNull(AniListAuthPersistence.read(first))
            assertEquals("second AniList fixture", AniListAuthPersistence.read(second))
            assertEquals("MDBList fixture", PlatformMdbListAuthPersistence.read(first))
        } finally {
            AniListAuthPersistence.write(first, originalFirst)
            AniListAuthPersistence.write(second, originalSecond)
            PlatformMdbListAuthPersistence.write(first, originalMdbList)
        }
    }
}
