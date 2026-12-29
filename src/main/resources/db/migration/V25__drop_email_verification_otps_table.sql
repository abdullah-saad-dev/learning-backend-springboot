-- Signup OTPs moved to Redis (OtpStore port + RedisOtpStore adapter) with native TTL expiration.
DROP TABLE IF EXISTS email_verification_otps;
