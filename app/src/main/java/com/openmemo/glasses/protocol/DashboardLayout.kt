package com.openmemo.glasses.protocol

import org.json.JSONArray
import org.json.JSONObject

enum class DashboardCard(val id: Int, val label: String) {
    NOTIFICATIONS(2, "Notifications"), CALENDAR(10, "Calendar"), STOCKS(4, "Stocks"), NEWS(6, "News"),
    IDEA_NOTES(8, "Idea Notes"), MEDIA(12, "Media / lyrics"), TODO(9, "To-Do")
}

/** The phone's proposed Home cards, not a layout read from the glasses. */
data class DashboardLayout(
    val selected: DashboardCard = DashboardCard.NOTIFICATIONS,
    val order: List<DashboardCard> = listOf(DashboardCard.NOTIFICATIONS, DashboardCard.CALENDAR, DashboardCard.STOCKS, DashboardCard.NEWS)
) {
    init {
        require(order.size in 1..4 && order.distinct().size == order.size && selected in order) {
            "Choose one to four distinct cards, including the wake card"
        }
    }

    fun move(card: DashboardCard, by: Int): DashboardLayout {
        val from = order.indexOf(card)
        require(from >= 0 && by in listOf(-1, 1) && from + by in order.indices)
        return copy(order = order.toMutableList().apply { add(from + by, removeAt(from)) })
    }

    fun show(card: DashboardCard) = copy(order = order + card)

    fun hide(card: DashboardCard): DashboardLayout {
        require(card in order && order.size > 1)
        val remaining = order - card
        return copy(selected = if (selected == card) remaining.first() else selected, order = remaining)
    }

    fun toJson(): String = JSONObject().put("selected", selected.id).put("order", JSONArray(order.map { it.id })).toString()

    companion object {
        fun fromJson(text: String): DashboardLayout {
            val obj = JSONObject(text)
            fun card(value: Any?) = DashboardCard.entries.single { it.id == value }
            val order = obj.getJSONArray("order")
            return DashboardLayout(card(obj.get("selected")), List(order.length()) { card(order.get(it)) })
        }
    }
}
