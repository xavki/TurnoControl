package com.turnocontrol.data

import androidx.datastore.core.CorruptionException
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 0.4.1 regression: a corrupt preferences file used to make every read fail for good, so the theme could never load and
 * backup export/restore (which read the theme) always failed. The production store now replaces it with defaults.
 */
@RunWith(RobolectricTestRunner::class) @Config(sdk = [35])
class PreferencesCorruptionTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var db: TurnoDatabase
    @Before fun setup() { db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TurnoDatabase::class.java).allowMainThreadQueries().build() }
    @After fun cleanup() { db.close() }
    private fun corruptFile(name: String) = File(temporary.root, name).apply { writeBytes(byteArrayOf(0x0A, 0x7F, 0x13, 0x00, 0x55)) }

    @Test fun corruptPreferencesFallBackToDefaultsAndStayWritable() = runTest {
        val file = corruptFile("corrupt.preferences_pb")
        val repository = ConfigurationRepository(db, PreferenceDataStoreFactory.create(corruptionHandler = preferencesCorruptionHandler, scope = backgroundScope, produceFile = { file }))
        assertFalse(repository.darkTheme.first())
        repository.setDarkTheme(true)
        assertTrue(repository.darkTheme.first())
    }

    @Test fun withoutTheHandlerTheSameFileFailsEveryRead() = runTest {
        val file = corruptFile("unhandled.preferences_pb")
        val repository = ConfigurationRepository(db, PreferenceDataStoreFactory.create(scope = backgroundScope, produceFile = { file }))
        repeat(2) { assertTrue(runCatching { repository.darkTheme.first() }.exceptionOrNull() is CorruptionException) }
    }
}
