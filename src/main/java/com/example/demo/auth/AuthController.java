package com.example.demo.auth;

import com.example.demo.auth.dto.DeleteAccountRequest;
import com.example.demo.auth.dto.JwtDetails;
import com.example.demo.auth.dto.LoginRequest;
import com.example.demo.auth.dto.SendOtpRequest;
import com.example.demo.auth.dto.SignupRequest;
import com.example.demo.auth.dto.Tokens;
import com.example.demo.auth.dto.UpdateProfileRequest;
import com.example.demo.auth.dto.UserProfileResponse;
import com.example.demo.auth.dto.VerifyOtpRequest;
import com.example.demo.auth.service.AuthService;
import com.example.demo.auth.service.AvatarService;
import com.example.demo.storage.exceptions.InvalidAvatarException;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Duration;

@RequestMapping("/auth")
@RestController
public class AuthController {
    private static final String REFRESH_COOKIE = "refreshToken";
    // Scoped to /auth rather than /auth/refresh so that /auth/logout receives it too - logout
    // has to know which family to revoke. Still never sent to /api/**.
    private static final String REFRESH_COOKIE_PATH = "/auth";
    // Where the cookie used to live. A browser holding one there would send it to
    // /auth/refresh ahead of the new one (longer paths first); once rotated, that stale copy
    // would read as token reuse and revoke the family. Every response that sets or clears
    // the cookie also expires the old one. Safe to drop once refresh TTLs have elapsed.
    private static final String LEGACY_REFRESH_COOKIE_PATH = "/auth/refresh";

    private final AuthService authService;
    private final AvatarService avatarService;
    @Value("${app.refreshToken.ttl}")
    private Duration refreshTokenTtl;
    @Value("${app.refreshToken.cookie-secure:true}")
    private boolean secureCookie;

    public AuthController(AuthService authService, AvatarService avatarService) {
        this.authService = authService;
        this.avatarService = avatarService;
    }

    /**
     * Authenticates a user by email and password, returning a short-lived access JWT in the body
     * and setting the rotating refresh token in an {@code HttpOnly} cookie.
     */
    @PostMapping("/login")
    public ResponseEntity<JwtDetails> login(@Valid @RequestBody LoginRequest request) {
        Tokens tokens = authService.login(request.email(), request.password());
        return setCookieAndGetResponse(tokens);
    }

    /**
     * Rotates the refresh token from the {@code HttpOnly} cookie and issues a fresh access JWT.
     */
    @PostMapping("/refresh")
    public ResponseEntity<JwtDetails> refresh(@CookieValue(REFRESH_COOKIE) String refreshToken) {
        Tokens tokens = authService.refresh(refreshToken);
        return setCookieAndGetResponse(tokens);
    }

    /**
     * Generates and sends a 6-digit verification OTP to a prospective signup email address.
     */
    @PostMapping("/otp/send")
    public ResponseEntity<Void> sendOtp(@RequestBody @Valid SendOtpRequest request) {
        authService.sendSignupOtp(request.email());
        return ResponseEntity.ok().build();
    }

    /**
     * Verifies a 6-digit OTP sent to the user's email address prior to completing registration.
     */
    @PostMapping("/otp/verify")
    public ResponseEntity<Void> verifyOtp(@RequestBody @Valid VerifyOtpRequest request) {
        authService.verifySignupOtp(request.email(), request.otp());
        return ResponseEntity.ok().build();
    }

    /**
     * Registers a new user account after validating password rules and consuming any pending OTP.
     */
    @PostMapping("/signup")
    public ResponseEntity<Void> signup(@RequestBody @Valid SignupRequest request) {
        authService.signup(request.email(), request.password(), request.username(), request.otp());
        return ResponseEntity.ok().build();
    }

    /**
     * Returns the profile details of the currently authenticated user.
     */
    @GetMapping("/me")
    public UserProfileResponse me() {
        return authService.getMe();
    }

    /**
     * Updates the display name and bio of the currently authenticated user.
     */
    @PutMapping("/me")
    public UserProfileResponse updateMe(@RequestBody @Valid UpdateProfileRequest request) {
        return authService.updateMe(request);
    }

    /**
     * Permanently deletes the currently authenticated user's account after verifying
     * their current password, clearing the refresh cookie on success.
     */
    @DeleteMapping("/me")
    public ResponseEntity<Void> deleteMe(@RequestBody @Valid DeleteAccountRequest request) {
        authService.deleteMe(request.password());
        return clearCookieResponse();
    }

    /**
     * Validates, sanitizes to a 256×256 JPEG, and uploads a new profile avatar for the current user.
     */
    @PostMapping(path = "/me/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public UserProfileResponse uploadAvatar(@RequestParam("file") MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new InvalidAvatarException("Avatar image file is required");
        }
        return avatarService.uploadMyAvatar(file.getBytes());
    }

    /**
     * Removes the current user's profile avatar URL and deletes any managed object from storage.
     */
    @DeleteMapping("/me/avatar")
    public UserProfileResponse deleteAvatar() {
        return avatarService.deleteMyAvatar();
    }

    /**
     * Signs out this device. Works off the refresh cookie alone, with no access token
     * required: someone whose access token has already expired must still be able to log out.
     * When a Bearer access token is also present, its {@code jti} is revoked immediately in Redis.
     */
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(
            @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorizationHeader) {
        authService.logout(refreshToken, extractBearerToken(authorizationHeader));
        return clearCookieResponse();
    }

    private static String extractBearerToken(String authorizationHeader) {
        if (authorizationHeader == null || authorizationHeader.length() < 8) {
            return null;
        }
        if (authorizationHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String token = authorizationHeader.substring(7).trim();
            return token.isEmpty() ? null : token;
        }
        return null;
    }

    /** Signs out every device. Needs the access token, since it acts on the user, not a cookie. */
    @PostMapping("/logout-all")
    public ResponseEntity<Void> logoutAll() {
        authService.logoutAll();
        return clearCookieResponse();
    }

    private ResponseCookie refreshCookie(String value, String path, long maxAgeSeconds) {
        return ResponseCookie.from(REFRESH_COOKIE, value)
                .httpOnly(true)
                .secure(secureCookie)
                .path(path)
                .maxAge(maxAgeSeconds)
                .sameSite("Strict")
                .build();
    }

    private ResponseCookie expiredLegacyCookie() {
        return refreshCookie("", LEGACY_REFRESH_COOKIE_PATH, 0);
    }

    private ResponseEntity<JwtDetails> setCookieAndGetResponse(Tokens tokens) {
        ResponseCookie refreshTokenCookie =
                refreshCookie(tokens.rawRefreshToken(), REFRESH_COOKIE_PATH, refreshTokenTtl.toSeconds());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, refreshTokenCookie.toString())
                .header(HttpHeaders.SET_COOKIE, expiredLegacyCookie().toString())
                .body(tokens.jwtDetails());
    }

    // Max-Age=0 with the same name, path and attributes is what makes the browser drop it.
    private ResponseEntity<Void> clearCookieResponse() {
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, refreshCookie("", REFRESH_COOKIE_PATH, 0).toString())
                .header(HttpHeaders.SET_COOKIE, expiredLegacyCookie().toString())
                .build();
    }
}
