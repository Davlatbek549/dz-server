package com.example.dz.server.users.controller

import com.example.dz.server.users.dto.ConfirmEmailChangeRequest
import com.example.dz.server.users.dto.ProfileResponse
import com.example.dz.server.users.dto.PublicProfileResponse
import com.example.dz.server.users.dto.StartEmailChangeRequest
import com.example.dz.server.users.dto.UpdateProfileRequest
import com.example.dz.server.users.dto.UsernameAvailabilityResponse
import com.example.dz.server.users.service.EmailChangeService
import com.example.dz.server.users.service.PublicProfileService
import com.example.dz.server.users.service.UserService
import jakarta.validation.Valid
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/**
 * `/me` rather than `/users/{id}`: the caller is identified by their token, so
 * there is no id in the path to tamper with. A `/users/{id}` route would have to
 * compare the path against the token on every call, and the one place that check
 * was forgotten would expose every profile.
 *
 * Reading *other* people's profiles is a separate question — what is public
 * versus private — and belongs with the social module.
 */
@RestController
@RequestMapping("/api/v1/users")
class UserController(
    private val userService: UserService,
    private val emailChangeService: EmailChangeService,
    private val publicProfileService: PublicProfileService,
) {

    @GetMapping("/me")
    fun profile(@AuthenticationPrincipal userId: UUID): ProfileResponse =
        userService.getProfile(userId)

    @PutMapping("/me")
    fun updateProfile(
        @AuthenticationPrincipal userId: UUID,
        @Valid @RequestBody request: UpdateProfileRequest,
    ): ProfileResponse = userService.updateProfile(userId, request)

    /**
     * Answers the Edit Profile screen's live check while someone types a username. Always 200:
     * "taken" and "invalid" are answers, not errors. Usernames are public, so saying one exists
     * gives nothing away that a profile would not.
     */
    @GetMapping("/username-availability")
    fun usernameAvailability(
        @AuthenticationPrincipal userId: UUID,
        @RequestParam username: String,
    ): UsernameAvailabilityResponse = userService.checkUsername(userId, username)

    /**
     * Mails a code to the address the caller wants to move to. Nothing changes until it comes back
     * through [confirmEmailChange]; asking again (after the cooldown) replaces the earlier code,
     * for the same address or a different one.
     */
    @PostMapping("/me/email/change")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun startEmailChange(
        @AuthenticationPrincipal userId: UUID,
        @Valid @RequestBody request: StartEmailChangeRequest,
    ) {
        emailChangeService.start(userId, request)
    }

    /** Spends the code and moves the account to the new address. Answers with the updated profile. */
    @PostMapping("/me/email/change/confirm")
    fun confirmEmailChange(
        @AuthenticationPrincipal userId: UUID,
        @Valid @RequestBody request: ConfirmEmailChangeRequest,
    ): ProfileResponse = emailChangeService.confirm(userId, request.code)

    /**
     * Another reader's profile, as much of it as their visibility lets the caller see: everything
     * for an open profile or a friend, only name, username and photo for a private one otherwise.
     * See [PublicProfileResponse].
     *
     * `/me` and `/username-availability` are literal paths, which Spring ranks above this pattern,
     * so neither is ever read as an id.
     */
    @GetMapping("/{userId}")
    fun publicProfile(
        @AuthenticationPrincipal viewerId: UUID,
        @PathVariable userId: String,
    ): PublicProfileResponse = publicProfileService.profileOf(viewerId, userId)

    /**
     * Deletes the caller's account and everything it owns, for good.
     *
     * The app stores are what require it — an app that lets people make an account must let them
     * delete it from inside the app — but it is also simply theirs to remove. No password is asked
     * for: an account made through Google has never had one it knows, and the app confirms first.
     */
    @DeleteMapping("/me")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteAccount(@AuthenticationPrincipal userId: UUID) {
        userService.deleteAccount(userId)
    }
}
