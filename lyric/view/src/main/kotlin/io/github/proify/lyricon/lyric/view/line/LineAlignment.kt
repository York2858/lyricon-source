package io.github.proify.lyricon.lyric.view.line

/** Right-side duet lines take precedence over the floating window's centering preference. */
internal fun lineOrigin(room: Float, alignedRight: Boolean, centered: Boolean): Float = when {
    room <= 0f -> 0f
    alignedRight -> room
    centered -> room / 2f
    else -> 0f
}
