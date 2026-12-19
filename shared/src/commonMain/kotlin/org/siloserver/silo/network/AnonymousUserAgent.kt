package org.siloserver.silo.network

import io.ktor.client.request.HttpRequestBuilder
import io.ktor.http.HttpHeaders

/**
 * The product name alone, without the app version, platform or architecture.
 * Use it for discovery, hosted diagnostics and redirects to another origin.
 */
const val ANONYMOUS_USER_AGENT = "Sciopticon"

internal fun HttpRequestBuilder.useAnonymousUserAgent() {
    headers[HttpHeaders.UserAgent] = ANONYMOUS_USER_AGENT
}
