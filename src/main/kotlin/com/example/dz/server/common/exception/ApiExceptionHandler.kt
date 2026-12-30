package com.example.dz.server.common.exception

import com.example.dz.server.auth.exception.AuthErrorCode
import com.example.dz.server.auth.exception.AuthException
import com.example.dz.server.chat.exception.MessageException
import com.example.dz.server.chat.exception.MessageNotFoundException
import com.example.dz.server.collections.exception.CollectionNotFoundException
import com.example.dz.server.friends.exception.FriendException
import com.example.dz.server.friends.exception.FriendNotFoundException
import com.example.dz.server.friends.exception.FriendRequestNotFoundException
import com.example.dz.server.library.exception.LibraryBookNotFoundException
import com.example.dz.server.notifications.exception.NotificationNotFoundException
import com.example.dz.server.users.exception.ProfileErrorCode
import com.example.dz.server.users.exception.ProfileException
import com.example.dz.server.users.exception.ProfileNotFoundException
import com.example.dz.server.users.exception.UserNotFoundException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.HttpMediaTypeNotSupportedException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.multipart.MaxUploadSizeExceededException
import org.springframework.web.multipart.MultipartException
import org.springframework.web.multipart.support.MissingServletRequestPartException
import org.springframework.web.servlet.resource.NoResourceFoundException

/**
 * Error body returned by every failing endpoint.
 *
 * On the auth endpoints [code] is always an [AuthErrorCode] name, so the app
 * maps it straight onto `AppError.AuthReason`. Other modules contribute their
 * own codes, so clients should treat an unrecognised one as "unknown" rather
 * than failing. [fieldErrors] is for showing messages next to inputs.
 */
data class ApiError(
    val code: String,
    val message: String,
    val fieldErrors: Map<String, String>? = null,
)

@RestControllerAdvice
class ApiExceptionHandler {

    private val log = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(AuthException::class)
    fun handleAuth(exception: AuthException): ResponseEntity<ApiError> =
        ResponseEntity
            .status(exception.code.status)
            .body(ApiError(code = exception.code.name, message = exception.message))

    /**
     * Bean-validation failures are reported with the same codes as the
     * hand-thrown ones, so a rejected email looks identical to the client
     * whether validation or the service caught it.
     */
    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun handleValidation(exception: MethodArgumentNotValidException): ResponseEntity<ApiError> {
        val fieldErrors = exception.bindingResult.fieldErrors.associate {
            it.field to (it.defaultMessage ?: "Invalid value")
        }
        val code = when {
            fieldErrors.containsKey("email") -> AuthErrorCode.InvalidEmail.name
            // Any password field, not just one called exactly "password", so a second
            // one — `newPassword` on a reset — reports WeakPassword rather than
            // falling through to the generic code the client cannot act on.
            fieldErrors.keys.any { it.lowercase().endsWith("password") } ->
                AuthErrorCode.WeakPassword.name
            else -> CODE_VALIDATION_FAILED
        }
        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(
                ApiError(
                    code = code,
                    message = fieldErrors.values.firstOrNull() ?: "Request is not valid",
                    fieldErrors = fieldErrors,
                )
            )
    }

    @ExceptionHandler(UserNotFoundException::class)
    fun handleUserNotFound(exception: UserNotFoundException): ResponseEntity<ApiError> {
        // The id is logged but kept out of the response, which only needs to say
        // the profile is gone.
        log.warn("Authenticated request for a missing user", exception)
        return ResponseEntity
            .status(HttpStatus.NOT_FOUND)
            .body(ApiError(code = CODE_USER_NOT_FOUND, message = "Profile not found"))
    }

    /**
     * A body that is not JSON, or holds a value its field cannot take — an enum name the server
     * does not know, a date that is not a date. Without this the catch-all below would answer a
     * client's mistake with a 500.
     */
    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun handleUnreadable(exception: HttpMessageNotReadableException): ResponseEntity<ApiError> {
        log.debug("Unreadable request body", exception)
        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(ApiError(code = CODE_VALIDATION_FAILED, message = "Request is not valid"))
    }

    /** Missing, deleted and disabled accounts all look the same from outside. */
    @ExceptionHandler(ProfileNotFoundException::class)
    fun handleProfileNotFound(): ResponseEntity<ApiError> =
        ResponseEntity
            .status(HttpStatus.NOT_FOUND)
            .body(ApiError(code = CODE_PROFILE_NOT_FOUND, message = "Profile not found"))

    @ExceptionHandler(ProfileException::class)
    fun handleProfile(exception: ProfileException): ResponseEntity<ApiError> =
        ResponseEntity
            .status(exception.code.status)
            .body(ApiError(code = exception.code.name, message = exception.message))

    /**
     * An upload over `spring.servlet.multipart.max-file-size`, stopped before it reaches the
     * controller. Answered with the same code as one the image check refuses, so the app has one
     * case to handle.
     */
    @ExceptionHandler(MaxUploadSizeExceededException::class)
    fun handleUploadTooLarge(): ResponseEntity<ApiError> =
        ResponseEntity
            .status(ProfileErrorCode.ImageTooLarge.status)
            .body(ApiError(code = ProfileErrorCode.ImageTooLarge.name, message = "This picture is too large"))

