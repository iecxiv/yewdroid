package iecxiv.yewdroid

/** One track of the playback queue. */
data class QueueItem(
    val id: String,
    val title: String,
    val lengthSec: Int = 0,
    val author: String = ""
)

data class QueueState(
    val items: List<QueueItem> = emptyList(),
    val index: Int = 0
)
