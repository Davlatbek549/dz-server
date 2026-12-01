package com.example.dz.server.users.exception

/**
 * No profile to show at that id: none was ever made, it was deleted, or the account is disabled.
 * One answer for all three, so the endpoint does not tell disabled accounts apart from missing ones.
 */
class ProfileNotFoundException : RuntimeException("Profile not found")