    /** A broken multipart body, or one without the part the endpoint needs. A client mistake, not a 500. */
    @ExceptionHandler(MultipartException::class, MissingServletRequestPartException::class)
    fun handleBadMultipart(exception: Exception): ResponseEntity<ApiError> {
        log.debug("Unusable multipart request", exception)
        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(ApiError(code = CODE_VALIDATION_FAILED, message = "Request is not valid"))
    }

    /** A body in a format the endpoint does not take, such as JSON sent to an upload. */
    @ExceptionHandler(HttpMediaTypeNotSupportedException::class)
    fun handleUnsupportedMediaType(): ResponseEntity<ApiError> =
        ResponseEntity
            .status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
            .body(ApiError(code = CODE_VALIDATION_FAILED, message = "Request is not valid"))

    @ExceptionHandler(LibraryBookNotFoundException::class)
    fun handleLibraryBookNotFound(): ResponseEntity<ApiError> =
        ResponseEntity
            .status(HttpStatus.NOT_FOUND)
            .body(ApiError(code = CODE_BOOK_NOT_FOUND, message = "Book is not in your library"))

    @ExceptionHandler(CollectionNotFoundException::class)
    fun handleCollectionNotFound(): ResponseEntity<ApiError> =
        ResponseEntity
            .status(HttpStatus.NOT_FOUND)
            .body(ApiError(code = CODE_COLLECTION_NOT_FOUND, message = "Collection not found"))

    @ExceptionHandler(NotificationNotFoundException::class)
    fun handleNotificationNotFound(): ResponseEntity<ApiError> =
        ResponseEntity
            .status(HttpStatus.NOT_FOUND)
            .body(ApiError(code = CODE_NOTIFICATION_NOT_FOUND, message = "Notification not found"))

    @ExceptionHandler(FriendException::class)
    fun handleFriend(exception: FriendException): ResponseEntity<ApiError> =
        ResponseEntity
            .status(exception.code.status)
            .body(ApiError(code = exception.code.name, message = exception.message))

    @ExceptionHandler(FriendRequestNotFoundException::class)
    fun handleFriendRequestNotFound(): ResponseEntity<ApiError> =
        ResponseEntity
            .status(HttpStatus.NOT_FOUND)
            .body(ApiError(code = CODE_FRIEND_REQUEST_NOT_FOUND, message = "Friend request not found"))

    @ExceptionHandler(FriendNotFoundException::class)
    fun handleFriendNotFound(): ResponseEntity<ApiError> =
        ResponseEntity
            .status(HttpStatus.NOT_FOUND)
            .body(ApiError(code = CODE_FRIEND_NOT_FOUND, message = "Not friends with this user"))

    @ExceptionHandler(MessageException::class)
    fun handleMessage(exception: MessageException): ResponseEntity<ApiError> =
        ResponseEntity
            .status(exception.code.status)
            .body(ApiError(code = exception.code.name, message = exception.message))

    @ExceptionHandler(MessageNotFoundException::class)
    fun handleMessageNotFound(): ResponseEntity<ApiError> =
        ResponseEntity
            .status(HttpStatus.NOT_FOUND)
            .body(ApiError(code = CODE_MESSAGE_NOT_FOUND, message = "Message not found"))

    /**
     * A public address with nothing behind it, such as `/files/...` for a photo that was removed or
     * on a server that keeps no files. Without this the catch-all below would call it a 500.
     */
    @ExceptionHandler(NoResourceFoundException::class)
    fun handleNoResource(): ResponseEntity<ApiError> =
        ResponseEntity
            .status(HttpStatus.NOT_FOUND)
            .body(ApiError(code = CODE_NOT_FOUND, message = "Not found"))

    @ExceptionHandler(Exception::class)
    fun handleUnexpected(exception: Exception): ResponseEntity<ApiError> {
        // Logged in full, but never echoed back — stack traces and SQL in a
        // response body are a gift to anyone probing the API.
        log.error("Unhandled exception", exception)
        return ResponseEntity
            .status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(ApiError(code = AuthErrorCode.Unknown.name, message = "Something went wrong"))
    }

    private companion object {
        const val CODE_VALIDATION_FAILED = "ValidationFailed"
        const val CODE_USER_NOT_FOUND = "UserNotFound"
        const val CODE_BOOK_NOT_FOUND = "BookNotFound"
        const val CODE_COLLECTION_NOT_FOUND = "CollectionNotFound"
        const val CODE_NOTIFICATION_NOT_FOUND = "NotificationNotFound"
        const val CODE_FRIEND_REQUEST_NOT_FOUND = "FriendRequestNotFound"
        const val CODE_FRIEND_NOT_FOUND = "FriendNotFound"
        const val CODE_MESSAGE_NOT_FOUND = "MessageNotFound"
        const val CODE_NOT_FOUND = "NotFound"
        const val CODE_PROFILE_NOT_FOUND = "ProfileNotFound"
    }
}
