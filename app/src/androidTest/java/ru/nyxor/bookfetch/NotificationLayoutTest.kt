package ru.nyxor.bookfetch

import android.app.Notification
import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NotificationLayoutTest {
    @Test fun singleJobViewsShowIndependentBarsWithoutNativeProgress() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val download = DownloadJobEntity("id","yandex","AudioBook:book","Book",createdAt=1,
            state=QueueStates.RUNNING,stage="download",chaptersDone=1,chaptersTotal=10,
            currentChapter=2,chapterBytes=50,chapterTotalBytes=100)
        val transcode = download.copy(stage="audio_transcode",chaptersDone=10,
            chapterBytes=1360,chapterTotalBytes=13000,transcodeChapterPermille=360)
        instrumentation.runOnMainSync {
            for (job in listOf(download,transcode)) {
                val notification = context.downloadNotification(listOf(job),0)
                assertEquals(0,notification.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
                assertFalse(notification.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
                for (expanded in listOf(false,true)) {
                    val remote = if (job.stage == "audio_transcode")
                        context.transcodeNotificationView(job,0,null,expanded)
                    else context.transferNotificationView(job,0,expanded)
                    val view = remote.apply(context,FrameLayout(context))
                    val chapter = view.findViewById<ProgressBar>(R.id.notify_chapter_bar)
                    val overall = view.findViewById<ProgressBar>(R.id.notify_overall_bar)
                    assertEquals(View.VISIBLE,chapter.visibility)
                    assertEquals(View.VISIBLE,overall.visibility)
                    assertEquals(notificationChapterPercent(job),chapter.progress)
                    assertEquals(jobNotificationPercent(job),overall.progress)
                }
            }
            val metadata = download.copy(stage="metadata_network_retry")
            for (expanded in listOf(false,true)) {
                val view = context.transferNotificationView(metadata,0,expanded).apply(context,FrameLayout(context))
                assertEquals(View.GONE,view.findViewById<ProgressBar>(R.id.notify_chapter_bar).visibility)
            }
        }
    }
}
