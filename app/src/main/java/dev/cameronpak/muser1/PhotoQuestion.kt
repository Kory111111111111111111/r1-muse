package dev.cameronpak.muser1

/** One photo the owner confirmed, held in memory and handed back to the conversation. */
internal object PhotoQuestion {
    data class Request(val jpeg: ByteArray, val question: String, val replyLanguage: InputLanguage = InputLanguage.KOREAN)
    var pending: Request? = null
    var last: Request? = null
}
