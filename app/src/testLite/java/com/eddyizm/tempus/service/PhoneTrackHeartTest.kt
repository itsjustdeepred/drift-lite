package com.eddyizm.tempus.service

import android.content.Context
import androidx.media3.common.HeartRating
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import com.eddyizm.tempus.App
import com.eddyizm.tempus.flavor.FlavorHooks
import com.eddyizm.tempus.util.FavoriteRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.whenever

/** The heart in the notification and in Android Auto, in the app without a server. */
class PhoneTrackHeartTest {
    @After fun forget() = FavoriteRegistry.clear()

    @Test
    fun theHeartIsSavedOnThePhone() {
        val context = mock<Context>()
        whenever(context.getString(anyInt())).thenReturn("text")
        val session = mock<MediaSession>()
        whenever(session.player).thenReturn(mock<Player>())

        mockStatic(FlavorHooks::class.java).use { hooks ->
            hooks.`when`<Boolean> { FlavorHooks.isPhoneTrack("yt:1") }.thenReturn(true)
            mockStatic(App::class.java).use { app ->
                mockConstruction(SessionCommand::class.java).use {
                    val done = BaseSessionCallback(context, mock<BaseMediaService>())
                        .onSetRating(session, mock<MediaSession.ControllerInfo>(), "yt:1", HeartRating(true))
                    assertTrue(done.isDone)
                }
                app.verify({ App.getSubsonicClientInstance(any<Boolean>()) }, never())
            }
            hooks.verify { FlavorHooks.setPhoneTrackLiked("yt:1", true) }
        }
        assertTrue(FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, "yt:1", false))
    }
}
