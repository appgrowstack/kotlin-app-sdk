package com.appgrowstack.notices

public enum class NoticeSurface(public val wire: String) { LIST("list"), CARD("card") }

public enum class NoticeOpenSource(public val wire: String) { LIST("list"), CARD("card"), PUSH("push") }

public sealed interface NoticeEvent {
    public val name: String
    public val props: Map<String, String>

    public data class Shown(val notice: String, val kind: NoticeKind, val surface: NoticeSurface) : NoticeEvent {
        override val name: String get() = "notice_shown"
        override val props: Map<String, String> get() = mapOf("notice" to notice, "kind" to kind.wire, "surface" to surface.wire)
    }

    public data class Opened(val notice: String, val kind: NoticeKind, val from: NoticeOpenSource) : NoticeEvent {
        override val name: String get() = "notice_opened"
        override val props: Map<String, String> get() = mapOf("notice" to notice, "kind" to kind.wire, "from" to from.wire)
    }

    public data class LinkTapped(val notice: String, val kind: NoticeKind, val link: String) : NoticeEvent {
        override val name: String get() = "notice_link_tapped"
        override val props: Map<String, String> get() = mapOf("notice" to notice, "kind" to kind.wire, "link" to link)
    }
}

public fun interface NoticeEvents {
    public fun record(event: NoticeEvent)
}
