package com.ella.music.ui.player

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import com.ella.music.data.model.Song
import com.ella.music.data.model.playlistIdentityKey

/** The preview belongs to this song. Only the display frame may outlive a song change. */
internal data class PlayerArtworkState(
    val songKey: String?,
    val previewModel: Any?,
    val frame: Painter?,
    val background: Bitmap?
)

// Landscape carousels also compose adjacent songs. Only the current item uses the shared frame.
internal val LocalPlayerArtwork = compositionLocalOf<PlayerArtworkState?> { null }

@Composable
internal fun currentPlayerArtwork(song: Song?): PlayerArtworkState? =
    LocalPlayerArtwork.current?.takeIf { it.songKey == song?.playlistIdentityKey() }

internal fun <T> artworkFrame(previous: T?, decoded: T?, pending: Boolean): T? =
    decoded ?: previous.takeIf { pending }

@Composable
internal fun rememberPlayerArtwork(
    song: Song?,
    model: Any?,
    resolving: Boolean,
    background: Bitmap?,
    resolvingPalette: Boolean
): PlayerArtworkState {
    var previousBackground by remember { mutableStateOf<Bitmap?>(null) }
    var previous by remember { mutableStateOf<Painter?>(null) }
    // Keep the last successful frame outside the request. An old Success or Error must never
    // be interpreted as the state of a replacement request on its first composition.
    val state = if (model == null) null else key(model) {
        val context = LocalContext.current
        val request = remember(context) { ImageRequest.Builder(context).data(model).size(2048).build() }
        val result by rememberAsyncImagePainter(request).state.collectAsState()
        result
    }
    val pending = resolving || state is AsyncImagePainter.State.Empty || state is AsyncImagePainter.State.Loading
    val frame = artworkFrame(previous, (state as? AsyncImagePainter.State.Success)?.painter, pending)
    val flowCover = artworkFrame(previousBackground, background, resolvingPalette)
    SideEffect {
        previous = frame
        previousBackground = flowCover
    }
    return PlayerArtworkState(
        song?.playlistIdentityKey(), model.takeUnless { state is AsyncImagePainter.State.Error }, frame, flowCover
    )
}
