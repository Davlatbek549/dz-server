package com.example.dz.server.chat.exception

import org.springframework.http.HttpStatus

/** Why changing a message was refused, and the status it should answer with. */
enum class MessageErrorCode(val status: HttpStatus) {
    NotMessageSender(HttpStatus.FORBIDDEN),
    EditWindowExpired(HttpStatus.CONFLICT),
}

/** An edit or delete of a message that exists, but that the caller may not make. */
class MessageException(val code: MessageErrorCode, override val message: String) : RuntimeException(message)
