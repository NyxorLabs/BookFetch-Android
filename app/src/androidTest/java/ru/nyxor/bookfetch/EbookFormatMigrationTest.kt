package ru.nyxor.bookfetch

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EbookFormatMigrationTest {
    @Test fun addingExportSnapshotPreservesLegacyRowsAndSupportsNullRoot() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val helper=FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .callback(object : SupportSQLiteOpenHelper.Callback(14) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE download_jobs(id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, state TEXT NOT NULL, outputUri TEXT, ebookFormat TEXT)")
                        db.execSQL("INSERT INTO download_jobs VALUES ('old','Legacy','COMPLETED','content://fixture/book.epub','epub')")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion:Int,newVersion:Int)=Unit
                }).build())
        try {
            val db=helper.writableDatabase
            BookFetchDatabase.MIGRATION_14_15.migrate(db)
            db.query("SELECT title,state,outputUri,ebookFormat,exportSnapshot FROM download_jobs WHERE id='old'").use {
                assertTrue(it.moveToFirst())
                assertEquals("Legacy",it.getString(0))
                assertEquals("COMPLETED",it.getString(1))
                assertEquals("content://fixture/book.epub",it.getString(2))
                assertEquals("epub",it.getString(3))
                assertTrue(it.isNull(4))
            }
            val snapshot=ExportJobSnapshot(null,ExportRule(),mapOf("title" to "New"))
            db.execSQL("UPDATE download_jobs SET exportSnapshot=? WHERE id='old'",arrayOf(snapshot.encode()))
            db.query("SELECT exportSnapshot FROM download_jobs WHERE id='old'").use {
                assertTrue(it.moveToFirst())
                assertEquals(snapshot,ExportJobSnapshot.decode(it.getString(0)))
            }
        } finally { helper.close() }
    }

    @Test fun addingNullableFormatPreservesLegacyRowsAndAllowsSelectedFormat() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val helper=FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .callback(object : SupportSQLiteOpenHelper.Callback(13) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE download_jobs(id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, state TEXT NOT NULL, outputUri TEXT)")
                        db.execSQL("INSERT INTO download_jobs VALUES ('old','Legacy','COMPLETED','content://fixture/book.epub')")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build())
        try {
            val db=helper.writableDatabase
            BookFetchDatabase.MIGRATION_13_14.migrate(db)
            db.query("SELECT title,state,outputUri,ebookFormat FROM download_jobs WHERE id='old'").use {
                assertTrue(it.moveToFirst())
                assertEquals("Legacy",it.getString(0))
                assertEquals("COMPLETED",it.getString(1))
                assertEquals("content://fixture/book.epub",it.getString(2))
                assertTrue(it.isNull(3))
            }
            db.execSQL("UPDATE download_jobs SET ebookFormat='fb2.zip' WHERE id='old'")
            db.query("SELECT ebookFormat FROM download_jobs WHERE id='old'").use {
                assertTrue(it.moveToFirst())
                assertEquals("fb2.zip",it.getString(0))
            }
        } finally { helper.close() }
    }
}
