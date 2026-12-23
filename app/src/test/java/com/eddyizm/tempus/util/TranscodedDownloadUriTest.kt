package com.eddyizm.tempus.util

import android.content.SharedPreferences
import android.net.Uri
import com.eddyizm.tempus.App
import com.eddyizm.tempus.subsonic.Subsonic
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class TranscodedDownloadUriTest {

    /** The estimate is never the real length: a download would stop with an error, or be saved cut short. */
    @Test
    fun aTranscodedDownloadDoesNotAskForAnEstimatedLength() {
        val prefs = mock<SharedPreferences>()
        whenever(prefs.getString(anyString(), any())).thenAnswer { it.getArgument<String>(1) }
        whenever(prefs.getBoolean(anyString(), anyBoolean())).thenAnswer { it.getArgument<Boolean>(1) }
        val app = mock<App>()
        whenever(app.preferences).thenReturn(prefs)
        val subsonic = mock<Subsonic>()
        whenever(subsonic.url).thenReturn("http://server/rest/")
        whenever(subsonic.params).thenReturn(mapOf("u" to "a"))
        val parsed = mutableListOf<String>()

        mockStatic(App::class.java).use { appStatic ->
            appStatic.`when`<App> { App.getInstance() }.thenReturn(app)
            appStatic.`when`<Subsonic> { App.getSubsonicClientInstance(false) }.thenReturn(subsonic)
            mockStatic(Uri::class.java).use { uri ->
                uri.`when`<Uri> { Uri.parse(any()) }.thenAnswer { parsed += it.getArgument<String>(0); mock<Uri>() }
                MusicUtil.getTranscodedDownloadUri("42")
            }
        }

        assertEquals(listOf("http://server/rest/stream?u=a&maxBitRate=320&format=mp3&id=42"), parsed)
    }
}
