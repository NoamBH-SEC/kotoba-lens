import org.gradle.api.GradleException

/**
 * Release signing settings, read only from environment variables (GitHub Actions secrets in CI). Nothing here
 * has a default: a missing value means "not configured", never a fallback key or password.
 */
data class ReleaseSigning(
    val storeFile: String,
    val storePassword: String,
    val keyAlias: String,
    val keyPassword: String,
) {
    companion object {
        val REQUIRED = listOf("KEYSTORE_FILE", "KEYSTORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD")

        private fun env(name: String): String? = System.getenv(name)?.takeIf { it.isNotBlank() }

        /** The settings, or null if any is missing (debug builds and tests don't need them). */
        fun fromEnv(): ReleaseSigning? {
            val v = REQUIRED.map { env(it) }
            if (v.any { it == null }) return null
            return ReleaseSigning(v[0]!!, v[1]!!, v[2]!!, v[3]!!)
        }

        /** Called before a release APK is packaged. Names the missing variables, never their values. */
        fun requireConfigured() {
            val missing = REQUIRED.filter { env(it) == null }
            if (missing.isNotEmpty()) throw GradleException(
                "Release signing is not configured: set ${missing.joinToString()} " +
                    "(in CI, from the repository's Actions secrets). Debug builds need none of them."
            )
            val f = java.io.File(env("KEYSTORE_FILE")!!)
            if (!f.isFile) throw GradleException("Release signing: KEYSTORE_FILE does not point to a file")
        }
    }
}
