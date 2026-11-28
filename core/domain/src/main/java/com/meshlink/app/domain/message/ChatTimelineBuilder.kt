package com.meshlink.app.domain.message

import com.meshlink.app.domain.model.Message
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

sealed interface ChatListItem {
    val stableKey: String

    data class DateHeader(
        val dayKey: Long,
        val label: String
    ) : ChatListItem {
        override val stableKey: String = "date-$dayKey"
    }

    data class UnreadDivider(
        val unreadCount: Int
    ) : ChatListItem {
        override val stableKey: String = "unread-divider"
    }

    data class MessageRow(
        val uiModel: MessageUiModel
    ) : ChatListItem {
        override val stableKey: String = "msg-${uiModel.id}"
    }
}

/**
 * Deterministically orders, deduplicates, maps, and inserts date headers + unread dividers
 * for conversation timelines. Safe to call on a background dispatcher.
 */
object ChatTimelineBuilder {

    fun build(
        messages: List<Message>,
        localDeviceId: String,
        lastReadTimestampMs: Long? = null,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.US
    ): List<ChatListItem> {
        if (messages.isEmpty()) return emptyList()

        // Deduplicate by message ID preserving latest status/timestamp, then sort strictly by (timestamp, id)
        val deduplicated = linkedMapOf<String, Message>()
        for (m in messages) {
            val existing = deduplicated[m.id]
            if (existing == null || m.timestamp > existing.timestamp || m.status >= existing.status) {
                deduplicated[m.id] = m
            }
        }

        val ordered = deduplicated.values.sortedWith(
            compareBy<Message>({ it.timestamp }, { it.id })
        )

        val todayCal = Calendar.getInstance(timeZone, locale).apply { timeInMillis = nowMs }
        val todayDayKey = dayKey(todayCal)
        val yesterdayCal = (todayCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
        val yesterdayDayKey = dayKey(yesterdayCal)
        val dateFormat = SimpleDateFormat("dd MMM yyyy", locale).apply { this.timeZone = timeZone }

        val unreadIds = if (lastReadTimestampMs != null) {
            ordered.filter {
                it.timestamp > lastReadTimestampMs &&
                    (localDeviceId.isBlank() || it.senderId != localDeviceId)
            }
        } else {
            emptyList()
        }
        val firstUnreadId = unreadIds.firstOrNull()?.id

        val result = ArrayList<ChatListItem>(ordered.size + 4)
        var lastDayKey = Long.MIN_VALUE
        var unreadInserted = false

        val msgCal = Calendar.getInstance(timeZone, locale)
        for (rawMsg in ordered) {
            msgCal.timeInMillis = rawMsg.timestamp
            val dk = dayKey(msgCal)
            if (dk != lastDayKey) {
                val label = when (dk) {
                    todayDayKey -> "Today"
                    yesterdayDayKey -> "Yesterday"
                    else -> dateFormat.format(Date(rawMsg.timestamp))
                }
                result.add(ChatListItem.DateHeader(dayKey = dk, label = label))
                lastDayKey = dk
            }

            if (!unreadInserted && firstUnreadId != null && rawMsg.id == firstUnreadId) {
                result.add(ChatListItem.UnreadDivider(unreadCount = unreadIds.size))
                unreadInserted = true
            }

            val uiModel = MessageContentMapper.map(rawMsg, localDeviceId)
            result.add(ChatListItem.MessageRow(uiModel = uiModel))
        }

        return result
    }

    private fun dayKey(cal: Calendar): Long =
        cal.get(Calendar.YEAR) * 1000L + cal.get(Calendar.DAY_OF_YEAR)
}
