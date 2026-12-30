package com.example.dz.server.chat.exception

/** No message with this id -- also what one that has been deleted looks like from here. */
class MessageNotFoundException(id: String) :
    RuntimeException("No message with id $id")
