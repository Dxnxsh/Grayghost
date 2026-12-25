package eu.kanade.tachiyomi.ui.readingorder

/** How the user's own lists fill the width of the screen. All sizes are in dp. */
data class OwnLayout(
    /** What is being read is beside the rest instead of above it */
    val isBeside: Boolean,
    /** Of the part with what is being read */
    val readingWidth: Int,
    val cardWidth: Int,
    /** Cards above each other */
    val lines: Int,
) {
    companion object {
        /** With the space around it */
        const val COVER_WIDTH = 132
        const val CARD_HEIGHT = 156
        private const val CARD_SPACE = 12
        private const val CARD_WIDTH = 320 + CARD_SPACE

        /** Of a row, at both ends together */
        private const val ROW_SPACE = 20
        private const val WIDE = 840

        /** Whether rows of [covers] fill the screen when there are two beside each other */
        fun isPair(
            width: Int,
            covers: List<Int>,
        ) = width >= WIDE && covers.all { it * COVER_WIDTH + ROW_SPACE >= width / 2 }

        fun of(
            width: Int,
            reading: Int,
            waiting: Int,
        ): OwnLayout {
            val isBeside = width >= WIDE && reading > 0 && waiting > 0
            val waitingWidth = if (isBeside) minOf(waiting * COVER_WIDTH + ROW_SPACE, width * 3 / 5) else 0
            val readingWidth = width - waitingWidth
            val space = readingWidth - ROW_SPACE
            val fitting = (space / CARD_WIDTH).coerceAtLeast(1)
            val lines = if (isBeside && reading > fitting) 2 else 1
            val columns = (reading + lines - 1) / lines
            // More than fit are scrolled to, so the next one has to be seen
            val cardWidth = if (columns in 1..fitting) space / columns else minOf(CARD_WIDTH, space * 9 / 10)
            return OwnLayout(isBeside, readingWidth, cardWidth - CARD_SPACE, lines)
        }
    }
}
