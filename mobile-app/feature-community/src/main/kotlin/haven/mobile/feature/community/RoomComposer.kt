package haven.mobile.feature.community

internal enum class RoomSend { Draft, Prompt, Envelope }

internal data class RoomComposer(
    val draft: String = "",
    val envelope: String? = null,
    val sending: RoomSend? = null,
    private val replaced: Boolean = false,
) {
    fun edit(text: String) = copy(draft = text, replaced = replaced || sending == RoomSend.Draft)

    fun stage(text: String?) = copy(envelope = text, replaced = replaced || sending == RoomSend.Envelope)

    fun begin(kind: RoomSend, text: String, joined: Boolean): RoomComposer? {
        if (!joined || sending != null || text.isBlank()) return null
        if (kind == RoomSend.Envelope && text != envelope) return null
        if (kind == RoomSend.Draft && text != draft) return null
        return copy(sending = kind, replaced = false)
    }

    fun finish(sent: Boolean): RoomComposer = copy(
        draft = if (sent && !replaced && sending == RoomSend.Draft) "" else draft,
        envelope = if (sent && !replaced && sending == RoomSend.Envelope) null else envelope,
        sending = null,
        replaced = false,
    )
}
